package io.github.aimkiray.meowsync.feature.player

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.aimkiray.meowsync.core.data.LibraryPlaylistBrief
import io.github.aimkiray.meowsync.core.data.PlaylistCacheRepository
import io.github.aimkiray.meowsync.core.data.SyncRepository
import io.github.aimkiray.meowsync.core.download.DownloadedCoverIndex
import io.github.aimkiray.meowsync.core.download.TrackDownloadManager
import io.github.aimkiray.meowsync.core.model.Track
import io.github.aimkiray.meowsync.core.network.ServerUrlProvider
import io.github.aimkiray.meowsync.core.playback.QueueManager
import io.github.aimkiray.meowsync.core.playback.QueueState
import io.github.aimkiray.meowsync.core.util.coverUrl
import io.github.aimkiray.meowsync.core.util.runSuspendCatching
import io.github.aimkiray.meowsync.feature.downloads.downloadSourcePlaylistId
import io.github.aimkiray.meowsync.feature.downloads.enqueueResultNotice
import io.github.aimkiray.meowsync.feature.downloads.removeDownloadsWithNotice
import io.github.aimkiray.meowsync.feature.playlist.playlistAppendNotice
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
 * §13.4 queue 屏 VM：三区段数据源直接透传 `QueueManager.queueState`
 *（`previousCount`/`current`/`nextUp`/`mainQueue` 派生属性已在 QueueState 上，§9.1）。
 * 编辑命令（拖动排序/左滑删/清空待播）经 `viewModelScope` 下发，失败走 [notice]。
 */
class QueueViewModel(
    private val queueManager: QueueManager,
    private val downloads: TrackDownloadManager,
    private val serverUrlStore: ServerUrlProvider,
    private val localCovers: DownloadedCoverIndex,
    private val playlistCache: PlaylistCacheRepository,
    private val sync: SyncRepository,
) : ViewModel() {

    val queueState: StateFlow<QueueState> = queueManager.queueState

    /** 当前行「正在播放」指示器数据源 */
    val isPlaying: StateFlow<Boolean> = queueManager.playback
        .map { it.isPlaying }
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    private val _notice = Channel<String>(Channel.BUFFERED)
    val notice: Flow<String> = _notice.receiveAsFlow()

    /** S8：已下载曲本地 `.cover` 工件（file://）优先，远端链兜底 */
    fun coverUrl(track: Track, sizePx: Int = 96): String? =
        localCovers.coverUri(track.id) ?: coverUrl(track, serverUrlStore, sizePx)

    /**
     * 点击行跳播——按 `queueId` 传参，落点在 QueueManager 锁内实时解析
     *（点击→执行间隙下标可能因连播/编辑漂移，§9.3 防漂移口径与 removeByQueueId 同）。
     */
    fun playAtQueueId(queueId: Long) = launch {
        runSuspendCatching { queueManager.playAtQueueId(queueId) }
            .onFailure { notify(it.message ?: "无法播放该项") }
    }

    /**
     * §9.4 拖动排序落点：合法域 [currentIndex+1, size)——previous/current 禁拖，
     * UI 侧已按区段限制拖动手柄，这里仍 runSuspendCatching 兜底（拖中状态可能已变）。
     */
    fun move(fromIndex: Int, toIndex: Int) = launch {
        if (fromIndex == toIndex) return@launch
        runSuspendCatching { queueManager.moveQueueItem(fromIndex, toIndex) }
            .onFailure { notify("移动失败：${it.message ?: ""}".trim()) }
    }

    /**
     * 菜单「上移/下移」（拖拽的无障碍替代）：按 queueId 实时解析下标，
     * 落点夹取 [currentIndex+1, size-1] 合法域后委托 moveQueueItem。
     */
    fun moveByQueueId(queueId: Long, delta: Int) = launch {
        val s = queueState.value
        val idx = s.items.indexOfFirst { it.queueId == queueId }
        val min = s.currentIndex + 1
        val max = s.items.size - 1
        if (idx < min || min > max) return@launch
        val to = (idx + delta).coerceIn(min, max)
        if (to == idx) return@launch
        runSuspendCatching { queueManager.moveQueueItem(idx, to) }
            .onFailure { notify("移动失败：${it.message ?: ""}".trim()) }
    }

    /**
     * 按 queueId 定位删除——菜单/滑动手势发起时刻捕获的下标可能在操作间隙
     * 因自动连播/外部编辑前移而漂移，落点以实时下标为准。
     */
    fun removeByQueueId(queueId: Long) = launch {
        val idx = queueState.value.items.indexOfFirst { it.queueId == queueId }
        if (idx < 0) return@launch
        runSuspendCatching { queueManager.removeQueueItem(idx) }
            .onFailure { notify("移除失败：${it.message ?: ""}".trim()) }
    }

    /** §9.3 清空 NextUp 区段（保留 previous/current/main） */
    fun clearNextUp() = launch {
        runSuspendCatching { queueManager.clearNextUp() }
            .onFailure { notify("清空失败") }
    }

    fun togglePlayPause() = launch { queueManager.togglePlayPause() }

    /**
     * §9.3 顶栏循环钮：NONE→ALL→ONE→NONE。直驱 QueueManager（本 VM 惯例——
     * 播放/编辑命令均不经 PlaybackController；controller 端 `toggleLoop`
     * 亦只是 `queueManager.toggleLoopMode()` 的线程收口薄壳，viewModelScope
     * 已在 Main 上）。状态读口 = `queueState.loopMode` 镜像。
     */
    fun toggleLoop() = launch { queueManager.toggleLoopMode() }

    /** TrackMenuSheet 行内动作 */
    fun addNext(track: Track) = launch {
        runSuspendCatching { queueManager.addNext(track) }
            .onSuccess { notify("已添加到下一首播放") }
            .onFailure { notify(queueFailureMessage(it)) }
    }

    fun addToQueue(track: Track) = launch {
        runSuspendCatching { queueManager.addToQueue(listOf(track)) }
            .onSuccess { notify("已加入队列") }
            .onFailure { notify(queueFailureMessage(it)) }
    }

    fun download(track: Track) = launch {
        // F2：判定+写入由引擎同一事务回传——幽灵 COMPLETED 行（行在件亡）
        // 在此走重排队自愈，不再被入队前的状态快照早退挡住；
        // S18：只登记列表形来源 id——SINGLE 源的 id=trackId 会污染
        // DownloadEntity.playlistId（archives「已下载 x」徽标 join 键）
        notify(
            enqueueResultNotice(
                downloads.enqueue(track, downloadSourcePlaylistId(queueState.value.source)),
            ),
        )
    }

    // ── 行 ⋮「删除已下载」（download-refresh §5.4）──

    /** 行 ⋮ 双闸查表：`trackId → DownloadState?`（downloads Room 流驱动） */
    val downloadStates = downloads.downloads
        .map { rows -> rows.associate { it.trackId to it.state } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())

    /** 单曲删下载（sheet「删除已下载」确认后落点；无行 = 空操作不报 notice） */
    fun deleteTrackDownload(track: Track) = launch {
        downloads.removeDownloadsWithNotice(listOf(track.id), ::notify)
    }

    // ── 「添加到歌单」（候选规格 B §E 一致性扩展：行 ⋮ picker + SyncRepository 写口）──

    /** picker 候选数据源（synced_playlist 存活集按 lib:index 序——上游已滤 index-only/single_song_） */
    val addablePlaylists: StateFlow<List<LibraryPlaylistBrief>> =
        playlistCache.addablePlaylists
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** 「添加到歌单」写口（picker 行选落点；写路径与文案口径与 PlayerViewModel 同——`playlistAppendNotice`） */
    fun addToPlaylist(track: Track, playlistId: String) = launch {
        runSuspendCatching { sync.appendTrackToPlaylist(playlistId, track) }
            .onSuccess { notify(playlistAppendNotice(it, track.name)) }
            .onFailure { notify(it.userMessage()) }
    }

    private fun notify(message: String) {
        _notice.trySend(message)
    }

    private fun launch(block: suspend () -> Unit) {
        viewModelScope.launch { block() }
    }
}
