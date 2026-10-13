package app.meowsync.core.playback

import app.meowsync.core.data.SettingsRepository
import app.meowsync.core.model.Track
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import platform.Foundation.NSThread

/**
 * §8.3 UI 侧门面（iOS actual，W2a 真实现）——Android 对照物是
 * `MediaController` 异步接入 `MeowSyncPlaybackService`；iOS 无 IPC/服务边界，
 * 「拉起服务」语义退化为 `IosPlaybackHost.attachPlayer(IosQueuePlayer)`
 * 幂等调用（激活 AVAudioSession + 锁屏桥 + 快照恢复）。
 *
 * 命令统一走 `QueueManager`（唯一事实源）；`playback` 由本类 500ms 轮询
 * `IosQueuePlayer` 刷新（进度条/歌词行高亮数据源），`queueState` 透传
 * `queueManager.queueState`——与 android actual 逐字同构。
 *
 * 线程约定：`QueuePlayer` 属性读与 `host.attachPlayer` 须主线程——轮询/
 * attach 均显式 `Dispatchers.Main`（注入 [scope] 为 app 级 Default，
 * 与 android 同口径）。
 */
actual class PlaybackController(
    private val queueManager: QueueManager,
    private val settings: SettingsRepository,
    private val prefetcher: StreamPrefetcher,
    private val scope: CoroutineScope,
    private val player: IosQueuePlayer,
    private val host: IosPlaybackHost,
) {

    private val _playback = MutableStateFlow(PlaybackUiState.IDLE)
    actual val playback: StateFlow<PlaybackUiState> = _playback.asStateFlow()

    actual val queueState: StateFlow<QueueState> = queueManager.queueState

    init {
        // 等价 android `awaitController()` 的 service 拉起语义：attach（幂等）
        // → 邻曲首字节预热（幂等）→ 500ms 轮询喂 playback 流
        scope.launch(Dispatchers.Main) {
            ensurePlayerAttached()
            prefetcher.start()
            while (isActive) {
                val q = queueManager.playback.value
                _playback.value = PlaybackUiState(
                    isPlaying = player.isPlaying,
                    playWhenReady = player.playWhenReady,
                    playbackState = player.playbackState,
                    positionMs = player.positionMs.coerceAtLeast(0),
                    durationMs = player.durationMs.coerceAtLeast(0),
                    bufferedMs = player.bufferedPositionMs.coerceAtLeast(0),
                    speed = player.speed,
                    error = q.error,
                )
                delay(POSITION_POLL_MS)
            }
        }
    }

    /**
     * `awaitController` 的 iOS 等价：`host.attachPlayer` 幂等拉起（重复 attach
     * 由 `host.player` 同例判定短路——QueueManager.attachPlayer 重放队列会
     * 打断在播，不可裸重入；host 生命周期钩子另有 teardown 场景时再 attach）。
     */
    private fun ensurePlayerAttached() {
        if (host.player !== player) host.attachPlayer(player)
    }

    /**
     * `QueuePlayer`/QueueManager 非挂起面与 `host.attachPlayer` 皆要求主线程
     * （QueuePlayer.kt:13；android 侧靠 ViewModel 主线程调用点隐式满足，
     * ExoPlayer 内部再做 looper 校验）。iOS `AVPlayer`/`IosQueuePlayer` 不
     * 自带线程编排——suspend 委托统一显式落 `Dispatchers.Main`，使本类对
     * 任意调用方 dispatcher（含 applicationScope 后台链）都安全。
     */
    private suspend fun <T> onPlayerThread(block: suspend () -> T): T =
        withContext(Dispatchers.Main) { block() }

    /** 队列命令前先保证宿主已 attach（等价 android「连接→service onCreate→attachPlayer」） */
    actual suspend fun playQueue(
        items: List<Track>,
        startIndex: Int,
        source: QueueSource,
        order: PlaybackOrder,
    ) {
        onPlayerThread {
            ensurePlayerAttached()
            queueManager.playQueue(tracks = items, startIndex = startIndex, source = source, order = order)
        }
        prefetcher.start()      // 幂等——队列新立后邻曲预热立即就位
    }

    suspend fun play() = onPlayerThread { queueManager.play() }
    suspend fun pause() = onPlayerThread { queueManager.pause() }
    actual suspend fun togglePlayPause() = onPlayerThread { queueManager.togglePlayPause() }
    actual suspend fun seekTo(positionMs: Long) = onPlayerThread { queueManager.seekTo(positionMs) }
    suspend fun seekToPosition(index: Int) = onPlayerThread { queueManager.playAt(index) }

    /** 按 `queueId` 跳播（§9.3 QueueScreen 行点击）：落点在 QueueManager 锁内解析，防下标漂移 */
    suspend fun playAtQueueId(queueId: Long) = onPlayerThread { queueManager.playAtQueueId(queueId) }
    actual suspend fun next() = onPlayerThread { queueManager.skipToNext() }
    actual suspend fun previous() = onPlayerThread { queueManager.skipToPrevious() }
    suspend fun skipByOffset(offset: Int) = onPlayerThread { queueManager.skipByOffset(offset) }
    actual suspend fun toggleLoop() = onPlayerThread { queueManager.toggleLoopMode() }
    actual suspend fun toggleShuffle() = onPlayerThread { queueManager.togglePlaybackOrder() }

    /** §8.2 倍速：生效于当前播放器 + 持久化（SettingsRepository 为 common 实现，双端同语义） */
    actual suspend fun setSpeed(speed: Float) {
        onPlayerThread { queueManager.setSpeed(speed) }
        settings.setPlaybackSpeed(speed)
    }

    /** 清错误出口：QueueManager 源 + 本地镜像双清（500ms 轮询间隙内不残留旧错） */
    actual fun clearError() {
        if (_playback.value.error != null) _playback.value = _playback.value.copy(error = null)
        if (NSThread.isMainThread) {
            queueManager.clearPlaybackError()
        } else {
            // 非挂起 actual 无法挂起换线程——后台调用点派回主线程执行
            scope.launch(Dispatchers.Main) { queueManager.clearPlaybackError() }
        }
    }

    companion object {
        const val POSITION_POLL_MS = 500L
    }
}
