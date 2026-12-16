package io.github.aimkiray.meowsync.feature.search

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.aimkiray.meowsync.core.data.LibraryPlaylistBrief
import io.github.aimkiray.meowsync.core.data.PlaylistCacheRepository
import io.github.aimkiray.meowsync.core.data.SettingsRepository
import io.github.aimkiray.meowsync.core.data.SyncRepository
import io.github.aimkiray.meowsync.core.download.TrackDownloadManager
import io.github.aimkiray.meowsync.core.model.NeteasePlaylistBrief
import io.github.aimkiray.meowsync.core.model.SearchHotItem
import io.github.aimkiray.meowsync.core.model.SuggestItem
import io.github.aimkiray.meowsync.core.model.Track
import io.github.aimkiray.meowsync.core.network.MusicRepository
import io.github.aimkiray.meowsync.core.playback.PlaybackController
import io.github.aimkiray.meowsync.core.playback.QueueItemSourceType
import io.github.aimkiray.meowsync.core.playback.QueueManager
import io.github.aimkiray.meowsync.core.playback.QueueSource
import io.github.aimkiray.meowsync.core.playback.QueueState
import io.github.aimkiray.meowsync.core.util.runSuspendCatching
import io.github.aimkiray.meowsync.feature.downloads.enqueueResultNotice
import io.github.aimkiray.meowsync.feature.downloads.removeDownloadsWithNotice
import io.github.aimkiray.meowsync.feature.playlist.playlistAppendNotice
import io.github.aimkiray.meowsync.feature.playlist.playlistCreateAndAppendNotice
import io.github.aimkiray.meowsync.ui.components.ScreenState
import io.github.aimkiray.meowsync.ui.components.userMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * §13.4 search 屏 ViewModel：suggest 防抖联想 + hot 标签云 + 结果双 Tab
 *（单曲 cloudsearch / 歌单 search）；单曲行动作 = 播/下一首播/加队列/下载。
 */
@OptIn(FlowPreview::class)
class SearchViewModel(
    private val music: MusicRepository,
    private val controller: PlaybackController,
    private val queueManager: QueueManager,
    private val downloads: TrackDownloadManager,
    settings: SettingsRepository,
    private val playlistCache: PlaylistCacheRepository,
    private val sync: SyncRepository,
) : ViewModel() {

    private val _query = MutableStateFlow("")
    val query: StateFlow<String> = _query.asStateFlow()

    /** suggest 联想（300ms 防抖；空串清空——不触发接口） */
    private val _suggestions = MutableStateFlow<List<SuggestItem>>(emptyList())
    val suggestions: StateFlow<List<SuggestItem>> = _suggestions.asStateFlow()

    /** hot 标签云（search_hot，进屏拉一次） */
    private val _hot = MutableStateFlow<List<SearchHotItem>>(emptyList())
    val hot: StateFlow<List<SearchHotItem>> = _hot.asStateFlow()

    /** 已提交过搜索才进结果态（否则展示 hot/suggest 引导区） */
    private val _searched = MutableStateFlow(false)
    val searched: StateFlow<Boolean> = _searched.asStateFlow()

    private val _songs = MutableStateFlow<ScreenState<List<Track>>>(ScreenState.Loading)
    val songs: StateFlow<ScreenState<List<Track>>> = _songs.asStateFlow()

    private val _playlists =
        MutableStateFlow<ScreenState<List<NeteasePlaylistBrief>>>(ScreenState.Loading)
    val playlists: StateFlow<ScreenState<List<NeteasePlaylistBrief>>> =
        _playlists.asStateFlow()

    /** 最近一次提交的关键词（重试沿用；QueueSource.name 记录） */
    private val _keyword = MutableStateFlow("")
    val keyword: StateFlow<String> = _keyword.asStateFlow()

    /** 当前曲高亮数据源（S-04）：queueState 热流直传（PlayerViewModel 同式） */
    val queueState: StateFlow<QueueState> = controller.queueState

    /** 波形闪烁门控源：事件驱动 isPlaying（QueueViewModel 同式，Eagerly 起收防冷流丢首拍） */
    val isPlaying: StateFlow<Boolean> = queueManager.playback
        .map { it.isPlaying }
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    private val _notice = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val notice: SharedFlow<String> = _notice.asSharedFlow()

    /** 提交搜索后抑制同词的滞后防抖 suggest，避免已切结果态仍触发多余联想请求/回填 */
    private var suppressedSuggestKeyword: String? = null
    private var suggestGen = 0L
    private var suggestJob: Job? = null

    init {
        viewModelScope.launch {
            runSuspendCatching { music.searchHot() }
                .onSuccess { _hot.value = it }
        }
        viewModelScope.launch {
            _query.debounce(SUGGEST_DEBOUNCE_MS)
                // 不在 debounce 后叠 distinctUntilChanged：防 300ms 内清空再重输同关键词时被吞掉联想
                .collectLatest { kw ->
                    val trimmed = kw.trim()
                    if (trimmed.isEmpty() || trimmed == suppressedSuggestKeyword) {
                        _suggestions.value = emptyList()
                        return@collectLatest
                    }
                    val gen = suggestGen
                    suggestJob?.cancel()
                    suggestJob = viewModelScope.launch {
                        try {
                            val items = music.searchSuggest(trimmed).take(SUGGEST_CAP)
                            if (gen == suggestGen && trimmed != suppressedSuggestKeyword) {
                                _suggestions.value = items
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            if (gen == suggestGen) _suggestions.value = emptyList()
                        }
                    }
                }
        }
    }

    fun onQueryChange(value: String) {
        suppressedSuggestKeyword = null
        suggestGen++
        suggestJob?.cancel()
        _query.value = value
        if (value.isBlank()) {
            _suggestions.value = emptyList()
            // 清空（X 钮 / 全删 / 空白输入）回引导态：searched 只进不出会让
            // 结果区滞留在旧关键词的列表上；在途 searchJob 一并作废——
            // 迟到的回包不得回填已清空的三态（await 抛 CancellationException
            // 自然收口）。_keyword 保留：retry() 仍按最近提交词重搜。
            _searched.value = false
            searchJob?.cancel()
        }
    }

    /** 在途搜索 job——新提交作废旧请求（回包晚到不得覆盖新关键词的三态） */
    private var searchJob: Job? = null

    /** 提交搜索：单曲/歌单两路独立并发写回（任一路先回即渲染，互不阻塞） */
    fun submit(rawKeyword: String = query.value) {
        val kw = rawKeyword.trim()
        if (kw.isEmpty()) return
        suppressedSuggestKeyword = kw
        suggestGen++
        suggestJob?.cancel()
        _query.value = kw
        _suggestions.value = emptyList()
        _keyword.value = kw
        _searched.value = true
        searchJob?.cancel()
        searchJob = viewModelScope.launch {
            _songs.value = ScreenState.Loading
            _playlists.value = ScreenState.Loading
            launch {
                _songs.value = runSuspendCatching { music.cloudSearch(kw, limit = 50) }.fold(
                    onSuccess = { ScreenState.Ready(it.songs) },
                    onFailure = { ScreenState.Error(it.userMessage()) },
                )
            }
            launch {
                _playlists.value = runSuspendCatching { music.searchPlaylists(kw, limit = 50) }.fold(
                    onSuccess = { ScreenState.Ready(it.playlists) },
                    onFailure = { ScreenState.Error(it.userMessage()) },
                )
            }
        }
    }

    fun retry() = submit(_keyword.value)

    // ── 单曲行动作（§13.4：播/下一首播/加队列/下载/加到歌单）──

    /**
     * 结果行点击「播放」：候选规格 B §A/§B——`insertNextAndPlay` 把该曲
     * 插到现有队列 `currentIndex+1`（NextUp 头）并立即跳播，**不**用
     * 搜索结果整表替换队列；同 id 已在队 → 去重跳播既有条目不产副本；
     * 队列级 `state.source` 不改写（插入条目级 source 用本字面量）。
     * 失败（QueueFullException 等）沿用 runCatching→notice 透传文案。
     */
    fun playAt(index: Int) = viewModelScope.launch { playAtAccepted(index) }

    /** @return true if the queue command was accepted. Empty/failed play does not navigate. */
    suspend fun playAtAccepted(index: Int): Boolean {
        val tracks = (_songs.value as? ScreenState.Ready)?.data ?: return false
        if (tracks.isEmpty()) return false
        return runSuspendCatching {
            queueManager.insertNextAndPlay(
                tracks[index.coerceIn(0, tracks.size - 1)],
                QueueSource(
                    QueueItemSourceType.SEARCH,
                    null,
                    "搜索：${_keyword.value.ifBlank { "结果" }}",
                ),
            )
            true
        }.onFailure { notify(it.userMessage()) }.getOrDefault(false)
    }

    fun addNext(track: Track) = viewModelScope.launch {
        runSuspendCatching { queueManager.addNext(track) }
            .onSuccess { notify("已添加到下一首播放") }
            .onFailure { notify(it.userMessage()) }
    }

    fun addToQueue(track: Track) = viewModelScope.launch {
        runSuspendCatching { queueManager.addToQueue(listOf(track)) }
            .onSuccess { notify("已加入队列") }
            .onFailure { notify(it.userMessage()) }
    }

    fun downloadTrack(track: Track) = viewModelScope.launch {
        // F2：判定+写入由引擎同一事务回传——幽灵 COMPLETED 行（行在件亡）
        // 在此走重排队自愈，不再被入队前的状态快照早退挡住
        notify(enqueueResultNotice(downloads.enqueue(track, null)))
    }

    // ── 行 ⋮「删除已下载」（download-refresh §5.4）──

    /** 行 ⋮ 双闸查表：`trackId → DownloadState?`（downloads Room 流驱动） */
    val downloadStates = downloads.downloads
        .map { rows -> rows.associate { it.trackId to it.state } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())

    /** 单曲删下载（sheet「删除已下载」确认后落点；无行 = 空操作不报 notice） */
    fun deleteTrackDownload(track: Track) = viewModelScope.launch {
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
     * 收口；成败 notice 按 `playlistAppendNotice` 文案口径（异常路径
     * `userMessage` 兜底——web useAddToPlaylist 同款）。
     */
    fun addToPlaylist(track: Track, playlistId: String) = viewModelScope.launch {
        runSuspendCatching { sync.appendTrackToPlaylist(playlistId, track) }
            .onSuccess { notify(playlistAppendNotice(it, track.name)) }
            .onFailure { notify(it.userMessage()) }
    }

    fun createPlaylistAndAdd(name: String, track: Track) = viewModelScope.launch {
        runSuspendCatching { sync.createLocalPlaylistAndAppend(name, track) }
            .onSuccess { notify(playlistCreateAndAppendNotice(it)) }
            .onFailure { notify(it.userMessage()) }
    }

    private fun notify(message: String) {
        _notice.tryEmit(message)
    }

    private companion object {
        const val SUGGEST_DEBOUNCE_MS = 300L
        const val SUGGEST_CAP = 10
    }
}
