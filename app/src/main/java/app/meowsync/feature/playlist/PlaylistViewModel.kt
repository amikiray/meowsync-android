package app.meowsync.feature.playlist

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.navigation.toRoute
import app.meowsync.core.data.PlaylistCacheRepository
import app.meowsync.core.data.SettingsRepository
import app.meowsync.core.data.SyncRepository
import app.meowsync.core.data.SyncedPlaylistEntity
import app.meowsync.core.download.TrackDownloadManager
import app.meowsync.core.model.NeteasePlaylistDetail
import app.meowsync.core.model.Track
import app.meowsync.core.model.TrackAllResponse
import app.meowsync.core.network.ApiException
import app.meowsync.core.network.MeowSyncApi
import app.meowsync.core.network.MusicRepository
import app.meowsync.core.network.apiCall
import app.meowsync.core.playback.PlaybackController
import app.meowsync.core.playback.PlaybackOrder
import app.meowsync.core.playback.QueueItemSourceType
import app.meowsync.core.playback.QueueManager
import app.meowsync.core.playback.QueueSource
import app.meowsync.core.util.NETEASE_ID_RE
import app.meowsync.di.ApplicationScope
import app.meowsync.feature.playlist.PlaylistIdCodec.Ref
import app.meowsync.feature.playlist.PlaylistIdCodec.Scope
import app.meowsync.ui.components.AppNotices
import app.meowsync.ui.components.ScreenState
import app.meowsync.ui.components.ServerPlaylistEvents
import app.meowsync.ui.components.userMessage
import app.meowsync.ui.nav.Routes
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement

/** 详情屏渲染模型（三形态归一） */
data class PlaylistDetail(
    val routeId: String,
    val scope: Scope,
    val title: String,
    val coverImgUrl: String?,
    val subtitle: String?,
    val description: String?,
    val tracks: List<Track>,
    /** `local_uploads` 伪单：服务端硬拒刷新/删除——屏侧据此藏菜单项 */
    val isUploadsPlaylist: Boolean = false,
)

/**
 * §13.4 `playlist/{id}` ViewModel——三形态数据源（§13.6）：
 * `lib_` → synced_playlist.rawJson 展开（远端单文档无 tracks：先
 * `playlist_detail`+`song_detail` 分片拉成员，再套 PlaylistDoc 合并链）；
 * `srv_` → `GET /playlists/:id`；`nc_` → `playlist_detail` + 分片成员拉取。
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
    @param:ApplicationScope private val appScope: CoroutineScope,
) : ViewModel() {

    private val route = savedStateHandle.toRoute<Routes.Playlist>()
    private val ref: Ref? = PlaylistIdCodec.decode(route.id)

    private val _state = MutableStateFlow<ScreenState<PlaylistDetail>>(ScreenState.Loading)
    val state: StateFlow<ScreenState<PlaylistDetail>> = _state.asStateFlow()

    private val _notice = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val notice: SharedFlow<String> = _notice.asSharedFlow()

    /** §4.7 凭据态缓存（供 isUnplayable 谓词/播放链判定，UI 不再降灰） */
    val qqLoggedIn: StateFlow<Boolean> = settings.qqLoggedIn
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    /** 本地删除返回上级页（lib/srv 删除成功后消费一次） */
    private val _close = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val close: SharedFlow<Unit> = _close.asSharedFlow()

    /** 当前播放指示接线：PlaylistScreen 行级 isCurrent = track.id == queue.current?.track?.id */
    val queue = controller.queueState

    /** 波形闪烁门控源：事件驱动 isPlaying（QueueViewModel 同范式）；Boolean 流自带
        conflation——翻转才发射，避免 500ms 轮询流令可见行 ~2Hz 重组 */
    val isPlaying: StateFlow<Boolean> = queueManager.playback
        .map { it.isPlaying }
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    init {
        reload()
        // /qq/status 冷启兜底刷新（§4.7——凭据态下 qq 曲视为可播）
        viewModelScope.launch {
            runCatching { apiCall(json) { api.qqStatus() } }
                .onSuccess { if (it.code == 200) settings.setQqLoggedIn(it.loggedIn) }
        }
    }

    /** 详情数据流 job（lib collect / srv / nc 共用）——reload 先作废在途者，防叠加 collect */
    private var loadJob: Job? = null

    fun reload() {
        val r = ref ?: run {
            _state.value = ScreenState.Error("歌单 id 非法", retryable = false)
            return
        }
        loadJob?.cancel()
        loadJob = when (r.scope) {
            Scope.LIB -> observeLib(r)
            Scope.SRV -> loadSrv(r)
            Scope.NC -> loadNc(r)
        }
    }

    /**
     * lib_：Room Flow 直通（同步落库即刷新）；行缺失/墓碑 → 错误态。
     * rawJson 整文档 decode 在 Default 上（flowOn 上游，collect 仍回本线程）；
     * rawJson/deleted 未变不重演（远端单重演会重打 detail+分片拉取）。
     */
    private fun observeLib(r: Ref): Job = viewModelScope.launch {
        playlistCache.observePlaylist(r.raw)
            .distinctUntilChangedBy { it?.let { e -> e.rawJson to e.deleted } }
            .map { entity -> entity to PlaylistDoc.rawObject(entity?.rawJson, json) }
            .flowOn(Dispatchers.Default)
            // collectLatest：新文档发射作废在途远端拉取（同步连写时只渲染最新态）
            .collectLatest { (entity, doc) -> _state.value = renderLib(r, entity, doc) }
    }

    /** lib_ 渲染：本地单纯文档展开；远端单（文档无 tracks + 数字 id）补拉成员后同链合并 */
    private suspend fun renderLib(
        r: Ref,
        entity: SyncedPlaylistEntity?,
        doc: JsonObject?,
    ): ScreenState<PlaylistDetail> {
        if (entity == null || entity.deleted) {
            return ScreenState.Error("歌单不存在或已删除", retryable = false)
        }
        if (doc == null) return ScreenState.Error("歌单数据解析失败", retryable = false)
        // Web `savePlaylistsToStorage` 对非 local_pl_ 单持久化剥离 tracks →
        // 无内嵌成员且有数字型远端 id（文档 neteasePlaylistId 字段优先，
        // playlistId 本身即网易 id 兜底）时按 selectPlaylist 口径拉远端成员
        val remoteId = if (PlaylistDoc.hasEmbeddedTracks(doc)) {
            null
        } else {
            PlaylistDoc.neteasePlaylistId(doc)?.takeIf { NETEASE_ID_RE.matches(it) }
                ?: r.raw.takeIf { NETEASE_ID_RE.matches(it) }
        }
        if (remoteId == null) {
            val parsed = withContext(Dispatchers.Default) { PlaylistDoc.parse(doc, json) }
            return ScreenState.Ready(libDetail(r, entity, parsed))
        }
        return try {
            val detail = music.playlistDetail(remoteId)
                ?: return ScreenState.Error("远端歌单不存在或不可见", retryable = false)
            val tracks = fetchNeteaseTracks(remoteId, detail)
            // 空拉取防御（Web selectPlaylist 同款）：歌单声称有曲却拉到空
            // = 上游瞬时故障，按失败处理而非渲染空歌单
            if (tracks.isEmpty() &&
                (detail.trackCount > 0 || !detail.trackIds.isNullOrEmpty())
            ) {
                return ScreenState.Error("歌单曲目加载失败")
            }
            val parsed = withContext(Dispatchers.Default) {
                PlaylistDoc.parse(doc, json, fetchedTracks = tracks)
            }
            ScreenState.Ready(libDetail(r, entity, parsed, remote = detail))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ScreenState.Error(e.userMessage())
        }
    }

    private fun libDetail(
        r: Ref,
        entity: SyncedPlaylistEntity,
        doc: PlaylistDoc.Parsed,
        remote: NeteasePlaylistDetail? = null,
    ) = PlaylistDetail(
        routeId = r.encoded,
        scope = r.scope,
        title = doc.name.ifBlank { remote?.name ?: entity.name },
        coverImgUrl = doc.coverImgUrl ?: remote?.coverImgUrl ?: entity.coverImgUrl,
        // 头部计数兜底 entity.trackCount（空合并结果 ≠ 真空——远端未拉到时段落仍显示计数）
        subtitle = "${if (doc.tracks.isEmpty()) entity.trackCount else doc.tracks.size} 首",
        description = doc.description ?: remote?.description,
        tracks = doc.tracks,
    )

    /** srv_：`GET /playlists/:id`（detail 响应带 tracks） */
    private fun loadSrv(r: Ref): Job? {
        val dbId = r.raw.toLongOrNull() ?: run {
            _state.value = ScreenState.Error("歌单 id 非法", retryable = false)
            return null
        }
        return viewModelScope.launch {
            _state.value = ScreenState.Loading
            try {
                val resp = apiCall(json) { api.serverPlaylistDetail(dbId) }
                val p = resp.playlist
                val isUploads = p?.neteasePlaylistId == "local_uploads"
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
                                if (isUploads) "上传资产" else null,
                            ).joinToString(" · "),
                            description = null,
                            tracks = p.tracks ?: emptyList(),
                            isUploadsPlaylist = isUploads,
                        ),
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.value = ScreenState.Error(e.userMessage())
            }
        }
    }

    /** nc_：`playlist_detail`（拿元数据+trackIds）→ 成员分片拉取（见 fetchNeteaseTracks） */
    private fun loadNc(r: Ref): Job = viewModelScope.launch {
        _state.value = ScreenState.Loading
        try {
            val detail = music.playlistDetail(r.raw)
            if (detail == null) {
                _state.value = ScreenState.Error("歌单不存在或不可见", retryable = false)
                return@launch
            }
            val tracks = fetchNeteaseTracks(r.raw, detail)
            if (tracks.isEmpty() &&
                (detail.trackCount > 0 || !detail.trackIds.isNullOrEmpty())
            ) {
                _state.value = ScreenState.Error("歌单曲目加载失败")
                return@launch
            }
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
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _state.value = ScreenState.Error(e.userMessage())
        }
    }

    /**
     * 远端歌单成员拉取（服务端 `playlist-sync.js` 同口径）：
     * `trackIds`（detail 自带权威成员表）按 ≤500/批走 `song_detail`——
     * `playlist_track_all` 的 limit 大值会把全部 id 塞进单个上游请求被 400；
     * trackIds 缺席时退 `playlist_track_all` 分页（500/页，短页止）。
     * 按 trackIds 顺序重建（song_detail 回包序不保证 + 版权缺曲保持缺席）。
     */
    private suspend fun fetchNeteaseTracks(
        neteaseId: String,
        detail: NeteasePlaylistDetail,
    ): List<Track> {
        val rawTrackIds = detail.trackIds
        val trackIds = rawTrackIds?.mapNotNull { it.id?.toString() }
        return when {
            rawTrackIds != null && rawTrackIds.isEmpty() -> emptyList()
            trackIds == null -> fetchTrackAllPaged(neteaseId)
            // 原始 trackIds 非空但元素全畸形——按上游故障处理（服务端同口径护栏）
            trackIds.isEmpty() -> throw IllegalStateException("歌单曲目接口返回异常")
            else -> {
                val byId = HashMap<String, Track>(trackIds.size)
                for (chunk in trackIds.chunked(SONG_DETAIL_BATCH)) {
                    for (song in music.songDetail(chunk)) {
                        if (song.id.isNotBlank()) byId.putIfAbsent(song.id, song)
                    }
                }
                trackIds.mapNotNull { byId[it] }
            }
        }
    }

    /** `trackIds` 缺席兜底：`playlist_track_all` offset 分页（短页/总量上限收口） */
    private suspend fun fetchTrackAllPaged(neteaseId: String): List<Track> {
        val out = ArrayList<Track>()
        var offset = 0
        while (true) {
            val page = music.call(
                "playlist_track_all",
                mapOf(
                    "id" to neteaseId,
                    "limit" to TRACK_ALL_PAGE.toString(),
                    "offset" to offset.toString(),
                ),
            ).let { json.decodeFromJsonElement<TrackAllResponse>(it).songs }
            out += page
            offset += TRACK_ALL_PAGE
            if (page.size < TRACK_ALL_PAGE || out.size >= TRACK_ALL_CAP) break
        }
        return out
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

    /** 乱序播放：建队即 SHUFFLED（§9.4 乱序=整列重排，首曲锚定头位，order 参数原子落） */
    fun playShuffled() = launch {
        val tracks = currentTracks()
        if (tracks.isEmpty()) return@launch
        runCatching {
            controller.playQueue(tracks, 0, queueSource(), PlaybackOrder.SHUFFLED)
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
        if (currentIsUploads()) return
        val dbId = r.raw.toLongOrNull() ?: return
        viewModelScope.launch {
            runCatching { apiCall(json) { api.refreshPlaylist(dbId) } }
                .onSuccess {
                    if (it.code == 200) {
                        notify("已刷新")
                        loadJob?.cancel()
                        loadJob = loadSrv(r)
                    } else {
                        notify("刷新失败 (${it.code})")
                    }
                }
                .onFailure { notify(it.userMessage()) }
        }
    }

    /**
     * srv_ 服务端删除；lib_ 本地删除（§12.3 墓碑 + lib:index 重建由 SyncRepository 收口）。
     *
     * srv_ 乐观删：点按即 `_close` pop 回列表，删除请求挂应用级 scope 后台
     * 跑——VM 随 pop 销毁时在途请求不丢；成功经 [ServerPlaylistEvents] 回播
     * dbId 让 HomeViewModel 摘行（archives 仅 init/刷新时拉取，不回播则残留
     * 幽灵行）。成败提示都走 [AppNotices]（屏级 snackbar 已随屏销毁）。
     * 404 按成功计（幂等删——目标终态已成立）。
     * lib_ 本地删除本身足够快，维持 viewModelScope await 原路。
     */
    fun deletePlaylist() {
        val r = ref ?: return
        if (currentIsUploads()) return
        when (r.scope) {
            Scope.SRV -> {
                val dbId = r.raw.toLongOrNull() ?: return
                _close.tryEmit(Unit)
                appScope.launch {
                    runCatching { apiCall(json) { api.deletePlaylist(dbId) } }
                        .onSuccess { resp ->
                            if (resp.code == 200 || resp.code == 404) {
                                ServerPlaylistEvents.postDeleted(dbId)
                                AppNotices.post("已删除")
                            } else {
                                AppNotices.post("删除失败 (${resp.code})")
                            }
                        }
                        .onFailure { e ->
                            if (e is CancellationException) throw e    // 协程取消不可吞
                            if (e is ApiException && (e.code == 404 || e.httpStatus == 404)) {
                                ServerPlaylistEvents.postDeleted(dbId)
                                AppNotices.post("已删除")
                            } else {
                                AppNotices.post(e.userMessage())
                            }
                        }
                }
            }
            Scope.LIB -> viewModelScope.launch {
                runCatching { sync.deleteSyncedPlaylist(r.raw) }
                    .onSuccess { AppNotices.post("已从曲库移除"); _close.tryEmit(Unit) }
                    .onFailure { notify(it.userMessage()) }
            }
            Scope.NC -> Unit
        }
    }

    private fun currentIsUploads(): Boolean =
        (_state.value as? ScreenState.Ready)?.data?.isUploadsPlaylist == true

    private fun notify(message: String) {
        _notice.tryEmit(message)
    }

    private fun launch(block: suspend () -> Unit) {
        viewModelScope.launch { block() }
    }

    private companion object {
        /** `song_detail` 单批上限（服务端 playlist-sync 同款——超 500 撞上游 400） */
        const val SONG_DETAIL_BATCH = 500
        /** `playlist_track_all` 分页页大小（同上，limit 大值被上游拒） */
        const val TRACK_ALL_PAGE = 500
        /** 兜底分页总量保险（防 trackCount 滞后导致的无限翻页） */
        const val TRACK_ALL_CAP = 20_000
    }
}
