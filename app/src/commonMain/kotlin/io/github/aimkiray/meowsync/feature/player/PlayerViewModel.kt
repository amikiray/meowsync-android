package io.github.aimkiray.meowsync.feature.player

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.aimkiray.meowsync.core.data.DownloadState
import io.github.aimkiray.meowsync.core.data.LibraryPlaylistBrief
import io.github.aimkiray.meowsync.core.data.PlaylistCacheRepository
import io.github.aimkiray.meowsync.core.data.SettingsRepository
import io.github.aimkiray.meowsync.core.data.SyncRepository
import io.github.aimkiray.meowsync.core.download.TrackDownloadManager
import io.github.aimkiray.meowsync.core.model.Track
import io.github.aimkiray.meowsync.core.network.ServerUrlProvider
import io.github.aimkiray.meowsync.core.playback.PlaybackController
import io.github.aimkiray.meowsync.core.playback.QueueManager
import io.github.aimkiray.meowsync.core.playback.QueueState
import io.github.aimkiray.meowsync.core.playback.PlaybackUiState
import io.github.aimkiray.meowsync.core.download.DownloadedCoverIndex
import io.github.aimkiray.meowsync.core.util.coverUrl
import io.github.aimkiray.meowsync.core.util.coverUrls
import io.github.aimkiray.meowsync.core.util.runSuspendCatching
import io.github.aimkiray.meowsync.feature.downloads.downloadSourcePlaylistId
import io.github.aimkiray.meowsync.feature.downloads.enqueueResultNotice
import io.github.aimkiray.meowsync.feature.downloads.removeDownloadsWithNotice
import io.github.aimkiray.meowsync.feature.playlist.playlistAppendNotice
import io.github.aimkiray.meowsync.feature.playlist.playlistCreateAndAppendNotice
import io.github.aimkiray.meowsync.ui.components.userMessage
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * §13.2/§13.4 player 屏与 MiniPlayer 共用的 UI 门面。
 *
 * 状态全部透传 `PlaybackController`/`QueueManager` 单例流——MiniPlayer
 *（activity 作用域）与 PlayerScreen（backstack 作用域）各持实例也不丢状态。
 * 结构编辑与播放命令均经 `viewModelScope` 下发，瞬态提示走 [notice]。
 */
class PlayerViewModel(
    private val controller: PlaybackController,
    private val queueManager: QueueManager,
    private val settings: SettingsRepository,
    private val downloads: TrackDownloadManager,
    private val serverUrlStore: ServerUrlProvider,
    private val localCovers: DownloadedCoverIndex,
    private val playlistCache: PlaylistCacheRepository,
    private val sync: SyncRepository,
) : ViewModel() {

    /** 队列唯一事实源（§9.1） */
    val queueState: StateFlow<QueueState> = controller.queueState

    /**
     * 播放态合一流（§8.3）：意图/状态/错误 = QueueManager 事件镜像（即沿），
     * positionMs/bufferedMs = controller 500ms 轮询心跳——合流在
     * `PlaybackController.playback` 收口，本屏与 MiniPlayer 同读。
     */
    val playback: StateFlow<PlaybackUiState> = controller.playback

    /** 默认音质（QualitySheet 展示/写入，§14 设置项）；WhileSubscribed 免空转 */
    val audioQuality: StateFlow<Int> = settings.audioQuality
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SettingsRepository.DEFAULT_AUDIO_QUALITY)

    /**
     * trackId → downloads.state（下载按钮/徽标的数据源，§11.5 口径）。
     * Eagerly 保活——单曲入口提示文案改由 `enqueue` 结果回传（F2），
     * 本流只喂 UI 徽标。
     */
    val downloadStates: StateFlow<Map<String, DownloadState>> = downloads.downloads
        .map { rows -> rows.associate { it.trackId to it.state } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())

    /**
     * 瞬态提示（snackbar/Toast 一次性消费，Channel 防丢防重放）。
     * 消费方：`PlayerScreen`/`QueueScreen` snackbar、`MiniPlayer` Toast。
     */
    private val _notice = Channel<String>(Channel.BUFFERED)
    val notice: Flow<String> = _notice.receiveAsFlow()

    /**
     * §8.7 封面 URL 归一（file_ 曲经 ServerUrlProvider 拼服务端路径）。
     * S8：已下载曲本地 `.cover` 工件优先——`file://` URI 离线/免代取直读；
     * 未命中落回远端链，行为不变。
     */
    fun coverUrl(track: Track, sizePx: Int): String? =
        localCovers.coverUri(track.id) ?: coverUrl(track, serverUrlStore, sizePx)

    /** §8.7 封面候选链——本地工件居链首，其后维持远端候选（工件被删时顺链回退） */
    fun coverUrls(track: Track, sizePx: Int): List<String> =
        listOfNotNull(localCovers.coverUri(track.id)) + coverUrls(track, serverUrlStore, sizePx)

    // ── 播放控制（§17.6：按钮链路与 QueueManager 语义一致）──

    fun togglePlayPause() = launch { controller.togglePlayPause() }

    /** = `QueueManager.skipToNext`（不走 player.seekToNext——loop ONE 下语义漂移，§9.4） */
    fun next() = launch { controller.next() }

    fun previous() = launch { controller.previous() }

    /**
     * 条内 seek（R5-02 手势-命令属主链）：[expectedQueueId] 携发起条目的
     * `QueueItem.queueId`——手势键帧条目已非 current 时 QueueManager 锁内
     * 丢弃；null = 无约束（非手势调用点）。
     */
    fun seekTo(positionMs: Long, expectedQueueId: Long? = null) =
        launch { controller.seekTo(positionMs, expectedQueueId) }

    fun toggleLoop() = launch { controller.toggleLoop() }

    fun toggleShuffle() = launch { controller.toggleShuffle() }

    /** §8.2 倍速：生效 + DataStore 持久化（PlaybackController 内部处理） */
    fun setSpeed(speed: Float) = launch {
        runSuspendCatching { controller.setSpeed(speed) }
            .onFailure { notify("倍速设置失败") }
    }

    /** player-media volume：当前/下次挂接播放器生效 + DataStore 持久化 */
    fun setVolume(volume: Float) = launch {
        runSuspendCatching { controller.setVolume(volume) }
            .onFailure { notify("音量设置失败") }
    }

    /** §14 默认音质单选（320000/192000；SettingsRepository 已约束取值域） */
    fun setAudioQuality(br: Int) = launch {
        runSuspendCatching { settings.setAudioQuality(br) }
            .onFailure { notify("音质设置失败") }
    }

    // ── 队列编辑（供 TrackMenuSheet / MiniPlayer 长按菜单）──

    /** §9.3 插到 currentIndex+1（「下一首播放」）；队列满 → QueueFullException → 提示 */
    fun addNext(track: Track) = launch {
        runSuspendCatching { queueManager.addNext(track) }
            .onSuccess { notify("已添加到下一首播放") }
            .onFailure { notify(queueFailureMessage(it)) }
    }

    /** §9.3 追加 Main queue 尾（「加入队列」） */
    fun addToQueue(track: Track) = launch {
        runSuspendCatching { queueManager.addToQueue(listOf(track)) }
            .onSuccess { notify("已加入队列") }
            .onFailure { notify(queueFailureMessage(it)) }
    }

    /**
     * §11.2 幂等入队下载当前曲（playlistId 带队列来源上下文）。
     * F2：判定+写入由引擎同一事务回传——幽灵 COMPLETED 行（行在件亡）
     * 在此走重排队自愈，不再被入队前的状态快照早退挡住。
     */
    fun download(track: Track) = launch {
        // S18：只登记列表形来源 id——SINGLE 源的 id=trackId 会污染
        // DownloadEntity.playlistId（archives「已下载 x」徽标 join 键）
        notify(
            enqueueResultNotice(
                downloads.enqueue(track, downloadSourcePlaylistId(queueState.value.source)),
            ),
        )
    }

    /** 单曲删下载（sheet「删除已下载」确认后落点；无行 = 空操作不报 notice） */
    fun deleteTrackDownload(track: Track) = launch {
        downloads.removeDownloadsWithNotice(listOf(track.id), ::notify)
    }

    // ── 「添加到歌单」（候选规格 B §D/§E：TrackMenuSheet 行 → picker + SyncRepository 写口）──

    /** picker 候选数据源（synced_playlist 存活集按 lib:index 序——上游已滤 index-only/single_song_） */
    val addablePlaylists: StateFlow<List<LibraryPlaylistBrief>> =
        playlistCache.addablePlaylists
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /**
     * 「添加到歌单」写口（picker 行选落点）：`appendTrackToPlaylist` 锁内
     * 读改写 + `localDirty` 标脏 + lib:index 重建 + 防抖回推由 SyncRepository
     * 收口；成败 notice 按 `playlistAppendNotice` 文案口径（异常路径
     * `userMessage` 兜底——web useAddToPlaylist 同款）。
     */
    fun addToPlaylist(track: Track, playlistId: String) = launch {
        runSuspendCatching { sync.appendTrackToPlaylist(playlistId, track) }
            .onSuccess { notify(playlistAppendNotice(it, track.name)) }
            .onFailure { notify(it.userMessage()) }
    }

    fun createPlaylistAndAdd(name: String, track: Track) = launch {
        runSuspendCatching { sync.createLocalPlaylistAndAppend(name, track) }
            .onSuccess { notify(playlistCreateAndAppendNotice(it)) }
            .onFailure { notify(it.userMessage()) }
    }

    private fun notify(message: String) {
        _notice.trySend(message)
    }

    private fun launch(block: suspend () -> Unit) {
        viewModelScope.launch { block() }
    }
}

// ── 纯逻辑 helpers（JVM 可测，§15 口径）──

/**
 * R3-01 渲染期末道属主比对的**真决策**（UI 三处共用——PlayerScreen
 * ownedPositionMs / MiniPlayer positionMs / LyricsScreen 底栏计时）：
 * `item`（`queueState.current` 或所呈条目 `ui.queueId`）与 `playback`
 * 分属两条独立发布流——queueState 已翻而本帧 playback 仍滞留旧投影时
 * `progressOwnerQueueId` 戳不符（(B, A旧位) 混配窗）→ 进度显 0；
 * 双双 null（空队/IDLE）视为相符——该帧 positionMs 本即投影 0。
 */
internal fun progressOwnerPosition(playback: PlaybackUiState, itemQueueId: Long?): Long =
    if (playback.progressOwnerQueueId == itemQueueId) playback.positionMs else 0L

/** "m:ss" / "h:mm:ss" 进度时间格式化（负值/NaN 归一为 0:00） */
internal fun formatDurationMs(ms: Long): String {
    val totalSec = (ms.coerceAtLeast(0L)) / 1000
    val h = totalSec / 3600
    val m = (totalSec % 3600) / 60
    val s = totalSec % 60
    // `"%d:%02d:%02d"/"%d:%02d".format` 等价手写：h/m/s 均为 Long 非负值——
    // %d 无前导零即原样 toString；%02d 等价 padStart(2,'0')（域内 m/s≤59，
    // 小时位 m≤59 同口径）
    fun pad2(v: Long) = v.toString().padStart(2, '0')
    return if (h > 0) "$h:${pad2(m)}:${pad2(s)}" else "$m:${pad2(s)}"
}

/** 进度条/细条分数：duration<=0 → 0f；结果夹取 [0,1] */
internal fun progressFraction(positionMs: Long, durationMs: Long): Float =
    if (durationMs <= 0L) 0f else (positionMs.toFloat() / durationMs).coerceIn(0f, 1f)

/** 倍速展示标签：1.0→"1.0x"、1.25→"1.25x"、0.5→"0.5x" */
internal fun speedLabel(speed: Float): String {
    // `"%.2f".format(Locale.US, speed)` 等价：HALF_UP（绝对值域，负半值离零）
    // 百位四舍五入后 Double.toString 最短串——与 trimEnd('0').trimEnd('.') 产出
    // 逐字一致（0.5→"0.5"、1.0→"1.0"、1.25→"1.25"；NaN/Inf 退化形亦同）
    val cents = kotlin.math.floor(kotlin.math.abs(speed.toDouble()) * 100.0 + 0.5) / 100.0 *
        kotlin.math.sign(speed.toDouble())
    var s = cents.toString()
    if ('.' !in s) s += ".0"
    return "${s}x"
}

/** SpeedSheet 档位（§8.2 SPEED_RANGE 0.5–3.0 内的常用档） */
internal val SPEED_OPTIONS = listOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 1.75f, 2.0f, 2.5f, 3.0f)

/** 音质档位标签（§14：320000 高音质 / 192000 标准） */
internal fun qualityLabel(br: Int): String = when (br) {
    SettingsRepository.QUALITY_HIGH -> "HQ"
    SettingsRepository.QUALITY_STANDARD -> "SQ"
    else -> "${br / 1000}k"
}

/** 下载状态 → 是否已完成（PlayerScreen 下载按钮态） */
internal fun isDownloaded(state: DownloadState?): Boolean = state == DownloadState.COMPLETED

/** 下载进行中（QUEUED/RUNNING → 按钮转菊花） */
internal fun isDownloading(state: DownloadState?): Boolean =
    state == DownloadState.QUEUED || state == DownloadState.RUNNING

/** 队列写操作失败归因（QueueFullException 文案即「队列已满 5000」） */
internal fun queueFailureMessage(e: Throwable): String =
    e.message?.takeIf { it.isNotBlank() } ?: "操作失败"
