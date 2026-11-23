package io.github.aimkiray.meowsync.feature.playlist

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.aimkiray.meowsync.core.data.DownloadEntity
import io.github.aimkiray.meowsync.core.data.DownloadState
import io.github.aimkiray.meowsync.core.data.LibraryPlaylistBrief
import io.github.aimkiray.meowsync.core.data.PlaylistAppendOutcome
import io.github.aimkiray.meowsync.core.data.PlaylistCacheRepository
import io.github.aimkiray.meowsync.core.data.SettingsRepository
import io.github.aimkiray.meowsync.core.data.SyncRepository
import io.github.aimkiray.meowsync.core.data.SyncedPlaylistEntity
import io.github.aimkiray.meowsync.core.download.DownloadRefreshScanner
import io.github.aimkiray.meowsync.core.download.TrackDownloadManager
import io.github.aimkiray.meowsync.core.model.ImportPlaylistBody
import io.github.aimkiray.meowsync.core.model.NeteasePlaylistDetail
import io.github.aimkiray.meowsync.core.model.Track
import io.github.aimkiray.meowsync.core.model.TrackAllResponse
import io.github.aimkiray.meowsync.core.network.ApiException
import io.github.aimkiray.meowsync.core.network.MeowSyncApi
import io.github.aimkiray.meowsync.core.network.MusicRepository
import io.github.aimkiray.meowsync.core.network.apiCall
import io.github.aimkiray.meowsync.core.playback.PlaybackController
import io.github.aimkiray.meowsync.core.playback.PlaybackOrder
import io.github.aimkiray.meowsync.core.playback.QueueItemSourceType
import io.github.aimkiray.meowsync.core.playback.QueueManager
import io.github.aimkiray.meowsync.core.playback.QueueSource
import io.github.aimkiray.meowsync.core.util.NETEASE_ID_RE
import io.github.aimkiray.meowsync.core.util.ServerProvenance
import io.github.aimkiray.meowsync.core.util.isUnlockManualTrackId
import io.github.aimkiray.meowsync.core.util.provenance
import io.github.aimkiray.meowsync.core.util.refreshableByUpstream
import io.github.aimkiray.meowsync.feature.downloads.downloadStateNotice
import io.github.aimkiray.meowsync.feature.downloads.enqueueResultNotice
import io.github.aimkiray.meowsync.feature.downloads.removeDownloadsWithNotice
import io.github.aimkiray.meowsync.feature.playlist.PlaylistIdCodec.Ref
import io.github.aimkiray.meowsync.feature.playlist.PlaylistIdCodec.Scope
import io.github.aimkiray.meowsync.ui.components.AppNotices
import io.github.aimkiray.meowsync.ui.components.ScreenState
import io.github.aimkiray.meowsync.ui.components.ServerPlaylistEvents
import io.github.aimkiray.meowsync.ui.components.userMessage
import io.github.aimkiray.meowsync.ui.nav.Routes
import io.github.aimkiray.meowsync.ui.nav.toPlaylistRoute
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.ExperimentalAtomicApi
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
import kotlinx.coroutines.flow.combine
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
    /** srv_ 行出处（仅 srv_ 有值）：镜像/网易云导入/上传资产/默认——删除确认文案分支用 */
    val provenance: ServerProvenance? = null,
    /** srv_ 上游可重拉（`refreshableByUpstream`：neteasePlaylistId 全数字）；镜像/uploads → false */
    val refreshable: Boolean = false,
)

/**
 * §13.4 `playlist/{id}` ViewModel——三形态数据源（§13.6）：
 * `lib_` → synced_playlist.rawJson 展开（远端单文档无 tracks：先
 * `playlist_detail`+`song_detail` 分片拉成员，再套 PlaylistDoc 合并链）；
 * `srv_` → `GET /playlists/:id`；`nc_` → `playlist_detail` + 分片成员拉取。
 */
// `java.util.concurrent.atomic.AtomicBoolean` → kotlin.concurrent.atomics（K/N 无 j.u.c，同 PendingNavigation/LyricsRepository 先例）
@OptIn(ExperimentalAtomicApi::class)
class PlaylistViewModel(
    savedStateHandle: SavedStateHandle,
    private val api: MeowSyncApi,
    private val music: MusicRepository,
    private val playlistCache: PlaylistCacheRepository,
    private val sync: SyncRepository,
    private val downloads: TrackDownloadManager,
    private val refresher: DownloadRefreshScanner,
    private val controller: PlaybackController,
    private val queueManager: QueueManager,
    settings: SettingsRepository,
    private val json: Json,
    private val appScope: CoroutineScope,
) : ViewModel() {

    // android actual 委托 `toRoute<Routes.Playlist>()`（URL 解码语义逐字不变）
    private val route = savedStateHandle.toPlaylistRoute()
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

    /**
     * 保内容刷新（Ready 态 reload /「从网易云重新拉取」）在途指示——
     * srv_/nc_ 不翻整屏 Loading，屏侧下拉指示器改挂此流；lib_ Room 重演
     * 近即时收口不置位。
     */
    private val _pullRefreshing = MutableStateFlow(false)
    val pullRefreshing: StateFlow<Boolean> = _pullRefreshing.asStateFlow()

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
        // 「检查音源更新」终态 → 屏级 snackbar：ownerKey 过滤只报本屏发起轮
        // （扫描器 appScope 单飞，Done 驻留——他屏/他单终态不吃）
        viewModelScope.launch {
            refresher.state.collect { s ->
                if (s is DownloadRefreshScanner.ScanState.Done &&
                    s.ownerKey == ref?.encoded
                ) {
                    notify(scanSummaryText(s))
                }
            }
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

    /**
     * srv_：`GET /playlists/:id`（detail 响应带 tracks）。
     * 保内容刷新：已在 Ready 态的再载入不翻整屏 Loading（滚动位置/内容保到
     * 回包），在途置位 [pullRefreshing] 供下拉指示器；失败仅发「刷新失败：原因」
     * notice 保留旧数据；非 Ready 态维持原 Loading → Error 全屏路径。
     */
    private fun loadSrv(r: Ref): Job? {
        val dbId = r.raw.toLongOrNull() ?: run {
            _state.value = ScreenState.Error("歌单 id 非法", retryable = false)
            return null
        }
        return viewModelScope.launch {
            val keepContent = _state.value is ScreenState.Ready
            if (keepContent) {
                _pullRefreshing.value = true
            } else {
                _state.value = ScreenState.Loading
            }
            try {
                val resp = apiCall(json) { api.serverPlaylistDetail(dbId) }
                val p = resp.playlist
                when {
                    resp.code != 200 -> failLoad(keepContent, "加载失败 (${resp.code})")
                    p == null -> failLoad(keepContent, "歌单不存在", retryable = false)
                    else -> {
                        val isUploads = p.neteasePlaylistId == "local_uploads"
                        val provenance = p.provenance()
                        _state.value = ScreenState.Ready(
                            PlaylistDetail(
                                routeId = r.encoded,
                                scope = r.scope,
                                title = p.name,
                                coverImgUrl = p.coverImgUrl,
                                // 出处 token 走 provenance.shortTag 且置于首位：单行副标题放不下
                                // 长名（真机「· 网…」截断），leading 时截断吃掉的是尾部
                                // creator 而非出处；行内徽标仍用全名 tag
                                subtitle = listOfNotNull(
                                    provenance.shortTag,
                                    "${(p.tracks?.size ?: p.trackCount)} 首",
                                    p.creator?.nickname?.takeIf { it.isNotBlank() }?.let { "by $it" },
                                ).joinToString(" · "),
                                description = if (isUploads) {
                                    "Web 端上传的音频资产；播放与下载均回源服务器"
                                } else {
                                    null
                                },
                                tracks = p.tracks ?: emptyList(),
                                isUploadsPlaylist = isUploads,
                                provenance = provenance,
                                refreshable = p.refreshableByUpstream(),
                            ),
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failLoad(keepContent, e.userMessage())
            } finally {
                _pullRefreshing.value = false
            }
        }
    }

    /** 载入失败收口：Ready 态保内容刷新发 notice 留旧数据（带真实原因，对齐 Error 态 userMessage 暴露面）；其余走全屏错误态 */
    private fun failLoad(keepContent: Boolean, message: String, retryable: Boolean = true) {
        if (keepContent) {
            notify(if (message.isNotBlank()) "刷新失败：$message" else "刷新失败")
        } else {
            _state.value = ScreenState.Error(message, retryable = retryable)
        }
    }

    /** nc_：`playlist_detail`（拿元数据+trackIds）→ 成员分片拉取（见 fetchNeteaseTracks）；Ready 态再载入同保内容刷新（置位 [pullRefreshing]） */
    private fun loadNc(r: Ref): Job = viewModelScope.launch {
        val keepContent = _state.value is ScreenState.Ready
        if (keepContent) {
            _pullRefreshing.value = true
        } else {
            _state.value = ScreenState.Loading
        }
        try {
            val detail = music.playlistDetail(r.raw)
            if (detail == null) {
                failLoad(keepContent, "歌单不存在或不可见", retryable = false)
                return@launch
            }
            val tracks = fetchNeteaseTracks(r.raw, detail)
            if (tracks.isEmpty() &&
                (detail.trackCount > 0 || !detail.trackIds.isNullOrEmpty())
            ) {
                failLoad(keepContent, "歌单曲目加载失败")
                return@launch
            }
            _state.value = ScreenState.Ready(
                PlaylistDetail(
                    routeId = r.encoded,
                    scope = r.scope,
                    title = detail.name,
                    coverImgUrl = detail.coverImgUrl,
                    // 出处「网易云」置首位（srv_ 同口径）：单行截断吃掉尾部 creator 而非出处
                    subtitle = listOfNotNull(
                        "网易云",
                        "${tracks.size} 首",
                        detail.creator?.nickname?.takeIf { it.isNotBlank() }?.let { "by $it" },
                    ).joinToString(" · "),
                    description = detail.description,
                    tracks = tracks,
                ),
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failLoad(keepContent, e.userMessage())
        } finally {
            _pullRefreshing.value = false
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
                        if (song.id.isNotBlank() && song.id !in byId) byId[song.id] = song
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

    /**
     * trackId → 下载态（批量下载反馈状态感知 + TrackMenuSheet「删除已下载」
     * 行 gating 数据源；Eagerly 保活供点击时同步读值——对齐 PlayerViewModel）
     */
    val downloadStates: StateFlow<Map<String, DownloadState>> = downloads.downloads
        .map { rows -> rows.associate { it.trackId to it.state } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())

    fun downloadTrack(track: Track) = launch {
        // F2：单曲入口与 Queue/History/Search/Player 同口径——判定与写入在
        // enqueue 同一 per-id 事务内完成、按引擎回传分级报文案；行在件亡的
        // 幽灵 COMPLETED 不再被入队前状态快照的「已下载」早退挡住自愈
        notify(enqueueResultNotice(downloads.enqueue(track, ref?.encoded)))
    }

    /**
     * 「下载到本机」：track 上下文体带本页路由 id（library/archives 行「已下载 x」
     * 徽标 join 键）。全已下载/全在队时不再入队，报对应态文案（混合态仍入队）。
     */
    fun downloadAll() {
        val tracks = currentTracks()
        if (tracks.isEmpty()) {
            notify("没有可下载的曲目")
            return
        }
        when (val notice = downloadStateNotice(downloadStates.value, tracks.map { it.id })) {
            null -> {
                downloads.enqueueAll(tracks, ref?.encoded)
                notify("已加入下载队列")
            }
            else -> notify(notice)
        }
    }

    // ── 下载域（音源更新检查 + 删除已下载；download-refresh §5.1）──

    /** 歌单成员的下载行视图（⋮ 菜单 gating + 删除域的单一事实源） */
    private val memberRows: StateFlow<Map<String, DownloadEntity>> = combine(
        state, downloads.downloads,
    ) { st, rows ->
        val ids = ((st as? ScreenState.Ready)?.data?.tracks
            ?: return@combine emptyMap())
            .mapTo(HashSet()) { it.id }
        rows.asSequence().filter { it.trackId in ids }.associateBy { it.trackId }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())

    /** ⋮ 菜单下载域 gating（屏侧两个 item 各取一值；internal——DownloadMenuFacts 纯函数口径不跨模块） */
    internal val downloadMenu: StateFlow<DownloadMenuFacts> = memberRows
        .map { downloadMenuFacts(it) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, DownloadMenuFacts(0, 0))

    /** 音源更新扫描进度（appScope 单例透传——离页续跑，回屏经 ownerKey 续显） */
    val scanState: StateFlow<DownloadRefreshScanner.ScanState?> = refresher.state

    /**
     * 「检查音源更新」点击：双闸防重——Running 快查先给文案，`start` 返
     * false（并发竞到单飞位）报同文案；可检集空（无 COMPLETED+换源收单集
     * id 成员行）直接报空；起跑成功不报（进度横幅自显，终态经 init collector）。
     */
    fun checkDownloadUpdates() {
        if (refresher.state.value is DownloadRefreshScanner.ScanState.Running) {
            notify("已有检查任务进行中")
            return
        }
        if (downloadMenu.value.updatable == 0) {
            notify("没有可检查的已下载曲目")
            return
        }
        val started = refresher.start(
            ownerKey = ref?.encoded,
            tracks = currentTracks(),
            playlistId = ref?.encoded,
        )
        if (!started) notify("已有检查任务进行中")
    }

    /** 横幅「取消」：只断探测循环——已重排入队的下载不回滚（意图已发生） */
    fun cancelScan() = refresher.cancel()

    /**
     * ⋮ 菜单「删除已下载」确认落点：本歌单成员曲**任意状态** downloads 行
     * 全清（removeDownloads 挂起回数实报；进行中任务同口径取消）。
     */
    fun deleteDownloaded() {
        val ids = memberRows.value.keys
        if (ids.isEmpty()) {
            notify("没有已下载的曲目")
            return
        }
        launch {
            val n = downloads.removeDownloadsWithNotice(ids, ::notify) ?: return@launch
            notify("已删除 $n 首本地下载")
        }
    }

    /**
     * TrackMenuSheet 行级「删除已下载」（PixelDialog 确认后落点）：
     * 与批量删同原语——任意状态行可删，进行中任务一并取消。
     * 全静默口径（其余四宿主同款，对齐 DownloadsScreen 行删先例——
     * Room 流驱动行消失即反馈；确认框二击双发不再产矛盾 notice）。
     */
    fun deleteTrackDownload(track: Track) = launch {
        downloads.removeDownloadsWithNotice(listOf(track.id), ::notify)
    }

    // ── 「添加到歌单」（候选规格 B §D/§E：行 ⋮ picker + SyncRepository 写口）──

    /** picker 候选数据源（synced_playlist 存活集按 lib:index 序——上游已滤 index-only/single_song_） */
    val addablePlaylists: StateFlow<List<LibraryPlaylistBrief>> =
        playlistCache.addablePlaylists
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /**
     * 「添加到歌单」写口（picker 行选落点）：`appendTrackToPlaylist` 锁内
     * 读改写 + `localDirty` 标脏 + lib:index 重建 + 防抖回推由 SyncRepository
     * 收口；成败 notice 按 [playlistAppendNotice] 文案口径（异常路径
     * `userMessage` 兜底——web useAddToPlaylist 同款）。
     */
    fun addToPlaylist(track: Track, playlistId: String) = launch {
        runCatching { sync.appendTrackToPlaylist(playlistId, track) }
            .onSuccess { notify(playlistAppendNotice(it, track.name)) }
            .onFailure { notify(it.userMessage()) }
    }

    // ── srv_/lib_ 管理动作（顶部菜单）──

    /**
     * srv_ 服务端歌单刷新（上游重拉）。守卫收紧为 [PlaylistDetail.refreshable]
     * ——镜像/uploads（非数字 neteasePlaylistId）触发即必败 400，菜单侧同条件藏项。
     */
    fun refreshServer() {
        val r = ref ?: return
        if (r.scope != Scope.SRV) return
        if ((_state.value as? ScreenState.Ready)?.data?.refreshable != true) return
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
                    .onSuccess {
                        // 对齐 web usePlaylistLibrary：删我的歌单顺带清服务端镜像+文件。
                        // fire-and-forget 挂 appScope——_close 后屏 pop/VM 销毁，在途调用不丢
                        appScope.launch { runCatching { api.removeLocalMirror(r.raw) } }
                        AppNotices.post("已从曲库移除")
                        _close.tryEmit(Unit)
                    }
                    .onFailure { e ->
                        if (e is CancellationException) throw e    // 协程取消不可吞
                        notify(e.userMessage())
                    }
            }
            Scope.NC -> Unit
        }
    }

    /** 「导入到我的歌单」在途防重——连点菜单项不重复 POST */
    private val importInFlight = AtomicBoolean(false)

    /**
     * nc_ 未导入网易云歌单 → `POST /playlists/import` 一键入云端。
     * raw 非数字 id 早退（菜单侧同条件仅数字 nid 挂载，这里再守一层）；
     * 在途重入直接丢弃（[importInFlight]）。
     */
    fun importToServer() {
        val r = ref ?: return
        if (r.scope != Scope.NC) return
        val nid = r.raw.takeIf { NETEASE_ID_RE.matches(it) } ?: return
        if (!importInFlight.compareAndSet(false, true)) return
        viewModelScope.launch {
            try {
                runCatching { apiCall(json) { api.importPlaylist(ImportPlaylistBody(nid)) } }
                    .onSuccess { resp ->
                        if (resp.code == 200) {
                            notify("已导入到我的歌单")
                            // 回播列表变化——HomeViewModel 收集 refreshArchives 带出新增行
                            ServerPlaylistEvents.postChanged()
                        } else {
                            notify("导入失败 (${resp.code})")
                        }
                    }
                    .onFailure { e ->
                        if (e is CancellationException) throw e
                        notify(e.userMessage())
                    }
            } finally {
                importInFlight.store(false)
            }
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

// ── 纯逻辑 helpers（JVM 可测）──
// `downloadStateNotice` 已迁至 feature/downloads/DownloadNotices.kt
// （S5：Search/History/Queue/Player 共享同口径——避免跨屏判定漂移）

/**
 * ⋮ 菜单下载域 gating 事实（download-refresh §5.1）：
 * - `updatable` = COMPLETED 且 id 在服务端换源收单集的成员行数（「检查
 *   音源更新」挂载闸走 [isUnlockManualTrackId]——数值 + qq_/bv_/yt_ 可
 *   手动绑定、陈旧工件同该重下；file_/mix_/ext_ 服务端同拒天然滤除）；
 * - `downloaded` = 任意状态成员行数（「删除已下载（N）」挂载闸+计数文案）；
 * - `hasAnyItem` = 下载域是否有任一可挂项（分隔线闸与 ⋮ 菜单空态判定复用，
 *   派生值不入 equals——既有构造点双参签名不变）。
 */
internal data class DownloadMenuFacts(val updatable: Int, val downloaded: Int) {
    val hasAnyItem: Boolean get() = updatable > 0 || downloaded > 0
}

/** 成员行表 → [DownloadMenuFacts]（memberRows combine 的纯映射段） */
internal fun downloadMenuFacts(rows: Map<String, DownloadEntity>): DownloadMenuFacts =
    DownloadMenuFacts(
        updatable = rows.values.count {
            it.state == DownloadState.COMPLETED && isUnlockManualTrackId(it.trackId)
        },
        downloaded = rows.size,
    )

/**
 * ⋮ 菜单管理段是否至少挂一项（与 PlaylistScreen 逐项闸同口径下沉）：
 * srv_ → uploads 伪单全藏（「重新拉取」被 refreshable 闸滤 + 「删除歌单」
 * 服务端硬拒死入口），普通单「删除歌单」恒挂；lib_ →「从曲库移除」恒挂；
 * nc_ → 导入/外链两项均依赖数字 nid。与 [DownloadMenuFacts.hasAnyItem]
 * 合流判空——管理段+下载域全空时屏侧 ⋮ 入口钮不挂（点开即空弹层）。
 */
internal fun hasManagementMenuItems(
    scope: Scope?,
    isUploads: Boolean,
    ncNeteaseId: String?,
): Boolean = when (scope) {
    Scope.SRV -> !isUploads
    Scope.LIB -> true
    Scope.NC -> ncNeteaseId != null
    null -> false
}

/**
 * 「添加到歌单」回执 → notice 文案（候选规格 B §D，web useAddToPlaylist 口径；
 * Search/Player/Queue/History 四宿主 VM 与本 VM 共用同一份映射，防跨屏文案漂移）：
 * ADDED/RESTORED →「已加入《歌单名》」；EXISTS →「「曲名」已在《歌单名》里」；
 * NOT_FOUND/INVALID →「加入歌单失败」（异常路径由各 VM `userMessage()` 兜底）。
 */
internal fun playlistAppendNotice(outcome: PlaylistAppendOutcome, trackName: String): String =
    when (outcome.result) {
        PlaylistAppendResult.ADDED, PlaylistAppendResult.RESTORED ->
            "已加入《${outcome.playlistName}》"
        PlaylistAppendResult.EXISTS ->
            "「$trackName」已在《${outcome.playlistName}》里"
        else -> "加入歌单失败"
    }

/** 音源更新扫描终态 → notice 文案（download-refresh §5.1 四态映射） */
internal fun scanSummaryText(s: DownloadRefreshScanner.ScanState.Done): String = when {
    s.cancelled ->
        "已取消检查" + if (s.requeued > 0) "，已重下 ${s.requeued} 首" else ""
    s.requeued > 0 ->
        "发现 ${s.requeued} 首音源更新，已重新加入下载" +
            if (s.failed > 0) "（${s.failed} 首检查失败）" else ""
    s.failed > 0 -> "检查完成：音源均为最新（${s.failed} 首未能检查）"
    else -> "已下载歌曲音源均为最新"
}
