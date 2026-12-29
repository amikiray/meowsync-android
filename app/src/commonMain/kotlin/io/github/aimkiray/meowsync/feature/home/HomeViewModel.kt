package io.github.aimkiray.meowsync.feature.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.aimkiray.meowsync.core.data.DownloadState
import io.github.aimkiray.meowsync.core.data.LibraryPlaylistBrief
import io.github.aimkiray.meowsync.core.data.PlaylistCacheRepository
import io.github.aimkiray.meowsync.core.data.PlaylistTombstoneDao
import io.github.aimkiray.meowsync.core.data.SettingsRepository
import io.github.aimkiray.meowsync.core.data.SyncRepository
import io.github.aimkiray.meowsync.core.download.TrackDownloadManager
import io.github.aimkiray.meowsync.core.model.ImportPlaylistBody
import io.github.aimkiray.meowsync.core.model.ServerPlaylist
import io.github.aimkiray.meowsync.core.model.Track
import io.github.aimkiray.meowsync.core.network.ApiException
import io.github.aimkiray.meowsync.core.network.MeowSyncApi
import io.github.aimkiray.meowsync.core.network.MusicRepository
import io.github.aimkiray.meowsync.core.network.apiCall
import io.github.aimkiray.meowsync.core.playback.PlaybackController
import io.github.aimkiray.meowsync.core.playback.PlaybackOrder
import io.github.aimkiray.meowsync.core.playback.QueueItemSourceType
import io.github.aimkiray.meowsync.core.playback.QueueSource
import io.github.aimkiray.meowsync.core.util.refreshableByUpstream
import io.github.aimkiray.meowsync.core.util.runSuspendCatching
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import io.github.aimkiray.meowsync.feature.history.HistoryDocCodec
import io.github.aimkiray.meowsync.feature.playlist.PlaylistCoverCandidate
import io.github.aimkiray.meowsync.feature.playlist.PlaylistDoc
import io.github.aimkiray.meowsync.feature.playlist.PlaylistEditInput
import io.github.aimkiray.meowsync.feature.playlist.PlaylistIdCodec
import io.github.aimkiray.meowsync.feature.playlist.isBlankLocalPlaylistId
import io.github.aimkiray.meowsync.feature.playlist.isEditablePlaylistId
import io.github.aimkiray.meowsync.feature.playlist.playlistUpdateErrorMessage
import io.github.aimkiray.meowsync.feature.playlist.trackCoverCandidates
import io.github.aimkiray.meowsync.ui.components.AppNotices
import io.github.aimkiray.meowsync.ui.components.ScreenState
import io.github.aimkiray.meowsync.ui.components.ServerPlaylistEvents
import io.github.aimkiray.meowsync.ui.components.userMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json

/** home 屏双 Tab（§13.1 library/archives） */
enum class HomeTab { LIBRARY, ARCHIVES }

/** 曲库行编辑弹窗初态（从 synced_playlist.rawJson 解析） */
data class LibraryPlaylistEditTarget(
    val playlistId: String,
    val name: String,
    val coverImgUrl: String?,
    val isBlankLocal: Boolean,
    val hasCustomCover: Boolean,
    val originName: String?,
    val coverCandidates: List<PlaylistCoverCandidate>,
)

/**
 * §13.4 home 屏 ViewModel：
 * - library tab = `synced_playlist` + `lib:index` 序（Room Flow 直通）+
 *   `doc:meowsync-play-history` 最近播放横排 + downloads 完成数 join（「已下载 x」徽标）；
 * - archives tab = `GET /playlists`（init/导入/行重拉后重拉 + 下拉刷新，
 *   删除为乐观摘行不重拉）+ 导入/从网易云重新拉取/删除/下载到本机；
 * - library 下拉触发 `SyncRepository.syncNow()`（先拉后推）；archives 下拉
 *   触发 `pullRefreshArchives()`（重拉 /playlists，Ready 内容保留不换 Loading）。
 */
class HomeViewModel(
    private val api: MeowSyncApi,
    private val playlistCache: PlaylistCacheRepository,
    private val tombstones: PlaylistTombstoneDao,
    private val sync: SyncRepository,
    private val downloads: TrackDownloadManager,
    private val controller: PlaybackController,
    private val music: MusicRepository,
    settings: SettingsRepository,
    private val json: Json,
    private val appScope: CoroutineScope,
) : ViewModel() {

    // ── library tab ──

    /**
     * library 上游重订阅触发：`.catch` 落 Error 后上游 Flow 已终结（死流），
     * Error 态重试钮/下拉刷新（同走 [syncNow]）必须经本信号驱动
     * flatMapLatest 重收 `playlistCache.library`，恢复出口才可达。
     */
    private val libraryRetry = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    @OptIn(ExperimentalCoroutinesApi::class)   // flatMapLatest
    val library: StateFlow<ScreenState<List<LibraryPlaylistBrief>>> = libraryRetry
        .onStart { emit(Unit) }   // 每次订阅先自触发一趟——WhileSubscribed 复订同口径
        .flatMapLatest {
            playlistCache.library
                .map<List<LibraryPlaylistBrief>, ScreenState<List<LibraryPlaylistBrief>>> {
                    ScreenState.Ready(it)
                }
                // 上游 Room Flow 链抛错不裸崩 collect——落 Error（带重试钮），
                // §13.5 三态约定；重订阅由 libraryRetry 触发（本趟内流已终结）
                .catch { e -> emit(ScreenState.Error(e.userMessage())) }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), ScreenState.Loading)

    /** 「最近播放」横排：`doc:meowsync-play-history`（Web slimTrack 数组，20 条封顶同源） */
    val recentTracks: StateFlow<List<Track>> =
        playlistCache.observeDoc(HistoryDocCodec.DOC_PLAY_HISTORY.removePrefix("doc:"))
            .map { entity ->
                if (entity == null || entity.deleted) emptyList()
                else HistoryDocCodec.tracks(entity.valueJson, json).take(RECENT_CAP)
            }
            .flowOn(Dispatchers.Default)
            .catch { emit(emptyList()) }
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
        .catch { emit(emptySet()) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptySet())

    /** 下载完成计数 join：key=下载时登记的 playlistId 上下文（PlaylistIdCodec 编码串） */
    val downloadedCounts: StateFlow<Map<String, Int>> = downloads.downloads
        .map { rows ->
            rows.asSequence()
                .filter { it.state == DownloadState.COMPLETED }
                .mapNotNull { it.playlistId }
                .groupingBy { it }
                .eachCount()
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyMap())

    /** 「本地下载」伪单计数（全部完成行） */
    val downloadedTotal: StateFlow<Int> = downloads.downloads
        .map { rows -> rows.count { it.state == DownloadState.COMPLETED } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0)


    // ── Cover Flow backside / embedded playing ──

    private val coverFlowBacksideLoader = CoverFlowBacksideLoader(playlistCache, music, json)
    private val coverFlowBacksideSelection = MutableStateFlow<String?>(null)

    /**
     * Selected-playlist-only loader. A null selection emits null and never touches
     * the network; changing selection uses flatMapLatest cancellation semantics.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    val coverFlowBackside: StateFlow<CoverFlowBacksideResult?> = coverFlowBacksideSelection
        .flatMapLatest { id ->
            if (id == null) flowOf(null) else coverFlowBacksideLoader.observe(id)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    /** Narrow playback projections for embedded Cover Flow Now Playing. */
    val playback = controller.playback
    val queueState = controller.queueState

    fun selectCoverFlowBackside(rawPlaylistId: String?) {
        coverFlowBacksideSelection.value = rawPlaylistId
    }

    /**
     * Start a valid backside track and report whether the queue command was accepted.
     * The callback is asynchronous for real controller work; invalid/unavailable data
     * reports false without posting a playback error notice.
     */
    fun playCoverFlowBackside(index: Int, onResult: (Boolean) -> Unit) {
        val ready = coverFlowBackside.value as? CoverFlowBacksideResult.Ready
        if (ready == null ||
            coverFlowBacksideSelection.value != ready.playlistId ||
            index !in ready.tracks.indices
        ) {
            onResult(false)
            return
        }
        viewModelScope.launch {
            val ok = runSuspendCatching {
                controller.playQueue(
                    ready.tracks,
                    index,
                    QueueSource(
                        QueueItemSourceType.PLAYLIST,
                        PlaylistIdCodec.encodeLib(ready.playlistId),
                        ready.title,
                    ),
                )
            }.onFailure { notify(it.userMessage()) }.isSuccess
            onResult(ok)
        }
    }

    /** Embedded scrub seek; the suspend controller API remains the only playback path. */
    fun seekCoverFlow(positionMs: Long, expectedQueueId: Long?) = viewModelScope.launch {
        controller.seekTo(positionMs, expectedQueueId)
    }

    /** Embedded wheel volume; volume never starts the playback service by itself. */
    fun setCoverFlowVolume(volume: Float) = viewModelScope.launch {
        runSuspendCatching { controller.setVolume(volume) }
            .onFailure { notify("音量设置失败") }
    }

    // ── archives tab ──

    private val _archives =
        MutableStateFlow<ScreenState<List<ServerPlaylist>>>(ScreenState.Loading)
    val archives: StateFlow<ScreenState<List<ServerPlaylist>>> = _archives.asStateFlow()

    /**
     * 在途乐观删除的 dbId 集：refreshArchives 写 Ready 前滤除——在途 GET
     * 先于服务端 commit 回包时不会把已删行带回来（回魂防呆）。
     */
    private val pendingDeleteIds = MutableStateFlow<Set<Long>>(emptySet())

    /** 详情屏发起乐观删时快照的原行与下标（仅主线程收集器访问），用于失败回滚 */
    private val remoteOptimisticDeletes = HashMap<Long, Pair<ServerPlaylist, Int>>()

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

    init {
        refreshArchives()
        viewModelScope.launch {
            runSuspendCatching { apiCall(json) { api.qqStatus() } }
                .onSuccess { if (it.code == 200) settings.setQqLoggedIn(it.loggedIn) }
        }
        // 详情屏 srv_ 乐观删全生命周期回播（单通道保序：Started -> Succeeded/Failed）
        viewModelScope.launch {
            ServerPlaylistEvents.deleteEvents.collect { event ->
                val id = event.dbId
                when (event) {
                    is ServerPlaylistEvents.DeleteEvent.Started -> {
                        val ready = _archives.value as? ScreenState.Ready
                        if (ready != null) {
                            val idx = ready.data.indexOfFirst { it.id == id }
                            if (idx >= 0) {
                                remoteOptimisticDeletes[id] = ready.data[idx] to idx
                            }
                        }
                        pendingDeleteIds.update { it + id }
                        _archives.update { state ->
                            (state as? ScreenState.Ready)
                                ?.let { ScreenState.Ready(it.data.filterNot { p -> p.id == id }) }
                                ?: state
                        }
                    }
                    is ServerPlaylistEvents.DeleteEvent.Succeeded -> {
                        remoteOptimisticDeletes.remove(id)
                        pendingDeleteIds.update { it - id }
                        _archives.update { state ->
                            (state as? ScreenState.Ready)
                                ?.let { ScreenState.Ready(it.data.filterNot { p -> p.id == id }) }
                                ?: state
                        }
                    }
                    is ServerPlaylistEvents.DeleteEvent.Failed -> {
                        val snapshot = remoteOptimisticDeletes.remove(id)
                        pendingDeleteIds.update { it - id }
                        if (snapshot != null) {
                            restoreArchiveRow(snapshot.first, snapshot.second)
                        } else if (_archives.value is ScreenState.Ready) {
                            refreshArchives()
                        }
                    }
                }
            }
        }
        // 详情屏新增回播（nc_「导入到我的歌单」成功）：重拉 archives——
        // keep-content 路径 Ready 态不翻 Loading
        viewModelScope.launch {
            ServerPlaylistEvents.changed.collect { refreshArchives() }
        }
    }

    // ── library tab 动作 ──

    /** 下拉刷新：SyncRepository pull+push（§13.4 library tab 契约） */
    internal val localPushBlocks = sync.localPushBlocks

    fun syncNow() {
        // CAS 原子入场——launch 块内置位的 check-then-set 有重入窗口
        if (!_syncing.compareAndSet(false, true)) return
        // library 死流的恢复出口（F2）：catch 落 Error 后上游已终结，发重订阅
        // 信号让 flatMapLatest 重收 playlistCache.library——Error 态重试钮与
        // 下拉同走本入口；Ready 态重收只是复读当前行集（StateFlow 等值去重
        // 不闪帧）。先于同步本体发射，上游恢复不等 sync 跑完
        libraryRetry.tryEmit(Unit)
        viewModelScope.launch {
            try {
                // VM 层显示态兜底：syncNow 内部锁楔死时 spinner 不永转
                //（锁本体修复归 SyncRepository 侧——withLock 可取消，超时即收）
                if (withTimeoutOrNull(SYNC_TIMEOUT_MS) { sync.syncNow() } == null) {
                    notify("同步超时，请稍后重试")
                }
            } catch (e: CancellationException) {
                throw e    // 协程取消不可吞
            } catch (e: Exception) {
                notify(e.userMessage())
            } finally {
                _syncing.value = false
            }
        }
    }

    /** 新建空白本地歌单（重名自动编号并置顶 lib:index.order） */
    fun createLocalPlaylist(
        name: String,
        onCreated: ((String) -> Unit)? = null,
    ) {
        viewModelScope.launch {
            runSuspendCatching { sync.createLocalPlaylist(name) }
                .onSuccess { out ->
                    if (!out.ok || out.playlistId == null) {
                        notify("请输入歌单名称")
                        return@onSuccess
                    }
                    notify(
                        if (out.autoNumbered) {
                            "已创建歌单《${out.name}》（重名已自动编号）"
                        } else {
                            "已创建歌单《${out.name}》"
                        },
                    )
                    onCreated?.invoke(PlaylistIdCodec.encodeLib(out.playlistId))
                }
                .onFailure { notify(it.userMessage()) }
        }
    }

    /** 读取单条已同步歌单的编辑弹窗初态（含封面候选与原名） */
    fun loadPlaylistEditTarget(
        playlistId: String,
        onLoaded: (LibraryPlaylistEditTarget?) -> Unit,
    ) {
        if (!isEditablePlaylistId(playlistId)) {
            onLoaded(null)
            return
        }
        viewModelScope.launch {
            val target = runSuspendCatching {
                val entity = playlistCache.observePlaylist(playlistId).first()
                    ?: return@runSuspendCatching null
                if (entity.deleted) return@runSuspendCatching null
                val doc = PlaylistDoc.rawObject(entity.rawJson, json)
                    ?: return@runSuspendCatching null
                val parsed = PlaylistDoc.parse(doc, json, playlistId = playlistId)
                val resolvedName = parsed.name.ifBlank { entity.name }
                LibraryPlaylistEditTarget(
                    playlistId = playlistId,
                    name = resolvedName,
                    coverImgUrl = parsed.coverImgUrl ?: entity.coverImgUrl,
                    isBlankLocal = isBlankLocalPlaylistId(playlistId),
                    hasCustomCover = parsed.coverCustom,
                    originName = parsed.originName?.takeIf { parsed.nameCustom && it != resolvedName },
                    coverCandidates = trackCoverCandidates(parsed.tracks),
                )
            }.getOrNull()
            onLoaded(target)
        }
    }

    /** 编辑已同步歌单的名称与封面 */
    fun updateLibraryPlaylist(
        playlistId: String,
        input: PlaylistEditInput,
        onResult: (Boolean) -> Unit = {},
    ) {
        viewModelScope.launch {
            runSuspendCatching { sync.updateSyncedPlaylist(playlistId, input) }
                .onSuccess { out ->
                    if (out.ok) {
                        if (out.changed) notify("已更新《${out.name}》")
                        onResult(true)
                    } else {
                        notify(playlistUpdateErrorMessage(out.error))
                        onResult(false)
                    }
                }
                .onFailure {
                    notify(it.userMessage())
                    onResult(false)
                }
        }
    }

    /** 从曲库移除歌单（落墓碑 + 重建 lib:index + 顺带清服务端镜像，与 PlaylistViewModel 同口径） */
    fun deleteLibraryPlaylist(playlistId: String) {
        appScope.launch {
            runSuspendCatching { sync.deleteSyncedPlaylist(playlistId) }
                .onSuccess {
                    appScope.launch {
                        runSuspendCatching { api.removeLocalMirror(playlistId) }
                            .onSuccess { ServerPlaylistEvents.postChanged() }
                    }
                    AppNotices.post("已从曲库移除")
                }
                .onFailure { AppNotices.post(it.userMessage()) }
        }
    }

    /** 调整曲库歌单顺序：direction = -1 上移 / +1 下移 / Int.MIN_VALUE 置顶 */
    fun moveLibraryPlaylist(playlistId: String, direction: Int) {
        val current = (library.value as? ScreenState.Ready)?.data ?: return
        val ids = current.filterNot { it.fromIndexOnly }.map { it.playlistId }.toMutableList()
        val from = ids.indexOf(playlistId)
        if (from < 0 || ids.size < 2) return
        val to = when (direction) {
            Int.MIN_VALUE -> 0
            else -> (from + direction).coerceIn(0, ids.lastIndex)
        }
        if (from == to) return
        val item = ids.removeAt(from)
        ids.add(to, item)
        viewModelScope.launch {
            runSuspendCatching { sync.reorderLibraryPlaylists(ids) }
                .onFailure { notify(it.userMessage()) }
        }
    }

    /** 最近播放行点击 → 以整条历史为队列播放（QueueSource.HISTORY） */
    fun playRecent(index: Int) = viewModelScope.launch {
        playRecentAccepted(index)
    }

    /** 挂起版播放最近历史：确认成功建队且 current 非空再返回 true，供页面决定是否跳转 Player */
    suspend fun playRecentAccepted(index: Int): Boolean {
        val recent = recentTracks.value
        if (recent.isEmpty()) return false
        return runSuspendCatching {
            controller.playQueue(
                recent,
                index.coerceIn(0, recent.size - 1),
                QueueSource(QueueItemSourceType.HISTORY, null, "最近播放"),
            )
            controller.queueState.value.current != null
        }.onFailure { AppNotices.post(it.userMessage()) }.getOrDefault(false)
    }

    val hasNowPlaying: StateFlow<Boolean> = controller.queueState
        .map { it.current != null }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), controller.queueState.value.current != null)

    val canShuffle: StateFlow<Boolean> = combine(
        recentTracks,
        controller.queueState,
    ) { recent, queue ->
        ipodShuffleTracks(recent, queue.items.map { it.track }).isNotEmpty()
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    @OptIn(ExperimentalAtomicApi::class)
    private val shuffleInFlight = AtomicBoolean(false)

    /**
     * 随机播放：用已加载的最近播放或当前队列建队。成功且已有 current 时返回 true。
     * CAS 占位防连点双发；失败/空源不导航。
     */
    @OptIn(ExperimentalAtomicApi::class)
    suspend fun shuffleAll(): Boolean {
        if (!shuffleInFlight.compareAndSet(false, true)) return false
        try {
            val tracks = ipodShuffleTracks(
                recentTracks.value,
                controller.queueState.value.items.map { it.track },
            )
            if (tracks.isEmpty()) return false
            return runSuspendCatching {
                controller.playQueue(
                    tracks,
                    0,
                    QueueSource(QueueItemSourceType.HISTORY, null, "随机播放"),
                    PlaybackOrder.SHUFFLED,
                )
                controller.queueState.value.current != null
            }.onFailure { AppNotices.post(it.userMessage()) }.getOrDefault(false)
        } finally {
            shuffleInFlight.store(false)
        }
    }

    // ── archives tab 动作 ──

    private var archivesJob: Job? = null

    /**
     * 重拉 /playlists 单飞。重试语义 = 重启 Job（对齐 PlaylistViewModel.reload）：
     * 在途 job 先作废再重发——isActive 早退会把楔死请求锁成永久 Loading
     * （Loading 态无重试钮、空 Loading 无可滚子项下拉手势也失效）。
     */
    fun refreshArchives() {
        archivesJob?.cancel()
        archivesJob = viewModelScope.launch {
            // 已有 Ready 内容时保留不翻 Loading——否则下拉重拉会 LazyColumn→
            // LoadingBox 双菊花 + 内容闪空；失败也不翻 Error，改走 notice 报一声
            val keepContent = _archives.value is ScreenState.Ready
            if (!keepContent) _archives.value = ScreenState.Loading
            try {
                // VM 层兜底超时（传输层 socket 档之外的双保险）：请求永挂落
                // Error/notice 收口，不再把 archivesJob 与 Loading 态楔死
                val resp = withTimeoutOrNull(ARCHIVES_FETCH_TIMEOUT_MS) {
                    apiCall(json) { api.serverPlaylists() }
                }
                if (resp == null) {
                    if (keepContent) {
                        notify("刷新失败：请求超时，请重试")
                    } else {
                        _archives.value = ScreenState.Error("请求超时，请重试")
                    }
                } else if (resp.code == 200) {
                    // 滤除在途删除行（本屏 + 详情屏）：本次 GET 可能先于服务端 commit 发出，不回魂已删行
                    val pending = pendingDeleteIds.value + ServerPlaylistEvents.inFlightDeleteIds.value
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
     * archives tab 下拉刷新：复用 refreshArchives 重启语义（在途 job 作废重发），
     * 转轮置位到本批写完再收；join 设上限兜底——新批 job 自带拉取超时，本窗
     * 仅作保险丝保证 `_archivesRefreshing` 必复位。
     */
    fun pullRefreshArchives() {
        // CAS 原子入场——launch 块内置位的 check-then-set 有重入窗口
        if (!_archivesRefreshing.compareAndSet(false, true)) return
        viewModelScope.launch {
            try {
                refreshArchives()
                withTimeoutOrNull(ARCHIVES_PULL_JOIN_TIMEOUT_MS) {
                    // 若期间因 ServerPlaylistEvents 等触发新 refreshArchives 重启，继续跟等到最新 job 收口
                    while (true) {
                        val current = archivesJob ?: break
                        current.join()
                        if (archivesJob === current) break
                    }
                }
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
        // CAS 原子入场（对齐 deleteServerPlaylist）——launch 块内置位的
        // check-then-set 窗口期可放双发；请求楔死由超时兜底复位 busy
        if (!_busy.compareAndSet(false, true)) return
        viewModelScope.launch {
            try {
                val resp = withTimeoutOrNull(BUSY_OP_TIMEOUT_MS) {
                    apiCall(json) {
                        api.importPlaylist(ImportPlaylistBody(neteasePlaylistId = id))
                    }
                }
                if (resp == null) {
                    notify("导入超时，请稍后重试")
                } else if (resp.code == 200) {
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
        if (!p.refreshableByUpstream()) return
        if (!_busy.compareAndSet(false, true)) return
        viewModelScope.launch {
            try {
                val resp = withTimeoutOrNull(BUSY_OP_TIMEOUT_MS) {
                    apiCall(json) { api.refreshPlaylist(p.id) }
                }
                if (resp == null) {
                    notify("刷新超时，请稍后重试")
                } else if (resp.code == 200) {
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
                val resp = withTimeoutOrNull(BUSY_OP_TIMEOUT_MS) {
                    apiCall(json) { api.deletePlaylist(p.id) }
                }
                if (resp == null) {
                    pendingDeleteIds.update { it - p.id }
                    restoreArchiveRow(p, index)
                    AppNotices.post("删除超时，请稍后重试")
                } else if (resp.code == 200 || resp.code == 404) {
                    AppNotices.post("已删除")
                } else {
                    pendingDeleteIds.update { it - p.id }
                    restoreArchiveRow(p, index)
                    AppNotices.post("删除失败 (${resp.code})")
                }
            } catch (e: CancellationException) {
                throw e    // 协程取消不可吞
            } catch (e: Exception) {
                if (e is ApiException && (e.code == 404 || e.httpStatus == 404)) {
                    AppNotices.post("已删除")
                } else {
                    pendingDeleteIds.update { it - p.id }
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
        if (!_busy.compareAndSet(false, true)) return
        viewModelScope.launch {
            try {
                // detail 预拉是唯一的挂起点（enqueueAll 本身即返）——兜底超时
                // 防请求楔死把 busy 锁成真，行操作全瘫
                val resp = withTimeoutOrNull(DETAIL_FETCH_TIMEOUT_MS) {
                    apiCall(json) { api.serverPlaylistDetail(p.id) }
                }
                if (resp == null) {
                    notify("请求超时，请重试")
                    return@launch
                }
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

    companion object {
        internal const val RECENT_CAP = 20

        /**
         * /playlists 拉取 VM 层兜底超时——绑定的是 UI 档 requestTimeout
         * （RequestPolicies.UI_REQUEST_TIMEOUT_MS=20s，/playlists 列表与
         * /playlists/{id} 详情同命中），非 socket 30s 档：同值双保险，先触发
         * 者收口——apiCall 挂起点若落在 requestTimeout 覆盖之外（策略漂移/
         * 引擎排队前的挂起段）仍由本档兜底，archivesJob/Loading 态不楔死
         */
        internal const val ARCHIVES_FETCH_TIMEOUT_MS = 20_000L

        /** 下拉转轮 join 上限（略大于拉取超时，保证转轮必复位） */
        internal const val ARCHIVES_PULL_JOIN_TIMEOUT_MS = 25_000L

        /** import/refresh 长请求兜底：对齐 RequestPolicies 600s 档 + 余量 */
        internal const val BUSY_OP_TIMEOUT_MS = 620_000L

        /**
         * 「下载到本机」detail 预拉兜底：/playlists/{id} 同命中 UI 档
         * requestTimeout=20s 先行收口——60s 在实际层级下是死保险（仅当
         * requestTimeout 策略漂移、路径掉出 UI 档后才可能触达）；值保留
         */
        internal const val DETAIL_FETCH_TIMEOUT_MS = 60_000L

        /**
         * syncNow 显示态兜底：VM 保险丝必须高于内核 pullAll 总截止
         * （SyncRepository.pullAllTimeoutMs=PULL_ALL_TIMEOUT_MS=300s）——
         * 330s = 300s + 30s push 余量，否则合法长同步（首拉/慢分页
         * 120–300s）反被 VM 超时主动取消可续传工作。现实触发面 = syncMutex
         * 被后台 syncSafely 占死的锁等待路径（spinners 不永转）。诚实记档：
         * withTimeoutOrNull 超时确会取消块内工作——若本趟 pull+push 真超过
         * 330s（须内核档先上调才可达），在途 syncNow 被本保险丝打断，sync
         * 按 since 水位续传、非破坏性。
         */
        internal const val SYNC_TIMEOUT_MS = 330_000L
    }
}

/** Recent tracks if present, else the current queue; empty when neither has items. */
internal fun ipodShuffleTracks(recent: List<Track>, queueTracks: List<Track>): List<Track> = when {
    recent.isNotEmpty() -> recent
    queueTracks.isNotEmpty() -> queueTracks
    else -> emptyList()
}
