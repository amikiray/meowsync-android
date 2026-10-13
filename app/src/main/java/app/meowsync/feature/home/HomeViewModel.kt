package app.meowsync.feature.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.meowsync.core.data.DownloadStates
import app.meowsync.core.data.LibraryPlaylistBrief
import app.meowsync.core.data.PlaylistCacheRepository
import app.meowsync.core.data.PlaylistTombstoneDao
import app.meowsync.core.data.SettingsRepository
import app.meowsync.core.data.SyncRepository
import app.meowsync.core.download.TrackDownloadManager
import app.meowsync.core.model.ImportPlaylistBody
import app.meowsync.core.model.ServerPlaylist
import app.meowsync.core.model.Track
import app.meowsync.core.network.ApiException
import app.meowsync.core.network.MeowSyncApi
import app.meowsync.core.network.apiCall
import app.meowsync.core.playback.PlaybackController
import app.meowsync.core.playback.QueueItemSourceType
import app.meowsync.core.playback.QueueSource
import app.meowsync.core.util.refreshableByUpstream
import app.meowsync.di.ApplicationScope
import app.meowsync.feature.history.HistoryDocCodec
import app.meowsync.feature.playlist.PlaylistIdCodec
import app.meowsync.ui.components.AppNotices
import app.meowsync.ui.components.ScreenState
import app.meowsync.ui.components.ServerPlaylistEvents
import app.meowsync.ui.components.userMessage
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
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json

/** home 屏双 Tab（§13.1 library/archives） */
enum class HomeTab { LIBRARY, ARCHIVES }

/**
 * §13.4 home 屏 ViewModel：
 * - library tab = `synced_playlist` + `lib:index` 序（Room Flow 直通）+
 *   `doc:meowsync-play-history` 最近播放横排 + downloads 完成数 join（「已下载 x」徽标）；
 * - archives tab = `GET /playlists`（init/导入/行重拉后重拉 + 下拉刷新，
 *   删除为乐观摘行不重拉）+ 导入/从网易云重新拉取/删除/下载到本机；
 * - library 下拉触发 `SyncRepository.syncNow()`（先拉后推）；archives 下拉
 *   触发 `pullRefreshArchives()`（重拉 /playlists，Ready 内容保留不换 Loading）。
 */
@HiltViewModel
class HomeViewModel @Inject constructor(
    private val api: MeowSyncApi,
    private val playlistCache: PlaylistCacheRepository,
    private val tombstones: PlaylistTombstoneDao,
    private val sync: SyncRepository,
    private val downloads: TrackDownloadManager,
    private val controller: PlaybackController,
    settings: SettingsRepository,
    private val json: Json,
    @param:ApplicationScope private val appScope: CoroutineScope,
) : ViewModel() {

    // ── library tab ──

    val library: StateFlow<ScreenState<List<LibraryPlaylistBrief>>> = playlistCache.library
        .map<List<LibraryPlaylistBrief>, ScreenState<List<LibraryPlaylistBrief>>> {
            ScreenState.Ready(it)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), ScreenState.Loading)

    /** 「最近播放」横排：`doc:meowsync-play-history`（Web slimTrack 数组，20 条封顶同源） */
    val recentTracks: StateFlow<List<Track>> =
        playlistCache.observeDoc(HistoryDocCodec.DOC_PLAY_HISTORY.removePrefix("doc:"))
            .map { HistoryDocCodec.tracks(it?.valueJson, json).take(RECENT_CAP) }
            .flowOn(Dispatchers.Default)
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    /**
     * `fromIndexOnly` 占位行的细分：lib:index 登记但 synced_playlist 无行——
     * 有墓碑记录 = 他端已删（「已删除」）；无墓碑 = 行未同步到（「同步中」）。
     * 墓碑表无 Flow 查询——按 library 每次发射对 indexOnly id 逐个 byId 核（N 很小）。
     */
    val tombstonedIds: StateFlow<Set<String>> = playlistCache.library
        .map { list ->
            buildSet {
                for (b in list) {
                    if (b.fromIndexOnly && tombstones.byId(b.playlistId) != null) {
                        add(b.playlistId)
                    }
                }
            }
        }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptySet())

    /** 下载完成计数 join：key=下载时登记的 playlistId 上下文（PlaylistIdCodec 编码串） */
    val downloadedCounts: StateFlow<Map<String, Int>> = downloads.downloads
        .map { rows ->
            rows.asSequence()
                .filter { it.state == DownloadStates.COMPLETED }
                .mapNotNull { it.playlistId }
                .groupingBy { it }
                .eachCount()
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyMap())

    /** 「本地下载」伪单计数（全部完成行） */
    val downloadedTotal: StateFlow<Int> = downloads.downloads
        .map { rows -> rows.count { it.state == DownloadStates.COMPLETED } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0)

    // ── archives tab ──

    private val _archives =
        MutableStateFlow<ScreenState<List<ServerPlaylist>>>(ScreenState.Loading)
    val archives: StateFlow<ScreenState<List<ServerPlaylist>>> = _archives.asStateFlow()

    /**
     * 在途乐观删除的 dbId 集：refreshArchives 写 Ready 前滤除——在途 GET
     * 先于服务端 commit 回包时不会把已删行带回来（回魂防呆）。
     */
    private val pendingDeleteIds = MutableStateFlow<Set<Long>>(emptySet())

    /** library tab 下拉刷新指示（syncNow 驱动） */
    private val _syncing = MutableStateFlow(false)
    val syncing: StateFlow<Boolean> = _syncing.asStateFlow()

    /** archives tab 下拉刷新指示（pullRefreshArchives 驱动，与 syncing 各自独立） */
    private val _archivesRefreshing = MutableStateFlow(false)
    val archivesRefreshing: StateFlow<Boolean> = _archivesRefreshing.asStateFlow()

    /** 导入/删除等长任务的 busy 标（禁用重复提交） */
    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    private val _notice = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val notice: SharedFlow<String> = _notice.asSharedFlow()

    val qqLoggedIn: StateFlow<Boolean> = settings.qqLoggedIn
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    init {
        refreshArchives()
        viewModelScope.launch {
            runCatching { apiCall(json) { api.qqStatus() } }
                .onSuccess { if (it.code == 200) settings.setQqLoggedIn(it.loggedIn) }
        }
        // 详情屏 srv_ 乐观删回播（ServerPlaylistEvents）：摘行 + 清在途登记，防幽灵行
        viewModelScope.launch {
            ServerPlaylistEvents.deletedIds.collect { id ->
                pendingDeleteIds.update { it - id }
                _archives.update { state ->
                    (state as? ScreenState.Ready)
                        ?.let { ScreenState.Ready(it.data.filterNot { p -> p.id == id }) }
                        ?: state
                }
            }
        }
        // 详情屏新增回播（nc_「导入到云端歌单」成功）：重拉 archives——
        // keep-content 路径 Ready 态不翻 Loading
        viewModelScope.launch {
            ServerPlaylistEvents.changed.collect { refreshArchives() }
        }
    }

    // ── library tab 动作 ──

    /** 下拉刷新：SyncRepository pull+push（§13.4 library tab 契约） */
    fun syncNow() {
        if (_syncing.value) return
        viewModelScope.launch {
            _syncing.value = true
            try {
                sync.syncNow()
            } catch (e: CancellationException) {
                throw e    // 协程取消不可吞
            } catch (e: Exception) {
                notify(e.userMessage())
            } finally {
                _syncing.value = false
            }
        }
    }

    /** 最近播放行点击 → 以整条历史为队列播放（QueueSource.HISTORY） */
    fun playRecent(index: Int) = viewModelScope.launch {
        val recent = recentTracks.value
        if (recent.isEmpty()) return@launch
        runCatching {
            controller.playQueue(
                recent,
                index.coerceIn(0, recent.size - 1),
                QueueSource(QueueItemSourceType.HISTORY, null, "最近播放"),
            )
        }.onFailure { AppNotices.post(it.userMessage()) }
    }

    // ── archives tab 动作 ──

    private var archivesJob: Job? = null

    fun refreshArchives() {
        if (archivesJob?.isActive == true) return
        archivesJob = viewModelScope.launch {
            // 已有 Ready 内容时保留不翻 Loading——否则下拉重拉会 LazyColumn→
            // LoadingBox 双菊花 + 内容闪空；失败也不翻 Error，改走 notice 报一声
            val keepContent = _archives.value is ScreenState.Ready
            if (!keepContent) _archives.value = ScreenState.Loading
            try {
                val resp = apiCall(json) { api.serverPlaylists() }
                if (resp.code == 200) {
                    // 滤除在途删除行：本次 GET 可能先于服务端 commit 发出，不回魂已删行
                    val pending = pendingDeleteIds.value
                    _archives.value =
                        ScreenState.Ready(resp.playlists.filterNot { it.id in pending })
                } else if (keepContent) {
                    notify("刷新失败 (${resp.code})")
                } else {
                    _archives.value = ScreenState.Error("加载失败 (${resp.code})")
                }
            } catch (e: CancellationException) {
                throw e    // 协程取消不可吞
            } catch (e: Exception) {
                if (keepContent) {
                    notify(e.userMessage())
                } else {
                    _archives.value = ScreenState.Error(e.userMessage())
                }
            }
        }
    }

    /**
     * archives tab 下拉刷新：复用 refreshArchives 单飞语义（在途 job 直接 join 等落地，
     * 不并发第二发 GET），转轮置位到本批写完再收。
     */
    fun pullRefreshArchives() {
        if (_archivesRefreshing.value) return
        viewModelScope.launch {
            _archivesRefreshing.value = true
            try {
                refreshArchives()
                archivesJob?.join()
            } finally {
                _archivesRefreshing.value = false
            }
        }
    }

    /** 「从网易云 ID 导入」（§13.4）：输入归一（裸 id/分享链接）→ importPlaylist → 刷新 */
    fun importPlaylist(input: String) {
        val id = PlaylistIdCodec.parseNeteasePlaylistIdInput(input)
        if (id == null) {
            notify("请输入有效的网易云歌单 ID 或链接")
            return
        }
        if (_busy.value) return
        viewModelScope.launch {
            _busy.value = true
            try {
                val resp = apiCall(json) {
                    api.importPlaylist(ImportPlaylistBody(neteasePlaylistId = id))
                }
                if (resp.code == 200) {
                    notify("导入完成")
                    refreshArchives()
                } else {
                    notify("导入失败 (${resp.code})")
                }
            } catch (e: CancellationException) {
                throw e    // 协程取消不可吞
            } catch (e: Exception) {
                notify(
                    when {
                        e is ApiException && e.code == 409 -> "歌单正在删除中，稍后再试"
                        else -> e.userMessage()
                    },
                )
            } finally {
                _busy.value = false
            }
        }
    }

    /** 行菜单「从网易云重新拉取」（非数字 nid 行服务端回 400——屏侧已隐藏入口，此处再兜） */
    fun refreshServerPlaylist(p: ServerPlaylist) {
        if (!p.refreshableByUpstream() || _busy.value) return
        viewModelScope.launch {
            _busy.value = true
            try {
                val resp = apiCall(json) { api.refreshPlaylist(p.id) }
                if (resp.code == 200) {
                    notify("已刷新")
                    refreshArchives()
                } else {
                    notify("刷新失败 (${resp.code})")
                }
            } catch (e: CancellationException) {
                throw e    // 协程取消不可吞
            } catch (e: Exception) {
                notify(e.userMessage())
            } finally {
                _busy.value = false
            }
        }
    }

    /**
     * 乐观删除：先行把行从 archives 列表摘掉（UI 瞬时响应），删除请求挂
     * 应用级 scope 后台跑——VM 销毁不丢在途请求。成功不再 refreshArchives：
     * 服务端删的就是这一行，本地列表已与其一致；失败按原下标插回 + 报错。
     * `_busy` 入场即 CAS 占位（appScope 跑在 Default 上——launch 块内置位
     * 有 check-then-set 窗口）；在途 id 记 pendingDeleteIds，在途 refresh
     * 写 Ready 时滤除防回魂。404 按成功计（幂等删——目标终态已成立，
     * 过期/连击请求不得回插幽灵行）。提示走 [AppNotices]——完成时本屏
     * 可能已 pop，VM 级 `_notice` 随组合销毁丢消息。
     */
    fun deleteServerPlaylist(p: ServerPlaylist) {
        if (p.neteasePlaylistId == "local_uploads") return
        if (!_busy.compareAndSet(false, true)) {
            notify("正在处理中")
            return
        }
        // 快照原下标仅供失败回滚定位；移除走 update 按 id 滤（lambda 可重放，removeAt 会错行）
        val index = (_archives.value as? ScreenState.Ready)
            ?.data?.indexOfFirst { it.id == p.id } ?: -1
        pendingDeleteIds.update { it + p.id }
        _archives.update { state ->
            (state as? ScreenState.Ready)
                ?.let { ScreenState.Ready(it.data.filterNot { row -> row.id == p.id }) }
                ?: state
        }
        appScope.launch {
            try {
                val resp = apiCall(json) { api.deletePlaylist(p.id) }
                if (resp.code == 200 || resp.code == 404) {
                    AppNotices.post("已删除")
                } else {
                    restoreArchiveRow(p, index)
                    AppNotices.post("删除失败 (${resp.code})")
                }
            } catch (e: CancellationException) {
                throw e    // 协程取消不可吞
            } catch (e: Exception) {
                if (e is ApiException && (e.code == 404 || e.httpStatus == 404)) {
                    AppNotices.post("已删除")
                } else {
                    restoreArchiveRow(p, index)
                    AppNotices.post(e.userMessage())
                }
            } finally {
                pendingDeleteIds.update { it - p.id }
                _busy.value = false
            }
        }
    }

    /** 乐观删除回滚：按原下标插回（期间手动刷新已带回该行则不再重插；index<0/越界追加尾部） */
    private fun restoreArchiveRow(p: ServerPlaylist, index: Int) {
        _archives.update { state ->
            val ready = state as? ScreenState.Ready ?: return@update state
            if (ready.data.any { it.id == p.id }) return@update state
            val list = ready.data.toMutableList()
            list.add(if (index < 0) list.size else index.coerceAtMost(list.size), p)
            ScreenState.Ready(list)
        }
    }

    /** 「下载到本机」：先拉 detail 拿 tracks，再 enqueueAll（上下文 = srv_<dbId>） */
    fun downloadServerPlaylist(p: ServerPlaylist) {
        if (_busy.value) return
        viewModelScope.launch {
            _busy.value = true
            try {
                val resp = apiCall(json) { api.serverPlaylistDetail(p.id) }
                val tracks = resp.playlist?.tracks ?: emptyList()
                if (resp.code != 200 || resp.playlist == null) {
                    notify("歌单不存在")
                } else if (tracks.isEmpty()) {
                    notify("歌单为空")
                } else {
                    downloads.enqueueAll(tracks, PlaylistIdCodec.encodeSrv(p.id))
                    notify("已加入下载队列（${tracks.size} 首）")
                }
            } catch (e: CancellationException) {
                throw e    // 协程取消不可吞
            } catch (e: Exception) {
                notify(e.userMessage())
            } finally {
                _busy.value = false
            }
        }
    }

    private fun notify(message: String) {
        _notice.tryEmit(message)
    }

    private companion object { const val RECENT_CAP = 20 }
}
