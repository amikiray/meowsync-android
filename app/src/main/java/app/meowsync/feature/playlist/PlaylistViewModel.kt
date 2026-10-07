package app.meowsync.feature.playlist

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.navigation.toRoute
import app.meowsync.core.data.PlaylistCacheRepository
import app.meowsync.core.data.SettingsRepository
import app.meowsync.core.data.SyncRepository
import app.meowsync.core.download.TrackDownloadManager
import app.meowsync.core.model.Track
import app.meowsync.core.network.MeowSyncApi
import app.meowsync.core.network.MusicRepository
import app.meowsync.core.network.apiCall
import app.meowsync.core.playback.PlaybackController
import app.meowsync.core.playback.PlaybackOrder
import app.meowsync.core.playback.QueueItemSourceType
import app.meowsync.core.playback.QueueManager
import app.meowsync.core.playback.QueueSource
import app.meowsync.feature.playlist.PlaylistIdCodec.Ref
import app.meowsync.feature.playlist.PlaylistIdCodec.Scope
import app.meowsync.ui.components.ScreenState
import app.meowsync.ui.components.userMessage
import app.meowsync.ui.nav.Routes
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json

/** 详情屏渲染模型（三形态归一） */
data class PlaylistDetail(
    val routeId: String,
    val scope: Scope,
    val title: String,
    val coverImgUrl: String?,
    val subtitle: String?,
    val description: String?,
    val tracks: List<Track>,
)

/**
 * §13.4 `playlist/{id}` ViewModel——三形态数据源（§13.6）：
 * `lib_` → synced_playlist.rawJson 展开（PlaylistDoc 合并链）；`srv_` →
 * `GET /playlists/:id`；`nc_` → `playlist_detail` + `playlist_track_all`。
 */
@HiltViewModel
class PlaylistViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val api: MeowSyncApi,
    private val music: MusicRepository,
    private val playlistCache: PlaylistCacheRepository,
    private val sync: SyncRepository,
    private val downloads: TrackDownloadManager,
    private val controller: PlaybackController,
    private val queueManager: QueueManager,
    settings: SettingsRepository,
    private val json: Json,
) : ViewModel() {

    private val route = savedStateHandle.toRoute<Routes.Playlist>()
    private val ref: Ref? = PlaylistIdCodec.decode(route.id)

    private val _state = MutableStateFlow<ScreenState<PlaylistDetail>>(ScreenState.Loading)
    val state: StateFlow<ScreenState<PlaylistDetail>> = _state.asStateFlow()

    private val _notice = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val notice: SharedFlow<String> = _notice.asSharedFlow()

    /** §4.7 凭据感知（VIP 曲灰显判定） */
    val qqLoggedIn: StateFlow<Boolean> = settings.qqLoggedIn
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    /** 本地删除返回上级页（lib/srv 删除成功后消费一次） */
    private val _close = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val close: SharedFlow<Unit> = _close.asSharedFlow()

    init {
        reload()
        // /qq/status 冷启兜底刷新（§4.7——凭据态下 qq 曲视为可播）
        viewModelScope.launch {
            runCatching { apiCall(json) { api.qqStatus() } }
                .onSuccess { if (it.code == 200) settings.setQqLoggedIn(it.loggedIn) }
        }
    }

    fun reload() {
        val r = ref ?: run {
            _state.value = ScreenState.Error("歌单 id 非法", retryable = false)
            return
        }
        when (r.scope) {
            Scope.LIB -> observeLib(r)
            Scope.SRV -> loadSrv(r)
            Scope.NC -> loadNc(r)
        }
    }

    /** lib_：Room Flow 直通（同步落库即刷新）；行缺失/墓碑 → 错误态 */
    private fun observeLib(r: Ref) {
        viewModelScope.launch {
            playlistCache.observePlaylist(r.raw).collect { entity ->
                _state.value = when {
                    entity == null || entity.deleted ->
                        ScreenState.Error("歌单不存在或已删除", retryable = false)
                    else -> {
                        val doc = PlaylistDoc.parse(entity.rawJson, json)
                        if (doc == null) {
                            ScreenState.Error("歌单数据解析失败", retryable = false)
                        } else {
                            ScreenState.Ready(
                                PlaylistDetail(
                                    routeId = r.encoded,
                                    scope = r.scope,
                                    title = doc.name.ifBlank { entity.name },
                                    coverImgUrl = doc.coverImgUrl ?: entity.coverImgUrl,
                                    subtitle = "${doc.tracks.size} 首",
                                    description = doc.description,
                                    tracks = doc.tracks,
                                ),
                            )
                        }
                    }
                }
            }
        }
    }

    /** srv_：`GET /playlists/:id`（detail 响应带 tracks） */
    private fun loadSrv(r: Ref) {
        val dbId = r.raw.toLongOrNull() ?: run {
            _state.value = ScreenState.Error("歌单 id 非法", retryable = false)
            return
        }
        viewModelScope.launch {
            _state.value = ScreenState.Loading
            try {
                val resp = apiCall(json) { api.serverPlaylistDetail(dbId) }
                val p = resp.playlist
                _state.value = when {
                    resp.code != 200 ->
                        ScreenState.Error("加载失败 (${resp.code})")
                    p == null -> ScreenState.Error("歌单不存在", retryable = false)
                    else -> ScreenState.Ready(
                        PlaylistDetail(
                            routeId = r.encoded,
                            scope = r.scope,
                            title = p.name,
                            coverImgUrl = p.coverImgUrl,
                            subtitle = listOfNotNull(
                                "${(p.tracks?.size ?: p.trackCount)} 首",
                                p.creator?.nickname?.takeIf { it.isNotBlank() }?.let { "by $it" },
                                if (p.neteasePlaylistId == "local_uploads") "上传资产" else null,
                            ).joinToString(" · "),
                            description = null,
                            tracks = p.tracks ?: emptyList(),
                        ),
                    )
                }
            } catch (e: Exception) {
                _state.value = ScreenState.Error(e.userMessage())
            }
        }
    }

    /** nc_：`playlist_detail`（拿元数据+trackCount）→ `playlist_track_all`（千曲一次拉） */
    private fun loadNc(r: Ref) {
        viewModelScope.launch {
            _state.value = ScreenState.Loading
            try {
                val detail = music.playlistDetail(r.raw)
                if (detail == null) {
                    _state.value = ScreenState.Error("歌单不存在或不可见", retryable = false)
                    return@launch
                }
                val limit = (detail.trackIds?.size ?: detail.trackCount).coerceAtLeast(1)
                val tracks = music.playlistTrackAll(r.raw, limit)
                _state.value = ScreenState.Ready(
                    PlaylistDetail(
                        routeId = r.encoded,
                        scope = r.scope,
                        title = detail.name,
                        coverImgUrl = detail.coverImgUrl,
                        subtitle = listOfNotNull(
                            "${tracks.size} 首",
                            detail.creator?.nickname?.takeIf { it.isNotBlank() }?.let { "by $it" },
                            "网易云",
                        ).joinToString(" · "),
                        description = detail.description,
                        tracks = tracks,
                    ),
                )
            } catch (e: Exception) {
                _state.value = ScreenState.Error(e.userMessage())
            }
        }
    }

    // ── 播放/下载动作（§13.4 头部按钮行 + 行菜单）──

    private fun currentTracks(): List<Track> =
        (_state.value as? ScreenState.Ready)?.data?.tracks ?: emptyList()

    private fun queueSource(): QueueSource {
        val d = (_state.value as? ScreenState.Ready)?.data
        return QueueSource(
            type = QueueItemSourceType.PLAYLIST,
            id = d?.routeId,
            name = d?.title ?: "歌单",
        )
    }

    fun playAt(index: Int) = launch {
        val tracks = currentTracks()
        if (tracks.isEmpty()) return@launch
        runCatching {
            controller.playQueue(tracks, index.coerceIn(0, tracks.size - 1), queueSource())
        }.onFailure { notify(it.userMessage()) }
    }

    fun playAll() = playAt(0)

    /** 乱序播放：线性建队后切 SHUFFLED（§9.4 乱序=整列重排，当前曲锚定头位） */
    fun playShuffled() = launch {
        val tracks = currentTracks()
        if (tracks.isEmpty()) return@launch
        runCatching {
            controller.playQueue(tracks, 0, queueSource())
            queueManager.setPlaybackOrder(PlaybackOrder.SHUFFLED)
        }.onFailure { notify(it.userMessage()) }
    }

    fun addNext(track: Track) = launch {
        runCatching { queueManager.addNext(track) }
            .onSuccess { notify("已添加到下一首播放") }
            .onFailure { notify(it.userMessage()) }
    }

    fun addToQueue(track: Track) = launch {
        runCatching { queueManager.addToQueue(listOf(track)) }
            .onSuccess { notify("已加入队列") }
            .onFailure { notify(it.userMessage()) }
    }

    fun downloadTrack(track: Track) {
        downloads.enqueue(track, ref?.encoded)
        notify("已加入下载队列")
    }

    /** 「下载整单」：track 上下文体带本页路由 id（library/archives 行「已下载 x」徽标 join 键） */
    fun downloadAll() {
        val tracks = currentTracks()
        if (tracks.isEmpty()) {
            notify("没有可下载的曲目")
            return
        }
        downloads.enqueueAll(tracks, ref?.encoded)
        notify("已加入下载队列（${tracks.size} 首）")
    }

    // ── srv_/lib_ 管理动作（顶部菜单）──

    /** srv_ 服务端歌单刷新（上游重拉；local_uploads/非数字 id 服务端回 400） */
    fun refreshServer() {
        val r = ref ?: return
        if (r.scope != Scope.SRV) return
        val dbId = r.raw.toLongOrNull() ?: return
        viewModelScope.launch {
            runCatching { apiCall(json) { api.refreshPlaylist(dbId) } }
                .onSuccess { notify("已刷新"); loadSrv(r) }
                .onFailure { notify(it.userMessage()) }
        }
    }

    /** srv_ 服务端删除；lib_ 本地删除（§12.3 墓碑 + lib:index 重建由 SyncRepository 收口） */
    fun deletePlaylist() {
        val r = ref ?: return
        viewModelScope.launch {
            when (r.scope) {
                Scope.SRV -> {
                    val dbId = r.raw.toLongOrNull() ?: return@launch
                    runCatching { apiCall(json) { api.deletePlaylist(dbId) } }
                        .onSuccess { notify("已删除"); _close.tryEmit(Unit) }
                        .onFailure { notify(it.userMessage()) }
                }
                Scope.LIB -> {
                    runCatching { sync.deleteSyncedPlaylist(r.raw) }
                        .onSuccess { notify("已从曲库移除"); _close.tryEmit(Unit) }
                        .onFailure { notify(it.userMessage()) }
                }
                Scope.NC -> Unit
            }
        }
    }

    private fun notify(message: String) {
        _notice.tryEmit(message)
    }

    private fun launch(block: suspend () -> Unit) {
        viewModelScope.launch { block() }
    }
}
