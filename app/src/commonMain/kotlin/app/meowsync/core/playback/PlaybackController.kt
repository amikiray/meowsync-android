package app.meowsync.core.playback

import app.meowsync.core.model.Track
import kotlinx.coroutines.flow.StateFlow

/**
 * §8.3 UI 侧门面（T6c KMP 化）：`MediaController` 异步接入（进程内直连
 * `MeowSyncPlaybackService`）+ `QueueManager` 透传。命令统一走 QueueManager
 *（唯一事实源），`playback` 由 controller 500ms 轮询刷新（进度条/歌词行
 * 高亮数据源）。
 *
 * expect class 只声明 commonMain（feature 各 ViewModel / AppScaffold）用到的
 * 成员；androidMain `actual class` 即全量实现（含其余平台成员——play/
 * seekToPosition/playAtQueueId/skipByOffset 等）；iosMain actual 同为真实现
 *（W2a：`IosQueuePlayer` 500ms 轮询喂 `playback` + 命令经 `Dispatchers.Main`
 * 委派 QueueManager——与 android 逐字同构，`host.attachPlayer` 幂等拉起代
 * MediaController 连接 service 的语义，见 iosMain actual KDoc）。
 */
expect class PlaybackController {
    /** 播放态 500ms 轮询流（进度条/歌词行高亮共用，§8.3） */
    val playback: StateFlow<PlaybackUiState>

    /** 队列唯一事实源（§9.1，透传 QueueManager.queueState） */
    val queueState: StateFlow<QueueState>

    /** 队列命令前先保证服务已拉起（MediaController 连接 → service onCreate → attachPlayer） */
    suspend fun playQueue(
        items: List<Track>,
        startIndex: Int = 0,
        source: QueueSource,
        order: PlaybackOrder = PlaybackOrder.LINEAR,
    )

    suspend fun togglePlayPause()
    suspend fun next()
    suspend fun previous()
    suspend fun seekTo(positionMs: Long)
    suspend fun toggleLoop()
    suspend fun toggleShuffle()

    /** §8.2 倍速：生效于当前播放器 + 持久化 DataStore */
    suspend fun setSpeed(speed: Float)

    /** §8.8 清错误出口（AppScaffold 全局 snackbar 消费后双清源） */
    fun clearError()
}
