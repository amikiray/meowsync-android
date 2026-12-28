package io.github.aimkiray.meowsync.feature.player

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.aimkiray.meowsync.core.data.SettingsRepository
import io.github.aimkiray.meowsync.core.lyrics.LrcParser
import io.github.aimkiray.meowsync.core.lyrics.LyricLine
import io.github.aimkiray.meowsync.core.lyrics.LyricsRepository
import io.github.aimkiray.meowsync.core.lyrics.LyricsResult
import io.github.aimkiray.meowsync.core.lyrics.attachTranslations
import io.github.aimkiray.meowsync.core.lyrics.isUgcTrack
import io.github.aimkiray.meowsync.core.model.LyricCandidate
import io.github.aimkiray.meowsync.core.model.ManualLyricHit
import io.github.aimkiray.meowsync.core.model.Track
import io.github.aimkiray.meowsync.core.download.DownloadedCoverIndex
import io.github.aimkiray.meowsync.core.network.ServerUrlProvider
import io.github.aimkiray.meowsync.core.playback.PlaybackController
import io.github.aimkiray.meowsync.core.playback.QueueItem
import io.github.aimkiray.meowsync.core.playback.QueueState
import io.github.aimkiray.meowsync.core.playback.PlaybackUiState
import io.github.aimkiray.meowsync.core.util.coverUrl
import io.github.aimkiray.meowsync.core.util.runSuspendCatching
import kotlin.concurrent.atomics.AtomicLong
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.concurrent.atomics.incrementAndFetch
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * `_lyricPositionMs` 载值（R4-01——位置与属主标签同载，终配对推迟到
 * `SyncedLyrics` 收集点）：[positionMs] 为经闸/戳判定后的喂屏位置；
 * [ownerQueueId] 为该帧 `playback.progressOwnerQueueId`（投影基准戳）。
 * `SyncedLyrics` 与所呈词表属主 `linesOwnerQueueId`（`ui.queueId`）比对，
 * 不符显 0——位置流与 `ui`（标题/词表）分属两条独立发布流。
 */
internal data class LyricPosition(
    val positionMs: Long,
    val ownerQueueId: Long?,
)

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
    private val localCovers: DownloadedCoverIndex,
    /**
     * 切歌接收闸的时钟缝——测试注入假钟钉「到期放行/窗内重武装」时序
     * （`TransientRetryTracker.nowMs`/`StreamUrlResolver.nowMs` 同款注入口径）；
     * 默认 `TimeSource.Monotonic` 单调钟，不随校时跳变。
     */
    private val markNow: () -> TimeSource.Monotonic.ValueTimeMark = {
        TimeSource.Monotonic.markNow()
    },
    /**
     * `playback` 源测试缝（R5-03）：默认 null 取 `controller.playback`。
     * 合流投影已被属主判据收编——错序帧（current=B 而帧戳 A）在生产路径
     * 不可达；注入 `MutableStateFlow` 才能把它送到 `progressOwnerOk`
     * 末道比对真决策面前钉「闸拒显 0 / 戳追平恢复」。
     */
    private val playbackSource: StateFlow<PlaybackUiState>? = null,
    private val isForeground: StateFlow<Boolean> = MutableStateFlow(true),
) : ViewModel() {

    /** 歌词屏 UI 态（§13.5 语义：loading/ready/empty 由 lines+loading 派生） */
    data class LyricsUiState(
        val trackId: String? = null,
        /**
         * 所呈内容（标题/词表）属主的队列条目身份（R4-01 配对锚）：
         * `load()` 置**所捕条目** queueId——同曲时择优最新活条目（R6-01：
         * 捕 (B,id2) 后取消-join 窗内 current 可再翻同曲 (B,id3)，轻量
         * 收集器就位前的缺口由发布期择优收口），track==null 支归 null；
         * 同曲异条目（重复入队）由 queueId 轻量收集器跟进——词表按
         * trackId 复用不 reload，时钟锚须随条目实例走
         */
        val queueId: Long? = null,
        val trackName: String = "",
        val artistText: String = "",
        val loading: Boolean = false,
        val lines: List<LyricLine> = emptyList(),
        val synced: Boolean = false,
        val source: String? = null,
        /** 词属主键（web lyricOwnerKey 口径）：song-meta 读写挂载 id；null 回退 trackId */
        val ownerId: String? = null,
        /** §4.10 song-meta 偏移（正值=歌词提前显示：displayTime = positionMs + offsetMs） */
        val offsetMs: Int = 0,
        val savingOffset: Boolean = false,
        val offsetSaveFailed: Boolean = false,
        /** §13.4 显示模式：dual 双语 / original 仅原文 / translation 仅译文（持久化） */
        val displayMode: String = SettingsRepository.DEFAULT_LYRIC_DISPLAY_MODE,
        /** §13.4 歌词字号缩放（lyric_font_scale 持久化，0.8–1.6） */
        val fontScale: Float = SettingsRepository.DEFAULT_LYRIC_FONT_SCALE,
        /** 当前曲已手选绑定词源（顶栏「换词」钮 active 态依据） */
        val manualBound: Boolean = false,
    )

    val queueState: StateFlow<QueueState> = controller.queueState
    val playback: StateFlow<PlaybackUiState> = playbackSource ?: controller.playback

    private val _ui = MutableStateFlow(LyricsUiState())
    val ui: StateFlow<LyricsUiState> = _ui.asStateFlow()

    /**
     * 手选词源面板态（lyric-manual.js UI 层——「级联是系统判官，错配时用户是终审」）：
     * - `Closed`：面板关（初态/关屏/换曲清态归宿）；
     * - `Loading`：开屏在途——候选池与当前绑定态并发取；
     * - `Ready`：落地态——`trackId` 属主快照 + 候选列 + `bound` 当前手选行 +
     *   `busy` 写在途防连点。
     * 读口失败语义在 repo 侧已归一（候选故障→空池、绑定读故障→null——「没挑过」
     * 是常态结局），UI 不再单设 Error 态；写口失败经 [notice] toast。
     */
    sealed interface LyricPickerState {
        data object Closed : LyricPickerState
        data object Loading : LyricPickerState

        data class Ready(
            /**
             * 属主曲 id（`openPicker` 所捕快照）：pick/unbind 写口锚——绑定是
             * 曲级写不是播级写，残留 Ready 在 `queueState.current` 翻曲后仍须落
             * **开屏曲**，不得 live-read current 错绑新曲（SF-1；
             * `SourcePickerViewModel.Ready.trackId` 同款属主快照口径）。
             */
            val trackId: String,
            val candidates: List<LyricCandidate>,
            /** 当前手选绑定（未绑/读故障 → null——不挂「恢复自动匹配」钮） */
            val bound: ManualLyricHit?,
            /** pick/unbind 在途——行与解绑钮禁点防连点 */
            val busy: Boolean = false,
        ) : LyricPickerState
    }

    private val _candidateState = MutableStateFlow<LyricPickerState>(LyricPickerState.Closed)
    val candidateState: StateFlow<LyricPickerState> = _candidateState.asStateFlow()

    /**
     * 一次性提示（QueueViewModel.notice 同款收口）：pick/unbind 成败 toast，
     * 由歌词屏 Scaffold 的 PixelSnackbarHost 消费。
     */
    private val _notice = Channel<String>(Channel.BUFFERED)
    val notice: Flow<String> = _notice.receiveAsFlow()

    /**
     * §17.6 歌词高亮 <200ms：`playback` 上游为 500ms 轮询（§8.3），
     * 播放中按发射时刻内插推进显示位置；暂停/seek 跳变随新发射重置基准。
     * R4-01：载 [LyricPosition]（位置+投影基准戳）——终配对在 `SyncedLyrics`
     * 收集点完成（与所呈词表属主 `ui.queueId` 比对），本流只管携戳喂值。
     */
    private val _lyricPositionMs = MutableStateFlow(LyricPosition(0L, null))
    // internal：载 internal [LyricPosition]——消费面 LyricsScreen/SyncedLyrics
    // 与 unitTest 同模块，不出模块边界
    internal val lyricPositionMs: StateFlow<LyricPosition> = _lyricPositionMs.asStateFlow()

    /**
     * 最近一次 playback 发射的单调钟时刻（流逝测量用单调钟，不随校时跳变）。
     * `TimeSource.Monotonic`/`AtomicReference` 承载原 `System.nanoTime`/`@Volatile`
     * 同义（kotlin.time 单调钟与 JVM nanoTime 同源；null=尚未收到首发射，
     * 与 `lastEmitAt=0` 哨兵同判据）。
     */
    private val lastEmitAt = AtomicReference<TimeSource.Monotonic.ValueTimeMark?>(null)

    /**
     * 切歌陈旧位置样本接收闸的到期戳（null=未武装）：
     * `load()` 检出 `track.id` 变更时把 `_lyricPositionMs` 钉 0 并武装到
     * `now + POSITION_STALE_GUARD_MS`——`playback` 合流的 `positionMs` 由
     * 500ms `_poll` 心跳缓存供值，换项提交窗内仍喂旧曲位置；闸窗内两写口
     * （collect 透传支/tick 内插支）一律丢弃样本，SyncedLyrics mount 见
     * position=0 天然停顶。仅 trackId 变更才武装——`prevId==null`（中歌
     * 开页）与同曲热重载（pick/unbind/rematch→bindingEvents）不冻锚。
     */
    private val positionHoldUntil = AtomicReference<TimeSource.Monotonic.ValueTimeMark?>(null)

    private val settingsWriteMutex = Mutex()
    private val offsetSaveMutex = Mutex()
    private var offsetSaveGen = 0L
    private var lastConfirmedOffsetMs = 0
    private var lastConfirmedOffsetGen = 0L
    private val loadGeneration = AtomicLong(0L)
    private var pickerSessionGen = 0L
    private var pickerJob: Job? = null
    private val bindingReloads = MutableSharedFlow<QueueItem>(extraBufferCapacity = 16)

    init {
        viewModelScope.launch {
            playback.collect { p ->
                // 闸内仍更新 lastEmitAt 基线——否则闸过期后首个 tick 会
                // 按「闸前最后一次发射」外推，内插凭空跳变
                lastEmitAt.store(TimeSource.Monotonic.markNow())
                // 切歌闸窗内丢弃陈旧位置样本（_poll 缓存的换项前位置）
                if (!positionHoldActive()) {
                    // R3-01 末道比对叠加 700ms 闸：闸外仍须属主戳校验——
                    // queueState 已翻而本帧 playback 滞留旧投影时按 0 喂
                    _lyricPositionMs.value = LyricPosition(
                        if (progressOwnerOk(p)) p.positionMs else 0L,
                        p.progressOwnerQueueId,
                    )
                }
            }
        }
        viewModelScope.launch {
            // 仅在前台且播放中才跑 120ms 高亮内插；暂停或退后台立即挂起，避免后台 8.3Hz 持续唤醒 CPU
            combine(
                isForeground,
                playback.map { it.isPlaying }.distinctUntilChanged(),
            ) { fg, playing -> fg && playing }
                .distinctUntilChanged()
                .collectLatest { active ->
                    if (!active) return@collectLatest
                    while (true) {
                        delay(LYRIC_TICK_MS)
                        // 闸内整个跳过——连内插也不推进（陈旧样本外推正是跳底元凶）
                        if (positionHoldActive()) continue
                        val p = playback.value
                        // 首个 emission 前 lastEmitAt=null：退化透传（守卫防天文偏移）；
                        // 内插须乘倍速——2x 下媒体位置流逝速度同样翻倍，否则高亮滞后
                        val elapsed = lastEmitAt.load()
                            ?.elapsedNow()?.inWholeMilliseconds
                            ?.coerceIn(0L, MAX_INTERP_MS)
                            ?: 0L
                        // R3-01 末道比对：戳不符 → 0（不以滞留帧的 isPlaying/speed
                        // 外推——整条 p 对现 current 皆陈旧，非仅位置位）
                        _lyricPositionMs.value = LyricPosition(
                            when {
                                !progressOwnerOk(p) -> 0L
                                p.isPlaying -> p.positionMs + (elapsed * p.speed).toLong()
                                else -> p.positionMs
                            },
                            p.progressOwnerQueueId,
                        )
                    }
                }
        }

        viewModelScope.launch {
            settings.lyricDisplayMode.catch { settingsReadFailed(it) }.collect { mode ->
                _ui.update { it.copy(displayMode = mode) }
            }
        }
        viewModelScope.launch {
            settings.lyricFontScale.catch { settingsReadFailed(it) }.collect { scale ->
                _ui.update { it.copy(fontScale = scale) }
            }
        }

        // UGC 自动首配 / 手选词源绑定变更 → 仅当当前曲仍为该 id 时发出热重载事件，
        // 与换曲流合入同一 collectLatest 管道，确保同曲并发 load 互斥且按世代裁决（D-H3）
        viewModelScope.launch {
            lyrics.bindingEvents.collect { id ->
                val cur = queueState.value.current
                if (_ui.value.trackId == id && cur?.track?.id == id) {
                    bindingReloads.tryEmit(cur)
                }
            }
        }

        // R4-01 轻量收集器：同曲异条目（重复入队/整列重建同 track.id）不触发
        // load()（track.id 去重），所呈条目身份 queueId 由本收集器跟进——
        // 词表复用而时钟锚随条目实例走。异曲 A→B 时 `_ui.trackId` 尚为 A →
        // 不先动，由 load() 携内容原子翻转（配对始终同源）；与下方 track
        // 收集器次序无关——load 先跑则本写幂等，后跑则 trackId 已翻 B 条件
        // 成立同写 B
        // N-1：所捕条目随发射载进 `_ui.update`——属主判定与写同框原子完成，
        // 不再有「发射时读 qid、落笔时重读 live current」两读窗
        viewModelScope.launch {
            queueState
                .map { it.current }
                .distinctUntilChanged { a, b -> a?.queueId == b?.queueId }
                .collect { item ->
                    _ui.update { u ->
                        if (item?.track?.id == u.trackId) {
                            u.copy(queueId = item?.queueId)
                        } else {
                            u
                        }
                    }
                }
        }

        // 换曲 + 同曲绑定热重载合流进同一 collectLatest：上一趟未完直接取消，
        // 避免 bindingEvents 与换曲 load() 并发落笔覆盖彼此；仅真换曲才关手选面板
        // 并取消在途 pickerJob（同曲热重载保留面板由 pick/unbind 自行决定收留）
        viewModelScope.launch {
            val trackChanges: Flow<Pair<QueueItem?, Boolean>> = queueState
                .map { it.current }
                .distinctUntilChanged { a, b -> a?.track?.id == b?.track?.id }
                .map { it to true }
            val reloads: Flow<Pair<QueueItem?, Boolean>> = bindingReloads
                .map { it to false }
            merge(trackChanges, reloads).collectLatest { (item, trackChanged) ->
                if (trackChanged) {
                    pickerSessionGen++
                    pickerJob?.cancel()
                    pickerJob = null
                    _candidateState.value = LyricPickerState.Closed
                }
                load(item)
            }
        }
    }

    /**
     * R3-01 渲染期末道属主比对（`_lyricPositionMs` 两写口共用）：[p] 携带的
     * 投影基准戳 `progressOwnerQueueId`（combine 投影所见的 `queueState.current`
     * 条目身份）与现 `queueState.current` 比对——item 与 progress 分属两条
     * 独立发布流，`queueState` 已翻进而本帧 playback 仍滞留旧投影时戳不符
     *（(B, A旧位) 混配窗）→ false，调用点按 0 喂。current 与戳双 null
     *（空队/IDLE）视为相符——该帧 positionMs 本即投影 (0,0)。
     */
    private fun progressOwnerOk(p: PlaybackUiState): Boolean =
        p.progressOwnerQueueId == queueState.value.current?.queueId

    /**
     * 切歌接收闸——武装窗内（`markNow() < 到期戳`）为 true。到期自动放行；
     * 窗内再次切歌由 `load()` 按新事件重武装。
     */
    private fun positionHoldActive(): Boolean {
        val until = positionHoldUntil.load() ?: return false
        return markNow() < until
    }

    /**
     * 取词主链。[item] 为收集器/bindingEvents 所捕的**整条 QueueItem**（R5-01：
     * trackId/queueId/title 全部取自所捕条目——捕 B 时即便 current 已翻 C，
     * 也发布 (B,B) 一致帧，随后 collectLatest 的 load(C) 原子翻转）。
     * `queueState.value.current` 的仅一回读是下方 publishItem 的**同曲择优**：
     * 仅当活条目 track.id 与所捕条目一致才采纳活条目（含其 queueId），
     * 异曲活条目不回灌——这是后续改动必须保的不变式。
     *
     * R6-01 同曲择优活条目锚：发布 ui 前若 `queueState.current` 与所捕条目
     * 同 `track.id`（捕 (B,id2) 后取消-join 窗内 current 已翻同曲新条目
     * (B,id3)——轻量收集器在 `_ui.trackId` 尚为 A 时已先消费 id3 不写、
     * track.id 去重又让 (B,id3) 不再进 load，仍发捕条目则锚永滞 id2），
     * 锚改取**最新活条目**（`publishItem`）——与轻量收集器同语义，把其
     * 就位前的缺口在发布期收口；异曲 fallback 所捕条目自身（(B,id2)
     * 一致帧）。
     */
    private suspend fun load(item: QueueItem?) {
        val gen = loadGeneration.incrementAndFetch()
        val publishItem =
            queueState.value.current?.takeIf { it.track.id == item?.track?.id } ?: item
        val track = publishItem?.track
        // track.id 变更检出须在 `_ui` 覆写前捕（写后 prevId 已失真）；
        // `prevId==null`（冷启/队列清空后首曲）与同曲热重载不武装不钉 0
        val prevId = _ui.value.trackId
        if (prevId != null && prevId != track?.id) {
            // 切歌（含队列清空 publishItem==null——归 0 无害，空态分支拦截）：
            // 位置钉 0 + 武装接收闸，窗内陈旧样本/内插一律丢弃；
            // 复位帧属主戳即所呈条目自身（publishItem==null 支 → null）
            _lyricPositionMs.value = LyricPosition(0L, publishItem?.queueId)
            positionHoldUntil.store(markNow() + POSITION_STALE_GUARD_MS.milliseconds)
        }
        if (track == null) {
            offsetSaveGen++
            lastConfirmedOffsetMs = 0
            lastConfirmedOffsetGen = offsetSaveGen
            _ui.value = LyricsUiState(
                displayMode = _ui.value.displayMode,
                fontScale = _ui.value.fontScale,
            )
            return
        }
        offsetSaveGen++
        lastConfirmedOffsetMs = 0
        lastConfirmedOffsetGen = offsetSaveGen
        _ui.value = LyricsUiState(
            trackId = track.id,
            queueId = publishItem?.queueId,
            trackName = track.name,
            artistText = track.artistsText,
            loading = true,
            displayMode = _ui.value.displayMode,
            fontScale = _ui.value.fontScale,
            // 同曲热重载（pick/unbind/rematch 命中经 bindingEvents → load）保留
            // 绑定态——重建默认 false 会让「换词」钮 active 闪 true→false→true；
            // 换曲属主已易，旧曲绑定态对新曲无义不带入
            manualBound = _ui.value.trackId == track.id && _ui.value.manualBound,
        )
        // meta 校准键（web lyricOwnerKey 口径）：file_/qq_/数字 id 曲词源可预知
        // （preOwnerKey）——取词与 song-meta 偏移并行不白等 RTT；UGC 曲词源经绑定
        // 水合/首配才知，延到取词完成后按 result.ownerId ?: track.id 查
        val preKey = lyrics.preOwnerKey(track)
        val (result, ownerKey, offset) = coroutineScope {
            val resultDeferred = async {
                runSuspendCatching { lyrics.fetch(track) }.getOrNull() ?: LyricsResult.Empty
            }
            val offsetDeferred = preKey?.let { key ->
                async { runSuspendCatching { lyrics.lyricOffsetMs(key) }.getOrDefault(0) }
            }
            val r = resultDeferred.await()
            val key = preKey ?: (r.ownerId ?: track.id)
            val off = offsetDeferred?.await()
                ?: runSuspendCatching { lyrics.lyricOffsetMs(key) }.getOrDefault(0)
            Triple(r, key, off)
        }
        var applied = false
        _ui.update {
            if (gen == loadGeneration.load() && it.trackId == track.id) {
                applied = true
                it.copy(
                    loading = false,
                    lines = result.lines,
                    synced = result.synced,
                    source = result.source,
                    ownerId = ownerKey,
                    offsetMs = offset,
                    savingOffset = false,
                    offsetSaveFailed = false,
                    // 同步探针——读点在 fetch 内部 manualHitOrNull/resolve 落账之后，键可靠
                    manualBound = lyrics.hasManualBinding(track.id),
                )
            } else it   // 取词返回时曲目已切换或同曲已启动新一轮热重载 → 丢弃
        }
        if (applied) {
            offsetSaveGen++
            lastConfirmedOffsetMs = offset
            lastConfirmedOffsetGen = offsetSaveGen
            postProcessTranslation(track, result, gen)
            // 仅在仍为本轮有效属主时触发后台自动首配，防已被切歌作废的旧 load 误烧本曲唯一 rematch 槽
            if (isUgcTrack(track) && result.lines.none { it.timeMs >= 0L } &&
                !lyrics.hasManualBinding(track.id)
            ) {
                appScope.launch { lyrics.rematchUnbound(track) }
            }
        }
    }

    /**
     * §10.3 AI 译文后贴（A3，对齐 web postProcessLyrics ②号步）：主词落屏后后台取
     * `/ai/lyric-translate` 译文 LRC，按时间窗附着回写 `lines`。译文是增强不是门禁——
     * 全链 runCatching 静默。
     *
     * 跑在注入的 ApplicationScope（非 viewModelScope）：切歌不中止在途翻译，
     * 服务端完成即落库、下次命中零成本（web 同策略）；回写前查 trackId 属主。
     */
    private fun postProcessTranslation(track: Track, result: LyricsResult, gen: Long) {
        if (!result.synced ||
            result.lines.none { it.timeMs >= 0L } ||
            result.lines.any { it.translation != null }
        ) {
            return
        }
        val lyricId = lyrics.translatableLyricId(track, result) ?: return
        appScope.launch {
            runSuspendCatching {
                if (!lyrics.aiEnabled()) return@runSuspendCatching
                val tlyric = lyrics.lyricTranslation(lyricId) ?: return@runSuspendCatching
                // 服务端某路径漏发 [offset:] 时用主词 offset 兜底——否则译文整体失窗
                // 静默不附着。rawLrc 走 bundleCached 零成本复用在途 bundle；
                // file_ 词源虽携 raw 原文，但 file_ 曲不可达此路径——
                // translatableLyricId 对 file_ id 恒归 null
                val fb = LrcParser.offsetMs(lyrics.rawLrc(track))
                val trans = LrcParser.parse(tlyric, fallbackOffsetMs = fb)
                if (trans.isEmpty()) return@runSuspendCatching
                // 用结果里的 result.lines（已含 romaji/原译文态）原地补译——不重抓主词
                val merged = attachTranslations(result.lines, trans)
                _ui.update {
                    if (gen == loadGeneration.load() && it.trackId == track.id && it.lines === result.lines) {
                        it.copy(lines = merged)
                    } else {
                        it
                    }
                }
            }
        }
    }

    /**
     * 点行跳播：显示时刻 - 用户偏移 = 媒体位置（仅 synced 行可调）。
     * R6-02/R7-01：所呈行属主戳与偏移由**组合期**快照实例绑定传入
     *（LyricsScreen 经 [lyricLineClick] 闭包持本帧 `LyricsUiState`
     * 实例——残留行的旧回调携旧条目戳）——命令内不回读 `_ui`：残帧
     * 回调在 `_ui` 已翻 B 后再读会取到 B 戳让 A 行时间戳过校验；
     * `_ui` 清空间隙则取 null 绕开 QM 属主闸。
     * [ownerQueueId]==null → **fail-closed 不 seek**（无属主的行不可
     * 命任何条目——残帧/无条目态都不放行）。
     */
    fun seekToLine(line: LyricLine, ownerQueueId: Long?, offsetMs: Int) = launch {
        if (line.timeMs < 0) return@launch
        if (ownerQueueId == null) return@launch   // fail-closed：无属主戳不 seek
        controller.seekTo(
            (line.timeMs - offsetMs).coerceAtLeast(0L),
            ownerQueueId,
        )
    }

    /**
     * 行点击回调的**组合期快照**缝（R7-01）：返回 lambda 闭包持 [uiState]
     * 实例——`LyricsScreen` 的 `ui` 是 `by collectAsStateWithLifecycle()`
     * 委托属性，行回调 lambda 内直读 `ui.queueId`/`ui.offsetMs` 会在
     * **点击时刻**求值取到新帧（残行携 B 戳+B 偏移让 A 行时间戳过
     * QM 校验寻 B）。经本缝绑定的残行旧 lambda 仍携所呈帧属主戳+
     * 偏移——`seekToLine` 送抵 QM `expectedQueueId` 变异点校验按
     * 旧戳拒动新条目。
     */
    internal fun lyricLineClick(uiState: LyricsUiState): (LyricLine) -> Unit = { line ->
        seekToLine(line, uiState.queueId, uiState.offsetMs)
    }

    fun togglePlayPause() = launch { controller.togglePlayPause() }

    fun previous() = launch { controller.previous() }

    /** = `QueueManager.skipToNext`（不走 player.seekToNext——loop ONE 下语义漂移，§9.4） */
    fun next() = launch { controller.next() }

    /** Read/modify/write inside the mutex so rapid taps advance the last saved choice. */
    fun cycleDisplayMode() {
        saveLyricSetting {
            val next = nextLyricDisplayMode(settings.lyricDisplayMode.first())
            settings.setLyricDisplayMode(next)
            _ui.update { it.copy(displayMode = next) }
        }
    }

    /** ±0.5s 校准：乐观更新 + PUT /song-meta/<ownerId>；失败回滚并标 offsetSaveFailed */
    fun adjustOffset(deltaMs: Int) {
        val cur = _ui.value
        val trackId = cur.trackId ?: return
        val ownerKey = cur.ownerId ?: trackId    // 校准随词源走（web lyricOwnerKey 同键）
        val next = (cur.offsetMs + deltaMs).coerceIn(OFFSET_RANGE)
        if (next == cur.offsetMs) return
        if (!cur.savingOffset) {
            lastConfirmedOffsetMs = cur.offsetMs
        }
        val gen = ++offsetSaveGen
        _ui.update { it.copy(offsetMs = next, savingOffset = true, offsetSaveFailed = false) }
        viewModelScope.launch {
            offsetSaveMutex.withLock {
                if (gen != offsetSaveGen || _ui.value.trackId != trackId) return@withLock
                val ok = lyrics.setLyricOffsetMs(ownerKey, next)
                if (_ui.value.trackId != trackId) return@withLock
                if (ok && gen > lastConfirmedOffsetGen) {
                    lastConfirmedOffsetMs = next
                    lastConfirmedOffsetGen = gen
                }
                if (gen != offsetSaveGen) return@withLock
                val rollback = lastConfirmedOffsetMs
                _ui.update {
                    if (it.trackId != trackId) it else it.copy(
                        offsetMs = if (ok) it.offsetMs else rollback,   // 失败回滚
                        savingOffset = false,
                        offsetSaveFailed = !ok,
                    )
                }
            }
        }
    }

    /** 复位到 0（§10.3：PUT 0 = 复位） */
    fun resetOffset() {
        val cur = _ui.value
        if (cur.offsetMs == 0) return
        adjustOffset(-cur.offsetMs)
    }

    fun adjustFontScale(delta: Float) {
        saveLyricSetting {
            val current = settings.lyricFontScale.first()
            val next = nextFontScale(current, delta)
            if (next != current) settings.setLyricFontScale(next)
            _ui.update { it.copy(fontScale = next) }
        }
    }

    private fun saveLyricSetting(write: suspend () -> Unit) {
        viewModelScope.launch {
            try {
                settingsWriteMutex.withLock { write() }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _notice.trySend("保存歌词设置失败，请重试")
            }
        }
    }

    private fun settingsReadFailed(error: Throwable) {
        if (error !is Exception || error is CancellationException) throw error
        _notice.trySend("读取歌词设置失败，请重试")
    }

    // ── 手选词源（lyric-manual.js UI 层，数据面四读写在 LyricsRepository）──

    /**
     * 开手选面板：候选池与当前绑定态并发取（互不阻塞——绑定读口本就是
     * `bundle()` 链顶同一份 `manualHitOrNull`）。竞关/换曲丢弃落屏：
     * 仅当态仍 `Loading` 且属主曲未易才写 `Ready`。
     */
    fun openPicker() {
        val track = queueState.value.current?.track ?: return
        // 重入闸：非 Closed 态（Loading 在装 / Ready 已开）的入口连点直接拒——
        // 再发一遍候选池+绑定读口是纯双发，Ready 重进也无刷新语义只会盖现态
        if (_candidateState.value != LyricPickerState.Closed) return
        val sessionGen = ++pickerSessionGen
        _candidateState.value = LyricPickerState.Loading
        pickerJob?.cancel()
        pickerJob = viewModelScope.launch {
            val (list, bound) = coroutineScope {
                val candidates = async { lyrics.manualLyricCandidates(track) }
                val binding = async { lyrics.manualLyricBinding(track) }
                candidates.await().distinctBy { it.extId } to binding.await()
            }
            if (sessionGen != pickerSessionGen) return@launch
            _candidateState.update {
                if (it is LyricPickerState.Loading &&
                    queueState.value.current?.track?.id == track.id
                ) {
                    LyricPickerState.Ready(trackId = track.id, candidates = list, bound = bound)
                } else {
                    it
                }
            }
        }
    }

    fun dismissPicker() {
        pickerSessionGen++
        pickerJob?.cancel()
        pickerJob = null
        _candidateState.value = LyricPickerState.Closed
    }

    /**
     * 点名候选绑定（`POST /lyric/manual`）：busy 闸防连点；成功发 notice +
     * 关面板。词面热重载不在此刷——repo 侧 `bindingEvents.emit` 由上方
     * 既有 collect 收口（与 rematchUnbound 命中同链路）。
     */
    fun pick(candidate: LyricCandidate) {
        val ready = _candidateState.value as? LyricPickerState.Ready ?: return
        if (ready.busy) return
        // SF-1：写目标锚 `Ready.trackId`（openPicker 属主快照）——残留面板在
        // current 翻曲后仍可点，绑定是曲级写须落**开屏曲**，不随 live current
        // 错绑新曲。repo 写口仅消费 `track.id`（POST id / manualOwners /
        // bundleInvalidate / bindingEvents 同键），故以属主 id 重建 Track 喂签名
        val track = Track(id = ready.trackId)
        val sessionGen = pickerSessionGen
        _candidateState.value = ready.copy(busy = true)
        viewModelScope.launch {
            val ok = lyrics.pickManualLyric(track, candidate)
            val sameSession = sessionGen == pickerSessionGen
            val stillCurrentTrack = queueState.value.current?.track?.id == track.id
            if (ok) {
                if (sameSession || stillCurrentTrack) {
                    _notice.trySend("已切换为 ${lyricSourceLabel(candidate.source)} 词源")
                }
                if (sameSession) {
                    _candidateState.update { st ->
                        if (st is LyricPickerState.Ready && st.trackId == track.id) {
                            LyricPickerState.Closed
                        } else {
                            st
                        }
                    }
                }
            } else {
                if (sameSession || stillCurrentTrack) {
                    _notice.trySend("切换词源失败，请稍后再试")
                }
                if (sameSession) {
                    _candidateState.update { st ->
                        if (st is LyricPickerState.Ready &&
                            st.trackId == track.id &&
                            stillCurrentTrack
                        ) {
                            st.copy(busy = false)
                        } else {
                            st
                        }
                    }
                }
            }
        }
    }

    /**
     * 解绑恢复自动级联（`DELETE /lyric/manual`，服务端幂等）：成功留面板并把
     * 绑定态清 null（用户可续挑别源/直接收面板）；失败绑态原样保留。
     * 词面热重载同 pick——`bindingEvents` 收口。
     */
    fun unbind() {
        val ready = _candidateState.value as? LyricPickerState.Ready ?: return
        if (ready.busy) return
        // SF-1：同 pick——解绑目标锚 `Ready.trackId` 属主快照，残留窗内不
        // 误摘新曲的绑定（repo 写口仅消费 `track.id`）
        val track = Track(id = ready.trackId)
        val sessionGen = pickerSessionGen
        _candidateState.value = ready.copy(busy = true)
        viewModelScope.launch {
            val ok = lyrics.unbindManualLyric(track)
            val sameSession = sessionGen == pickerSessionGen
            val stillCurrentTrack = queueState.value.current?.track?.id == track.id
            if (sameSession || stillCurrentTrack) {
                _notice.trySend(if (ok) "已恢复自动匹配" else "操作失败，请稍后再试")
            }
            if (sameSession) {
                _candidateState.update { st ->
                    if (st is LyricPickerState.Ready &&
                        st.trackId == track.id &&
                        stillCurrentTrack
                    ) {
                        st.copy(bound = if (ok) null else st.bound, busy = false)
                    } else {
                        st
                    }
                }
            }
        }
    }

    /** N-g：本地 `.cover` 工件优先——与 Player/Queue 同构（远端链兜底） */
    fun coverUrl(track: Track, sizePx: Int = 96): String? =
        localCovers.coverUri(track.id) ?: coverUrl(track, serverUrlStore, sizePx)

    private fun launch(block: suspend () -> Unit) {
        viewModelScope.launch { block() }
    }

    companion object {
        /** ±0.5s 步进 */
        const val OFFSET_STEP_MS = 500

        /** §13.4 歌词字号步进（取值域 = SettingsRepository.LYRIC_FONT_SCALE_RANGE） */
        const val FONT_SCALE_STEP = 0.1f

        /** song-meta 取值域（LyricsRepository 同口径 ±300s） */
        val OFFSET_RANGE = -300_000..300_000

        /** 歌词位置内插节拍（高亮延迟 <200ms 达标余量） */
        const val LYRIC_TICK_MS = 120L

        /**
         * 切歌位置接收闸窗宽：`POSITION_POLL_MS`(500) 心跳周期 + 播放器换项
         * 提交余量(200)——窗内 `_poll` 缓存的换项前位置样本一律视为陈旧。
         */
        const val POSITION_STALE_GUARD_MS = 700L

        /** 内插上限：发射间隔 500ms，超界视为发射异常不外推 */
        private const val MAX_INTERP_MS = 1_500L
    }
}

// ── 纯逻辑 helpers（JVM 可测，§15）──

/**
 * §13.4 高亮行：`lines.lastIndexWhere { timeMs <= positionMs + offsetMs }`。
 * Precondition: synced [lines] must be sorted ascending by `timeMs >= 0` (as produced by
 * `LrcParser.parse`). Unsynced sentinel lines (`timeMs == -1`) or inverted endpoints fall
 * back to linear scan; all lines after `positionMs + offsetMs` → `-1`.
 */
internal fun currentLyricIndex(
    lines: List<LyricLine>,
    positionMs: Long,
    offsetMs: Long,
): Int {
    if (lines.isEmpty()) return -1
    val target = positionMs + offsetMs
    if (lines.first().timeMs >= 0L && lines.last().timeMs >= lines.first().timeMs) {
        var lo = 0
        var hi = lines.lastIndex
        var ans = -1
        var ordered = true
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val t = lines[mid].timeMs
            if (t < 0L) {
                ordered = false
                break
            }
            if (t <= target) {
                ans = mid
                lo = mid + 1
            } else {
                hi = mid - 1
            }
        }
        if (ordered) return ans
    }
    return lines.indexOfLast { it.timeMs >= 0L && it.timeMs <= target }
}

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
