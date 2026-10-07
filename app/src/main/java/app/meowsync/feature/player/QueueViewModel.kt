package app.meowsync.feature.player

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.meowsync.core.download.TrackDownloadManager
import app.meowsync.core.model.Track
import app.meowsync.core.network.ServerUrlStore
import app.meowsync.core.playback.QueueManager
import app.meowsync.core.playback.QueueState
import app.meowsync.core.util.coverUrl
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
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

    private val _notice = MutableStateFlow<String?>(null)
    val notice: StateFlow<String?> = _notice.asStateFlow()

    fun coverUrl(track: Track, sizePx: Int = 96): String? =
        track.coverUrl(serverUrlStore.currentHttpUrl(), sizePx)

    /** 点击行跳播（§9.3 `playAt` 单一索引空间——直接传 items 下标） */
    fun playAt(index: Int) = launch {
        runCatching { queueManager.playAt(index) }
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

    /** §9.4 左滑删：允许移除非当前项；删当前项 → ExoPlayer 自动接下一项 */
    fun remove(index: Int) = launch {
        runCatching { queueManager.removeQueueItem(index) }
            .onFailure { notify("移除失败：${it.message ?: ""}".trim()) }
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
        downloads.enqueue(track, queueState.value.source?.id)
        notify("已加入下载队列")
    }

    fun clearNotice() {
        _notice.value = null
    }

    private fun notify(message: String) {
        _notice.value = message
    }

    private fun launch(block: suspend () -> Unit) {
        viewModelScope.launch { block() }
    }
}
