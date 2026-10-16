package io.github.aimkiray.meowsync.core.playback

import io.github.aimkiray.meowsync.core.data.SettingsRepository
import io.github.aimkiray.meowsync.core.model.Track
import io.github.aimkiray.meowsync.core.util.platformLogWarn
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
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

    /** 500ms 轮询心跳——只喂位置/缓冲位（事件源无位置心跳），其余字段由事件镜像供 */
    private val _poll = MutableStateFlow(PlaybackUiState.IDLE)

    /**
     * P3 双源合一（与 android actual 同构）：意图/状态/错误取
     * `queueManager.playback` 事件镜像（即沿——图标与缓冲态零轮询延迟）；
     * `positionMs`/`bufferedMs` 取 [_poll] 500ms 心跳。
     */
    actual val playback: StateFlow<PlaybackUiState> =
        combine(queueManager.playback, _poll) { e, p ->
            e.copy(positionMs = p.positionMs, bufferedMs = p.bufferedMs)
        }.stateIn(scope, SharingStarted.Eagerly, PlaybackUiState.IDLE)

    actual val queueState: StateFlow<QueueState> = queueManager.queueState

    init {
        // P2：QueueManager 未挂接期命令的拉起钩——attach 须主线程而拉起钩同步
        // 触发于命令线程，派主线程执行（幂等；命令记账已落，attach 后回放；
        // 容错由 ensurePlayerAttached 内部 runCatching 收口，QM 调用点另有
        // runCatching 兜底）
        queueManager.playerActivator = {
            scope.launch(Dispatchers.Main) { ensurePlayerAttached() }
        }

        // 等价 android `awaitController()` 的 service 拉起语义：attach（幂等）
        // → 邻曲首字节预热（幂等）→ 500ms 轮询喂 playback 流
        scope.launch(Dispatchers.Main) {
            ensurePlayerAttached()
            prefetcher.start()
            while (isActive) {
                _poll.value = _poll.value.copy(
                    positionMs = player.positionMs.coerceAtLeast(0),
                    bufferedMs = player.bufferedPositionMs.coerceAtLeast(0),
                )
                delay(POSITION_POLL_MS)
            }
        }
    }

    /**
     * `awaitController` 的 iOS 等价：`host.attachPlayer` 幂等拉起（重复 attach
     * 由 `host.player` 同例判定短路——QueueManager.attachPlayer 重放队列会
     * 打断在播，不可裸重入；host 生命周期钩子另有 teardown 场景时再 attach）。
     *
     * 容错口径对齐 android `ensureController`（buildAsync 失败 Log.w 后照常
     * 返回——命令记账已落 QueueManager，服务后至回放）：attach 挂接链任一
     * 步抛错只留日志，`host.player` 保持 null，下条命令自然重试——不穿出
     * 打断调用方的命令语义，也不留半装登记面（attachPlayer 内部收尾才登记）。
     */
    private fun ensurePlayerAttached() {
        if (host.player === player) return
        runCatching { host.attachPlayer(player) }
            .onFailure { platformLogWarn(TAG, "attachPlayer 拉起失败", it) }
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

    // P2：每条命令先行 ensurePlayerAttached（幂等短路）——等价 android
    // ensureController，detach 期命令不再静默落空（attach 回放记账意图）
    suspend fun play() = onPlayerThread { ensurePlayerAttached(); queueManager.play() }
    suspend fun pause() = onPlayerThread { ensurePlayerAttached(); queueManager.pause() }
    actual suspend fun togglePlayPause() = onPlayerThread {
        ensurePlayerAttached()
        queueManager.togglePlayPause()
    }
    actual suspend fun seekTo(positionMs: Long) = onPlayerThread {
        ensurePlayerAttached()
        queueManager.seekTo(positionMs)
    }
    suspend fun seekToPosition(index: Int) = onPlayerThread {
        ensurePlayerAttached()
        queueManager.playAt(index)
    }

    /** 按 `queueId` 跳播（§9.3 QueueScreen 行点击）：落点在 QueueManager 锁内解析，防下标漂移 */
    suspend fun playAtQueueId(queueId: Long) = onPlayerThread {
        ensurePlayerAttached()
        queueManager.playAtQueueId(queueId)
    }
    actual suspend fun next() = onPlayerThread {
        ensurePlayerAttached()
        queueManager.skipToNext()
    }
    actual suspend fun previous() = onPlayerThread {
        ensurePlayerAttached()
        queueManager.skipToPrevious()
    }
    suspend fun skipByOffset(offset: Int) = onPlayerThread {
        ensurePlayerAttached()
        queueManager.skipByOffset(offset)
    }
    actual suspend fun toggleLoop() = onPlayerThread {
        ensurePlayerAttached()
        queueManager.toggleLoopMode()
    }
    actual suspend fun toggleShuffle() = onPlayerThread {
        ensurePlayerAttached()
        queueManager.togglePlaybackOrder()
    }

    /** §8.2 倍速：生效于当前播放器 + 持久化（SettingsRepository 为 common 实现，双端同语义） */
    actual suspend fun setSpeed(speed: Float) {
        onPlayerThread { queueManager.setSpeed(speed) }
        settings.setPlaybackSpeed(speed)
    }

    /** 清错误出口：QueueManager 源（合一流的 error 由其镜像供——单清源即够） */
    actual fun clearError() {
        if (NSThread.isMainThread) {
            queueManager.clearPlaybackError()
        } else {
            // 非挂起 actual 无法挂起换线程——后台调用点派回主线程执行
            scope.launch(Dispatchers.Main) { queueManager.clearPlaybackError() }
        }
    }

    companion object {
        const val POSITION_POLL_MS = 500L
        private const val TAG = "IosPlaybackController"
    }
}
