package app.meowsync.core.playback

import android.content.ComponentName
import android.content.Context
import android.util.Log
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import app.meowsync.core.data.SettingsRepository
import app.meowsync.core.model.Track
import java.util.concurrent.Executor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * §8.3 UI 侧门面：`MediaController` 异步接入（进程内直连 `MeowSyncPlaybackService`）+
 * `QueueManager` 透传。命令统一走 QueueManager（唯一事实源），`playback` 由
 * controller 500ms 轮询刷新（进度条/歌词行高亮数据源）。
 *
 * T6c：commonMain `expect class PlaybackController` 的 Android actual——
 * 类名/构造/成员面逐字保留（DI/ViewModel/测试引用零改），expect 只声明
 * commonMain 用到的子集，其余成员（play/seekToPosition/playAtQueueId/
 * skipByOffset/clearError 等）继续按平台类常规可用。
 */
actual class PlaybackController(
    private val context: Context,
    private val queueManager: QueueManager,
    private val settings: SettingsRepository,
    private val prefetcher: StreamPrefetcher,
    private val scope: CoroutineScope,
) {

    private val controllerFuture by lazy {
        MediaController.Builder(
            context,
            SessionToken(context, ComponentName(context, MeowSyncPlaybackService::class.java)),
        ).buildAsync()
    }

    private val _playback = MutableStateFlow(PlaybackUiState.IDLE)
    actual val playback: StateFlow<PlaybackUiState> = _playback.asStateFlow()

    actual val queueState: StateFlow<QueueState> = queueManager.queueState

    init {
        // 接入即触发 service 启动（attachPlayer + 快照恢复），保证 miniplayer「上次队列」态
        scope.launch(Dispatchers.Main) {
            val controller = runCatching { awaitController() }
                // S3-6：连接失败不再静默——预热与进度轮询都不会启动，须留痕
                .onFailure { Log.w(TAG, "MediaController connect failed; prefetch & polling off", it) }
                .getOrNull() ?: return@launch
            // §3.2 service 已起、queueState 已有内容——启动邻曲首字节预热（幂等，
            // 后续重复调用无副作用）
            prefetcher.start()
            while (isActive) {
                val q = queueManager.playback.value
                _playback.value = PlaybackUiState(
                    isPlaying = controller.isPlaying,
                    playWhenReady = controller.playWhenReady,
                    playbackState = controller.playbackState,
                    positionMs = controller.currentPosition.coerceAtLeast(0),
                    durationMs = controller.duration.coerceAtLeast(0),
                    bufferedMs = controller.bufferedPosition.coerceAtLeast(0),
                    speed = controller.playbackParameters.speed,
                    error = q.error,
                )
                delay(POSITION_POLL_MS)
            }
        }
    }

    private suspend fun awaitController(): MediaController = suspendCancellableCoroutine { cont ->
        controllerFuture.addListener(
            {
                runCatching { controllerFuture.get() }
                    .onSuccess { cont.resume(it) }
                    .onFailure { cont.resumeWithException(it) }
            },
            DIRECT_EXECUTOR,
        )
    }

    /** 队列命令前先保证服务已拉起（MediaController 连接 → service onCreate → attachPlayer） */
    actual suspend fun playQueue(
        items: List<Track>,
        startIndex: Int,
        source: QueueSource,
        order: PlaybackOrder,
    ) {
        awaitController()
        queueManager.playQueue(tracks = items, startIndex = startIndex, source = source, order = order)
    }

    suspend fun play() { queueManager.play() }
    suspend fun pause() { queueManager.pause() }
    actual suspend fun togglePlayPause() { queueManager.togglePlayPause() }
    actual suspend fun seekTo(positionMs: Long) { queueManager.seekTo(positionMs) }
    suspend fun seekToPosition(index: Int) { queueManager.playAt(index) }

    /** 按 `queueId` 跳播（§9.3 QueueScreen 行点击）：落点在 QueueManager 锁内解析，防下标漂移 */
    suspend fun playAtQueueId(queueId: Long) { queueManager.playAtQueueId(queueId) }
    actual suspend fun next() { queueManager.skipToNext() }
    actual suspend fun previous() { queueManager.skipToPrevious() }
    suspend fun skipByOffset(offset: Int) { queueManager.skipByOffset(offset) }
    actual suspend fun toggleLoop() { queueManager.toggleLoopMode() }
    actual suspend fun toggleShuffle() { queueManager.togglePlaybackOrder() }

    /** §8.2 倍速：生效于当前播放器 + 持久化 DataStore */
    actual suspend fun setSpeed(speed: Float) {
        queueManager.setSpeed(speed)
        settings.setPlaybackSpeed(speed)
    }

    /** 清错误出口：QueueManager 源 + 本地镜像双清（500ms 轮询间隙内不残留旧错） */
    fun clearError() {
        queueManager.clearPlaybackError()
        if (_playback.value.error != null) _playback.value = _playback.value.copy(error = null)
    }

    companion object {
        const val POSITION_POLL_MS = 500L
        private const val TAG = "PlaybackController"
        private val DIRECT_EXECUTOR = Executor { it.run() }
    }
}
