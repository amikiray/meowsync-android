package io.github.aimkiray.meowsync.feature.history

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.aimkiray.meowsync.core.data.LibraryPlaylistBrief
import io.github.aimkiray.meowsync.core.data.PlaylistCacheRepository
import io.github.aimkiray.meowsync.core.data.SettingsRepository
import io.github.aimkiray.meowsync.core.data.SyncRepository
import io.github.aimkiray.meowsync.core.download.TrackDownloadManager
import io.github.aimkiray.meowsync.core.model.Track
import io.github.aimkiray.meowsync.core.playback.PlaybackController
import io.github.aimkiray.meowsync.core.playback.QueueItemSourceType
import io.github.aimkiray.meowsync.core.playback.QueueManager
import io.github.aimkiray.meowsync.core.playback.QueueSource
import io.github.aimkiray.meowsync.core.playback.QueueState
import io.github.aimkiray.meowsync.core.util.NETEASE_ID_RE
import io.github.aimkiray.meowsync.core.util.runSuspendCatching
import io.github.aimkiray.meowsync.feature.downloads.enqueueResultNotice
import io.github.aimkiray.meowsync.feature.downloads.removeDownloadsWithNotice
import io.github.aimkiray.meowsync.feature.playlist.PlaylistIdCodec
import io.github.aimkiray.meowsync.feature.playlist.playlistAppendNotice
import io.github.aimkiray.meowsync.feature.playlist.playlistCreateAndAppendNotice
import io.github.aimkiray.meowsync.ui.components.userMessage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json

/**
 * §13.4 history 屏 ViewModel：两条 `synced_kv` 整文档流
 *（`doc:meowsync-play-history` / `doc:meowsync-playlist-history`）直通渲染；
 * 行点击 = 以整条历史为队列播放（QueueSource.HISTORY）。
 */
class HistoryViewModel(
    private val playlistCache: PlaylistCacheRepository,
    private val controller: PlaybackController,
    private val queueManager: QueueManager,
    private val downloads: TrackDownloadManager,
    settings: SettingsRepository,
    private val json: Json,
    private val sync: SyncRepository,
) : ViewModel() {

    // 整文档 decode 走 Default（flowOn 上游；Room Flow 的 collect 回到订阅线程）
    val recentTracks: StateFlow<List<Track>> =
        playlistCache.observeDoc(HistoryDocCodec.DOC_PLAY_HISTORY.removePrefix("doc:"))
            .map { entity ->
                if (entity == null || entity.deleted) emptyList()
                else HistoryDocCodec.tracks(entity.valueJson, json).take(CAP)
            }
            .flowOn(Dispatchers.Default)
            .catch { emit(emptyList()) }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val recentPlaylists: StateFlow<List<HistoryDocCodec.PlaylistEntry>> =
        playlistCache.observeDoc(HistoryDocCodec.DOC_PLAYLIST_HISTORY.removePrefix("doc:"))
            .map { entity ->
                if (entity == null || entity.deleted) emptyList()
                else HistoryDocCodec.playlists(entity.valueJson, json).take(CAP)
            }
            .flowOn(Dispatchers.Default)
            .catch { emit(emptyList()) }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _notice = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val notice: SharedFlow<String> = _notice.asSharedFlow()

    /** 「最近歌单」行导航事件：元素 = PlaylistIdCodec 编码串（lib_/nc_） */
    private val _openPlaylist = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val openPlaylist: SharedFlow<String> = _openPlaylist.asSharedFlow()

    // 当前曲高亮事实源：queueState 热流直传 + isPlaying Eagerly 起收
    //（QueueViewModel 同式——屏侧 TrackRow isCurrent/isPlaying）
    val queueState: StateFlow<QueueState> = controller.queueState

    val isPlaying: StateFlow<Boolean> = queueManager.playback
        .map { it.isPlaying }
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    fun playAt(index: Int) = viewModelScope.launch { playAtAccepted(index) }

    /** @return true if the queue command was accepted. Empty/failed play does not navigate. */
    suspend fun playAtAccepted(index: Int): Boolean {
        val tracks = recentTracks.value
        if (tracks.isEmpty()) return false
        return runSuspendCatching {
            controller.playQueue(
                tracks,
                index.coerceIn(0, tracks.size - 1),
                QueueSource(QueueItemSourceType.HISTORY, null, "最近播放"),
            )
            true
        }.onFailure { _notice.tryEmit(it.userMessage()) }.getOrDefault(false)
    }

    fun addNext(track: Track) = viewModelScope.launch {
        runSuspendCatching { queueManager.addNext(track) }
            .onSuccess { _notice.tryEmit("已添加到下一首播放") }
            .onFailure { _notice.tryEmit(it.userMessage()) }
    }

    fun addToQueue(track: Track) = viewModelScope.launch {
        runSuspendCatching { queueManager.addToQueue(listOf(track)) }
            .onSuccess { _notice.tryEmit("已加入队列") }
            .onFailure { _notice.tryEmit(it.userMessage()) }
    }

    fun downloadTrack(track: Track) = viewModelScope.launch {
        // F2：判定+写入由引擎同一事务回传——幽灵 COMPLETED 行（行在件亡）
        // 在此走重排队自愈，不再被入队前的状态快照早退挡住
        _notice.tryEmit(enqueueResultNotice(downloads.enqueue(track, null)))
    }

    // ── 行 ⋮「删除已下载」（download-refresh §5.4）──

    /** 行 ⋮ 双闸查表：`trackId → DownloadState?`（downloads Room 流驱动） */
    val downloadStates = downloads.downloads
        .map { rows -> rows.associate { it.trackId to it.state } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())

    /** 单曲删下载（sheet「删除已下载」确认后落点；无行 = 空操作不报 notice） */
    fun deleteTrackDownload(track: Track) = viewModelScope.launch {
        downloads.removeDownloadsWithNotice(listOf(track.id)) { _notice.tryEmit(it) }
    }

    // ── 「添加到歌单」（候选规格 B §E 一致性扩展：行 ⋮ picker + SyncRepository 写口）──

    /** picker 候选数据源（synced_playlist 存活集按 lib:index 序——上游已滤 index-only/single_song_） */
    val addablePlaylists: StateFlow<List<LibraryPlaylistBrief>> =
        playlistCache.addablePlaylists
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** 「添加到歌单」写口（picker 行选落点；写路径与文案口径与 Player/Queue/Search VM 同——`playlistAppendNotice`） */
    fun addToPlaylist(track: Track, playlistId: String) = viewModelScope.launch {
        runSuspendCatching { sync.appendTrackToPlaylist(playlistId, track) }
            .onSuccess { _notice.tryEmit(playlistAppendNotice(it, track.name)) }
            .onFailure { _notice.tryEmit(it.userMessage()) }
    }

    fun createPlaylistAndAdd(name: String, track: Track) = viewModelScope.launch {
        runSuspendCatching { sync.createLocalPlaylistAndAppend(name, track) }
            .onSuccess { _notice.tryEmit(playlistCreateAndAppendNotice(it)) }
            .onFailure { _notice.tryEmit(it.userMessage()) }
    }

    /**
     * 「最近歌单」行点击——按 id 形态选路由（历史条目记的是 Web 侧原始
     * playlist id，不是编码路由 id，一律 encodeLib 会把未入库数字单/
     * `saved_queue_*` 导航到死路）：
     * - 已带 `lib_`/`srv_`/`nc_` 前缀（本端若写历史）→ 原样透传；
     * - `synced_playlist` 有存活行（local_pl_*、saved_queue_*、在库数字单）→ `lib_`；
     * - 数字 id 未入库 → `nc_` 远端详情；
     * - 其余形态（single_song_、local_uploads、未知）→ 提示不导航。
     */
    fun openPlaylistEntry(id: String) = viewModelScope.launch {
        val encoded = resolvePlaylistRoute(id)
        if (encoded != null) _openPlaylist.tryEmit(encoded)
        else _notice.tryEmit("这条歌单记录暂不支持打开")
    }

    /** 历史歌单 id → 路由 id 编码串；不可导航形态 → null */
    internal suspend fun resolvePlaylistRoute(id: String): String? {
        PlaylistIdCodec.decode(id)?.let { return it.encoded }
        val row = playlistCache.observePlaylist(id).first()
        if (row != null && !row.deleted) return PlaylistIdCodec.encodeLib(id)
        return if (NETEASE_ID_RE.matches(id)) PlaylistIdCodec.encodeNc(id) else null
    }

    private companion object { const val CAP = 20 }
}
