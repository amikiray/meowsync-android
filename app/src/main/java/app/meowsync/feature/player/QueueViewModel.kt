package app.meowsync.feature.player

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.meowsync.core.download.TrackDownloadManager
import app.meowsync.core.model.Track
import app.meowsync.core.network.ServerUrlStore
import app.meowsync.core.playback.QueueManager
import app.meowsync.core.playback.QueueState
import app.meowsync.core.util.coverUrl
import app.meowsync.core.data.DownloadStates
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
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
@HiltViewModel
class QueueViewModel @Inject constructor(
    private val queueManager: QueueManager,
    private val downloads: TrackDownloadManager,
    private val serverUrlStore: ServerUrlStore,
) : ViewModel() {

    val queueState: StateFlow<QueueState> = queueManager.queueState

    /** 当前行「正在播放」指示器数据源 */
    val isPlaying: StateFlow<Boolean> = queueManager.playback
        .map { it.isPlaying }
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    private val _notice = Channel<String>(Channel.BUFFERED)
    val notice: Flow<String> = _notice.receiveAsFlow()

    /** trackId → 下载态（download() 幂等提示用，§11.5 同口径） */
    private val downloadStates: StateFlow<Map<String, String>> = downloads.downloads
        .map { rows -> rows.associate { it.trackId to it.state } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())

    fun coverUrl(track: Track, sizePx: Int = 96): String? =
        track.coverUrl(serverUrlStore.currentHttpUrl(), sizePx)

    /**
     * 点击行跳播——按 `queueId` 传参，落点在 QueueManager 锁内实时解析
     *（点击→执行间隙下标可能因连播/编辑漂移，§9.3 防漂移口径与 removeByQueueId 同）。
     */
    fun playAtQueueId(queueId: Long) = launch {
        runCatching { queueManager.playAtQueueId(queueId) }
            .onFailure { notify(it.message ?: "无法播放该项") }
    }

    /**
     * §9.4 拖动排序落点：合法域 [currentIndex+1, size)——previous/current 禁拖，
     * UI 侧已按区段限制拖动手柄，这里仍 runCatching 兜底（拖中状态可能已变）。
     */
    fun move(fromIndex: Int, toIndex: Int) = launch {
        if (fromIndex == toIndex) return@launch
        runCatching { queueManager.moveQueueItem(fromIndex, toIndex) }
            .onFailure { notify("移动失败：${it.message ?: ""}".trim()) }
    }

    /**
     * 菜单「上移/下移」（拖拽的无障碍替代）：按 queueId 实时解析下标，
     * 落点夹取 [currentIndex+1, size-1] 合法域后委托 moveQueueItem。
     */
    fun moveByQueueId(queueId: Long, delta: Int) = launch {
        val s = queueState.value
        val idx = s.items.indexOfFirst { it.queueId == queueId }
        if (idx < 0) return@launch
        val to = (idx + delta).coerceIn(s.currentIndex + 1, s.items.size - 1)
        if (to == idx) return@launch
        runCatching { queueManager.moveQueueItem(idx, to) }
            .onFailure { notify("移动失败：${it.message ?: ""}".trim()) }
    }

    /**
     * 按 queueId 定位删除——菜单/滑动手势发起时刻捕获的下标可能在操作间隙
     * 因自动连播/外部编辑前移而漂移，落点以实时下标为准。
     */
    fun removeByQueueId(queueId: Long) = launch {
        val idx = queueState.value.items.indexOfFirst { it.queueId == queueId }
        if (idx < 0) return@launch
        runCatching { queueManager.removeQueueItem(idx) }
            .onFailure { notify("移除失败：${it.message ?: ""}".trim()) }
    }

    /** §9.3 清空 NextUp 区段（保留 previous/current/main） */
    fun clearNextUp() = launch {
        runCatching { queueManager.clearNextUp() }
            .onFailure { notify("清空失败") }
    }

    fun togglePlayPause() = launch { queueManager.togglePlayPause() }

    /** TrackMenuSheet 行内动作 */
    fun addNext(track: Track) = launch {
        runCatching { queueManager.addNext(track) }
            .onSuccess { notify("已添加到下一首播放") }
            .onFailure { notify(queueFailureMessage(it)) }
    }

    fun addToQueue(track: Track) = launch {
        runCatching { queueManager.addToQueue(listOf(track)) }
            .onSuccess { notify("已加入队列") }
            .onFailure { notify(queueFailureMessage(it)) }
    }

    fun download(track: Track) {
        // 幂等提示按 Room 现有行区分（enqueue 返回 void——终态/在飞不重复报「已加入」）
        val state = downloadStates.value[track.id]
        when (state) {
            DownloadStates.COMPLETED -> notify("已下载")
            DownloadStates.QUEUED, DownloadStates.RUNNING, DownloadStates.PAUSED ->
                notify("已在下载队列中")
            else -> {
                downloads.enqueue(track, queueState.value.source?.id)
                notify("已加入下载队列")
            }
        }
    }

    private fun notify(message: String) {
        _notice.trySend(message)
    }

    private fun launch(block: suspend () -> Unit) {
        viewModelScope.launch { block() }
    }
}
