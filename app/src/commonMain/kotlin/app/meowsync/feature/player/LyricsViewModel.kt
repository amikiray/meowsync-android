package app.meowsync.feature.player

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.meowsync.core.data.SettingsRepository
import app.meowsync.core.lyrics.LrcParser
import app.meowsync.core.lyrics.LyricLine
import app.meowsync.core.lyrics.LyricsRepository
import app.meowsync.core.lyrics.LyricsResult
import app.meowsync.core.lyrics.attachTranslations
import app.meowsync.core.model.Track
import app.meowsync.core.network.ServerUrlProvider
import app.meowsync.core.playback.PlaybackController
import app.meowsync.core.playback.QueueState
import app.meowsync.core.playback.PlaybackUiState
import app.meowsync.core.util.coverUrl
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.time.TimeSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * §13.4 lyrics 屏 VM：监听 `queueState.current` 换曲 → `LyricsRepository.fetch`
 * 取词链；行高亮由 `playback.positionMs` 驱动（UI 侧算 `currentLyricIndex`）。
 * ±0.5s 校准写 `PUT /song-meta/<id>`（§4.10/§10.3 可选挂载——本屏已挂）。
 */
@OptIn(ExperimentalAtomicApi::class)
class LyricsViewModel(
    private val controller: PlaybackController,
    private val lyrics: LyricsRepository,
    private val serverUrlStore: ServerUrlProvider,
    private val settings: SettingsRepository,
    private val appScope: CoroutineScope,
) : ViewModel() {

    /** 歌词屏 UI 态（§13.5 语义：loading/ready/empty 由 lines+loading 派生） */
    data class LyricsUiState(
        val trackId: String? = null,
        val trackName: String = "",
        val artistText: String = "",
        val loading: Boolean = false,
        val lines: List<LyricLine> = emptyList(),
        val synced: Boolean = false,
        val source: String? = null,
        /** §4.10 song-meta 偏移（正值=歌词提前显示：displayTime = positionMs + offsetMs） */
        val offsetMs: Int = 0,
        val savingOffset: Boolean = false,
        val offsetSaveFailed: Boolean = false,
        /** §13.4 显示模式：dual 双语 / original 仅原文 / translation 仅译文（持久化） */
        val displayMode: String = SettingsRepository.DEFAULT_LYRIC_DISPLAY_MODE,
    )

    val queueState: StateFlow<QueueState> = controller.queueState
    val playback: StateFlow<PlaybackUiState> = controller.playback

    private val _ui = MutableStateFlow(LyricsUiState())
    val ui: StateFlow<LyricsUiState> = _ui.asStateFlow()

    /**
     * §17.6 歌词高亮 <200ms：`playback` 上游为 500ms 轮询（§8.3），
     * 播放中按发射时刻内插推进显示位置；暂停/seek 跳变随新发射重置基准。
     */
    private val _lyricPositionMs = MutableStateFlow(0L)
    val lyricPositionMs: StateFlow<Long> = _lyricPositionMs.asStateFlow()

    /**
     * 最近一次 playback 发射的单调钟时刻（流逝测量用单调钟，不随校时跳变）。
     * `TimeSource.Monotonic`/`AtomicReference` 承载原 `System.nanoTime`/`@Volatile`
     * 同义（kotlin.time 单调钟与 JVM nanoTime 同源；null=尚未收到首发射，
     * 与 `lastEmitAt=0` 哨兵同判据）。
     */
    private val lastEmitAt = AtomicReference<TimeSource.Monotonic.ValueTimeMark?>(null)

    /**
     * §13.4 显示模式乐观写在途标记：cycleDisplayMode 置位后，DS 对首笔写的延迟
     * 回射会先携带旧值到达——仅当回射值 == 本标记（落笔值）才采信并清位，
     * 其余发射一律丢弃，防快速连点时 _ui 被打回过期间值。写读均在
     * viewModelScope 主线程 + AtomicReference load/store 序足够，不引锁。
     */
    private val pendingModeWrite = AtomicReference<String?>(null)

    init {
        viewModelScope.launch {
            playback.collect { p ->
                lastEmitAt.store(TimeSource.Monotonic.markNow())
                _lyricPositionMs.value = p.positionMs
            }
        }
        viewModelScope.launch {
            while (true) {
                delay(LYRIC_TICK_MS)
                val p = playback.value
                // 首个 emission 前 lastEmitAt=null：退化透传（守卫防天文偏移）；
                // 内插须乘倍速——2x 下媒体位置流逝速度同样翻倍，否则高亮滞后
                val elapsed = lastEmitAt.load()
                    ?.elapsedNow()?.inWholeMilliseconds
                    ?.coerceIn(0L, MAX_INTERP_MS)
                    ?: 0L
                _lyricPositionMs.value = if (p.isPlaying) {
                    p.positionMs + (elapsed * p.speed).toLong()
                } else {
                    p.positionMs
                }
            }
        }

        // 显示模式持久化选择 → ui（load() 整建 LyricsUiState 时须随拷贝保留）
        viewModelScope.launch {
            settings.lyricDisplayMode.collect { mode ->
                val pending = pendingModeWrite.load()
                if (pending == null) {
                    _ui.update { it.copy(displayMode = mode) }
                } else if (mode == pending) {
                    // 在途写落盘回射到达：采信并解除守卫；pending 期间其余
                    // 发射皆为乐观期的过期回射（连点时 DS 先回旧值），丢弃
                    pendingModeWrite.store(null)
                    _ui.update { it.copy(displayMode = mode) }
                }
            }
        }

        // 换曲 → 重新取词（collectLatest：上一曲请求未完直接丢弃）
        viewModelScope.launch {
            queueState
                .map { it.current?.track }
                .distinctUntilChanged { old, new -> old?.id == new?.id }
                .collectLatest { track -> load(track) }
        }
    }

    private suspend fun load(track: Track?) {
        if (track == null) {
            _ui.value = LyricsUiState(displayMode = _ui.value.displayMode)
            return
        }
        _ui.value = LyricsUiState(
            trackId = track.id,
            trackName = track.name,
            artistText = track.artistsText,
            loading = true,
            displayMode = _ui.value.displayMode,
        )
        // 取词与 song-meta 偏移并行（两路互不依赖，串行白等一个 RTT）
        val (result, offset) = coroutineScope {
            val resultDeferred = async {
                runCatching { lyrics.fetch(track) }.getOrNull() ?: LyricsResult.Empty
            }
            val offsetDeferred = async {
                runCatching { lyrics.lyricOffsetMs(track.id) }.getOrDefault(0)
            }
            resultDeferred.await() to offsetDeferred.await()
        }
        _ui.update {
            if (it.trackId == track.id) {
                it.copy(
                    loading = false,
                    lines = result.lines,
                    synced = result.synced,
                    source = result.source,
                    offsetMs = offset,
                )
            } else it   // 取词返回时曲目已切换 → 丢弃
        }
        postProcessTranslation(track, result)
    }

    /**
     * §10.3 AI 译文后贴（A3，对齐 web postProcessLyrics ②号步）：主词落屏后后台取
     * `/ai/lyric-translate` 译文 LRC，按时间窗附着回写 `lines`。译文是增强不是门禁——
     * 全链 runCatching 静默。
     *
     * 跑在注入的 ApplicationScope（非 viewModelScope）：切歌不中止在途翻译，
     * 服务端完成即落库、下次命中零成本（web 同策略）；回写前查 trackId 属主。
     */
    private fun postProcessTranslation(track: Track, result: LyricsResult) {
        if (!result.synced ||
            result.lines.none { it.timeMs >= 0L } ||
            result.lines.any { it.translation != null }
        ) {
            return
        }
        val lyricId = lyrics.translatableLyricId(track, result) ?: return
        appScope.launch {
            runCatching {
                if (!lyrics.aiEnabled()) return@runCatching
                val tlyric = lyrics.lyricTranslation(lyricId) ?: return@runCatching
                // 服务端某路径漏发 [offset:] 时用主词 offset 兜底——否则译文整体失窗
                // 静默不附着。rawLrc 走 bundleCached 零成本复用在途 bundle；
                // file_ 曲 raw=null → fb=null 安全（主词无 offset 本就该 0）
                val fb = LrcParser.offsetMs(lyrics.rawLrc(track))
                val trans = LrcParser.parse(tlyric, fallbackOffsetMs = fb)
                if (trans.isEmpty()) return@runCatching
                // 用结果里的 result.lines（已含 romaji/原译文态）原地补译——不重抓主词
                val merged = attachTranslations(result.lines, trans)
                _ui.update {
                    if (it.trackId == track.id) it.copy(lines = merged) else it
                }
            }
        }
    }

    /** 点行跳播：显示时刻 - 用户偏移 = 媒体位置（仅 synced 行可调） */
    fun seekToLine(line: LyricLine) = launch {
        if (line.timeMs < 0) return@launch
        controller.seekTo((line.timeMs - _ui.value.offsetMs).coerceAtLeast(0L))
    }

    fun togglePlayPause() = launch { controller.togglePlayPause() }

    /** §13.4 显示模式循环：乐观落 _ui 即时生效，并写回 SettingsRepository 持久化 */
    fun cycleDisplayMode() {
        val next = nextLyricDisplayMode(_ui.value.displayMode)
        pendingModeWrite.store(next)   // 先立在途守卫：落盘前的过期回射不得打回 _ui
        _ui.update { it.copy(displayMode = next) }
        viewModelScope.launch { settings.setLyricDisplayMode(next) }
    }

    /** ±0.5s 校准：乐观更新 + PUT /song-meta；失败回滚并标 offsetSaveFailed */
    fun adjustOffset(deltaMs: Int) {
        val cur = _ui.value
        val trackId = cur.trackId ?: return
        val next = (cur.offsetMs + deltaMs).coerceIn(OFFSET_RANGE)
        if (next == cur.offsetMs) return
        _ui.update { it.copy(offsetMs = next, savingOffset = true, offsetSaveFailed = false) }
        viewModelScope.launch {
            val ok = lyrics.setLyricOffsetMs(trackId, next)
            _ui.update {
                if (it.trackId != trackId) it else it.copy(
                    offsetMs = if (ok) it.offsetMs else cur.offsetMs,   // 失败回滚
                    savingOffset = false,
                    offsetSaveFailed = !ok,
                )
            }
        }
    }

    /** 复位到 0（§10.3：PUT 0 = 复位） */
    fun resetOffset() {
        val cur = _ui.value
        if (cur.offsetMs == 0) return
        adjustOffset(-cur.offsetMs)
    }

    fun coverUrl(track: Track, sizePx: Int = 96): String? =
        coverUrl(track, serverUrlStore, sizePx)

    private fun launch(block: suspend () -> Unit) {
        viewModelScope.launch { block() }
    }

    companion object {
        /** ±0.5s 步进 */
        const val OFFSET_STEP_MS = 500

        /** song-meta 取值域（LyricsRepository 同口径 ±300s） */
        val OFFSET_RANGE = -300_000..300_000

        /** 歌词位置内插节拍（高亮延迟 <200ms 达标余量） */
        const val LYRIC_TICK_MS = 120L

        /** 内插上限：发射间隔 500ms，超界视为发射异常不外推 */
        private const val MAX_INTERP_MS = 1_500L
    }
}

// ── 纯逻辑 helpers（JVM 可测，§15）──

/**
 * §13.4 高亮行：`lines.lastIndexWhere { timeMs <= positionMs + offsetMs }`。
 * `timeMs=-1` 哨兵行（synced=false 纯文本）不参与高亮 → 加 `timeMs >= 0` 守卫
 *（与 spec 公式等价：synced 行 timeMs 恒 ≥0）。
 * 全部行都晚于 pos → -1（无高亮，首行前间奏段）。
 */
internal fun currentLyricIndex(
    lines: List<LyricLine>,
    positionMs: Long,
    offsetMs: Long,
): Int = lines.indexOfLast { it.timeMs >= 0L && it.timeMs <= positionMs + offsetMs }

/** 偏移展示：+500→"+0.5s"、-1500→"-1.5s"、0→"0.0s" */
internal fun formatOffsetMs(offsetMs: Int): String {
    val sign = if (offsetMs < 0) "-" else "+"
    val absMs = kotlin.math.abs(offsetMs)
    return "$sign${absMs / 1000}.${absMs % 1000 / 100}s"
}

/**
 * §13.4 显示模式下一态：dual→original→translation→dual。
 * 未知值回 dual——与 `SettingsRepository.lyricDisplayMode` 读口兜底同口径。
 */
internal fun nextLyricDisplayMode(mode: String): String = when (mode) {
    SettingsRepository.LYRIC_MODE_DUAL -> SettingsRepository.LYRIC_MODE_ORIGINAL
    SettingsRepository.LYRIC_MODE_ORIGINAL -> SettingsRepository.LYRIC_MODE_TRANSLATION
    else -> SettingsRepository.LYRIC_MODE_DUAL
}
