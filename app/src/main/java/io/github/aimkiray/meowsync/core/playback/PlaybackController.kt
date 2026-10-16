package io.github.aimkiray.meowsync.core.playback

import android.content.ComponentName
import android.content.Context
import android.os.Looper
import android.util.Log
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import io.github.aimkiray.meowsync.core.data.SettingsRepository
import io.github.aimkiray.meowsync.core.model.Track
import com.google.common.util.concurrent.ListenableFuture
import java.util.concurrent.Executor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * §8.3 UI 侧门面：`MediaController` 异步接入（进程内直连 `MeowSyncPlaybackService`）+
 * `QueueManager` 透传。命令统一走 QueueManager（唯一事实源），`playback` 由
 * controller 500ms 轮询刷新（进度条/歌词行高亮数据源）。
 *
 * P2 修复：controller future 改可重建缓存（`by lazy` 一次性引用=死链原案）——
 * 连接失败/断连即作废，下条命令重建重试；`awaitController` 加超时上界；
 * init 不再首败即弃坑，按指数退避重连直至成功。
 *
 * T6c：commonMain `expect class PlaybackController` 的 Android actual——
 * 类名/构造/成员面逐字保留（DI/ViewModel/测试引用零改），expect 只声明
 * commonMain 用到的子集，其余成员（play/seekToPosition/playAtQueueId/
 * skipByOffset 等）继续按平台类常规可用。
 */
actual class PlaybackController(
    private val context: Context,
    private val queueManager: QueueManager,
    private val settings: SettingsRepository,
    private val prefetcher: StreamPrefetcher,
    private val scope: CoroutineScope,
) {

    // future 缓存走 futureLock：obtainFuture 可被任意线程命令路径 +
    // DIRECT_EXECUTOR 回调并发触达（listener 完成回调内联在投递线程）
    private val futureLock = Any()

    @Volatile
    private var controllerFuture: ListenableFuture<MediaController>? = null

    /** 已握手的 controller 断连置位——轮询环以此退入外层重连 */
    @Volatile
    private var controllerLost = false

    /** 500ms 轮询心跳——只喂位置/缓冲位（事件源无位置心跳），其余字段由事件镜像供 */
    private val _poll = MutableStateFlow(PlaybackUiState.IDLE)

    /**
     * P3 双源合一：意图/状态/错误取 `queueManager.playback` 事件镜像（即沿——
     * 播放键图标与缓冲态零轮询延迟）；`positionMs`/`bufferedMs` 取 [_poll]
     * 500ms 心跳（QM 事件流无位置心跳，纯事件源会把进度条钉死在最近事件位）。
     * durationMs 走事件源（timeline 变更即刷新，比轮询更即时）。
     */
    actual val playback: StateFlow<PlaybackUiState> =
        combine(queueManager.playback, _poll) { e, p ->
            e.copy(positionMs = p.positionMs, bufferedMs = p.bufferedMs)
        }.stateIn(scope, SharingStarted.Eagerly, PlaybackUiState.IDLE)

    actual val queueState: StateFlow<QueueState> = queueManager.queueState

    init {
        // P2：QueueManager 未挂接期命令的拉起钩——buildAsync 本身即触发 service
        // 启动（onCreate→attachPlayer 回放意图）；幂等，已活缓存直接返回
        queueManager.playerActivator = { ensureController() }

        scope.launch(Dispatchers.Main) {
            var backoffMs = RECONNECT_INITIAL_MS
            while (isActive) {
                // 断连态门槛：无队列且无播放意图——主动停的 service 不复活
                //（划卡 stopSelf→onDestroy→断连→立刻 buildAsync = 僵尸 service），
                // 停此挂起等下一次命令点火（playerActivator 拉起链路与镜像翻转
                // 同帧落定即醒）。首连 controllerLost=false 不拦——冷启 attach
                // + 快照恢复照常。
                if (controllerLost && !playbackDemanded()) {
                    awaitPlaybackDemand()
                    continue
                }
                val controller = awaitControllerSafely()
                if (controller == null) {
                    // 失败/超时：退避重连——首败不再永久弃掉预热与轮询
                    delay(backoffMs)
                    backoffMs = (backoffMs * 2).coerceAtMost(RECONNECT_MAX_MS)
                    continue
                }
                backoffMs = RECONNECT_INITIAL_MS
                // §3.2 service 已起、queueState 已有内容——启动邻曲首字节预热（幂等，
                // 后续重复调用无副作用）
                prefetcher.start()
                // 断连置位即退内环，回外层重建（buildAsync → 重连 service）
                while (isActive && !controllerLost) {
                    val ok = runCatching {
                        _poll.value = _poll.value.copy(
                            positionMs = controller.currentPosition.coerceAtLeast(0),
                            bufferedMs = controller.bufferedPosition.coerceAtLeast(0),
                        )
                    }.isSuccess
                    if (!ok) {
                        // 读取即挂（已释放/半死 controller——断连回调可能
                        // 迟到）：同一性作废 + 释放，出内环走外层断连处置
                        invalidateIfCurrent(controller)
                        releaseController(controller)
                        break
                    }
                    delay(POSITION_POLL_MS)
                }
                if (controllerLost) {
                    // 断连→重建与 connect 失败共用同一退避序列——service 连环
                    // 崩溃时热循环被退避节流
                    delay(backoffMs)
                    backoffMs = (backoffMs * 2).coerceAtMost(RECONNECT_MAX_MS)
                }
            }
        }
    }

    /** 断连重建门槛口径：队列非空或播放意图存活才值得复活 service 连接 */
    private fun playbackDemanded(): Boolean =
        queueManager.queueState.value.items.isNotEmpty() ||
            queueManager.playback.value.playingIntent

    /**
     * 挂起至播放需求出现（StateFlow 初值即沿——需求已在即刻返回）；
     * 需求源 = 命令记账落镜像（queueState.items / playback.playingIntent）。
     */
    private suspend fun awaitPlaybackDemand() {
        combine(queueManager.queueState, queueManager.playback) { q, p ->
            q.items.isNotEmpty() || p.playingIntent
        }.first { it }
    }

    /**
     * P2：确保 controller/service 拉起——每条命令路径先行调用（非挂起，
     * buildAsync 即刻触发 bind），QueueManager 命令记账同步落定；service
     * 就绪后 attachPlayer 回放意图，命令不真空丢弃。
     */
    private fun ensureController() {
        // buildAsync 须主 looper——QueueManager 拉起钩可被任意线程触发
        //（activator 同步回打命令线程），非主线程派回 Main 再建连
        if (Looper.myLooper() == Looper.getMainLooper()) {
            runCatching { obtainFuture() }
                .onFailure { Log.w(TAG, "MediaController build failed", it) }
        } else {
            scope.launch(Dispatchers.Main) {
                runCatching { obtainFuture() }
                    .onFailure { Log.w(TAG, "MediaController build failed", it) }
            }
        }
    }

    /**
     * `buildAsync` 接缝——androidUnitTest 注入假 future（即败/挂起），免起真
     * service 即可钉死重建/超时/拉起回归；生产路径仍走默认 `MediaController` 建连。
     */
    @Volatile
    internal var futureFactory: () -> ListenableFuture<MediaController> = {
        MediaController.Builder(
            context,
            SessionToken(
                context,
                ComponentName(context, MeowSyncPlaybackService::class.java),
            ),
        )
            // media3 1.8.0：MediaController.Listener 只能在 Builder 期注册——
            // controller.addListener 仅收 Player.Listener，无断连语义
            .setListener(disconnectListener)
            .buildAsync()
    }

    /** 可重建 future：缓存已败（done 且 get 抛/取消）即弃，重建触发 service 连接 */
    private fun obtainFuture(): ListenableFuture<MediaController> {
        synchronized(futureLock) {
            val cached = controllerFuture
            if (cached != null && !futureFailed(cached)) return cached
            val future = futureFactory()
            future.addListener(
                {
                    // DIRECT_EXECUTOR：完成回调内联执行——失败即作废缓存，
                    // 下条命令自然重建；成功则挂断连监听
                    runCatching { future.get() }
                        .onSuccess {
                            controllerLost = false
                        }
                        .onFailure {
                            synchronized(futureLock) {
                                if (controllerFuture === future) controllerFuture = null
                            }
                        }
                },
                DIRECT_EXECUTOR,
            )
            controllerFuture = future
            return future
        }
    }

    private fun futureFailed(f: ListenableFuture<MediaController>): Boolean {
        if (!f.isDone) return false
        if (f.isCancelled) return true
        return runCatching { f.get() }.isFailure   // done 后 get 立即返回，不阻塞
    }

    /**
     * 断连回调（Builder 期注册）。`internal`：单测直调本回调钉「release 旧
     * controller / 同一性保护 / 断连门槛」回归。
     */
    internal val disconnectListener = object : MediaController.Listener {
        override fun onDisconnected(controller: MediaController) {
            // service 被杀/会话结束——作废缓存，轮询环退回外层重连
            invalidateIfCurrent(controller)
            // 断连 controller 即刻 release——binder 不滞留（release 幂等，
            // 旧例迟调亦安全）
            releaseController(controller)
        }
    }

    /**
     * 同一性作废（与 obtainFuture 失败路径 === 同口径）：仅当 [controller]
     * 即当前缓存 future 的产物才清缓存 + 置位 controllerLost——旧
     * controller 迟到的断连回调不得作废新 future。
     */
    private fun invalidateIfCurrent(controller: MediaController) {
        synchronized(futureLock) {
            val cached = controllerFuture
            val isCurrent = cached != null && cached.isDone && !cached.isCancelled &&
                runCatching { cached.get() }.getOrNull() === controller
            if (isCurrent) {
                controllerFuture = null
                controllerLost = true
            }
        }
    }

    private fun releaseController(controller: MediaController) {
        runCatching { controllerReleaser(controller) }
    }

    /** `release()` 接缝——androidUnitTest 注入记录面钉释放时机（默认实参=真 release） */
    @Volatile
    internal var controllerReleaser: (MediaController) -> Unit = { it.release() }

    /**
     * 超时上界内等握手——挂起 future 至多等 [PENDING_TIMEOUT_SLICES] 个
     * [CONTROLLER_TIMEOUT_MS] 切片（≈30s）：每片超时空引用（未完成的 future
     * 保留，落地后缓存仍可用），末片耗尽即 `cancel()` + 缓存同一性作废
     *（obtainFuture 完成监听器的失败清理同口径），重连环/下条命令得以
     * 重建——不死等同一 future。future 失败抛原异常；取消（本类作废
     * 动作/外部取消）落 null 交外层退避而非抛 CE 到调用方。
     */
    private suspend fun awaitController(): MediaController? {
        val future = obtainFuture()
        repeat(PENDING_TIMEOUT_SLICES) {
            val controller = withTimeoutOrNull(CONTROLLER_TIMEOUT_MS) {
                suspendCancellableCoroutine<MediaController?> { cont ->
                    future.addListener(
                        {
                            runCatching { future.get() }
                                .onSuccess { cont.resume(it) }
                                .onFailure {
                                    if (future.isCancelled) cont.resume(null)
                                    else cont.resumeWithException(it)
                                }
                        },
                        DIRECT_EXECUTOR,
                    )
                }
            }
            if (controller != null) return controller
            // 已落地但未 yield 成功（取消/竞态）——交外层处置，不再续切片
            if (future.isDone) return null
        }
        // 挂起 future 末片耗尽：作废——重连环下轮重建不再死等同一 future
        future.cancel(false)
        synchronized(futureLock) {
            if (controllerFuture === future) controllerFuture = null
        }
        return null
    }

    private suspend fun awaitControllerSafely(): MediaController? =
        runCatching { awaitController() }
            .onFailure { Log.w(TAG, "MediaController connect failed", it) }
            .getOrNull()

    /** 队列命令前先保证服务已拉起（MediaController 连接 → service onCreate → attachPlayer） */
    actual suspend fun playQueue(
        items: List<Track>,
        startIndex: Int,
        source: QueueSource,
        order: PlaybackOrder,
    ) {
        // 意图记账先于连接等待：`queueManager.playQueue` 内部对 player==null
        // 走 requestPlayer→playerActivator 拉起（buildAsync→service onCreate→
        // attachPlayer 回放本记账意图）——超时/失败不再真空丢命令
        queueManager.playQueue(tracks = items, startIndex = startIndex, source = source, order = order)
        // 连接结果仍显面：超时/失败抛显式异常——runCatching 调用点（列表页
        // snackbar）可 notice；意图已落定，服务后至亦能回放
        awaitController()
            ?: throw IllegalStateException("MediaController connect timed out")
    }

    suspend fun play() {
        ensureController()
        queueManager.play()
    }

    suspend fun pause() {
        ensureController()
        queueManager.pause()
    }

    actual suspend fun togglePlayPause() {
        ensureController()
        queueManager.togglePlayPause()
    }

    actual suspend fun seekTo(positionMs: Long) {
        ensureController()
        queueManager.seekTo(positionMs)
    }

    suspend fun seekToPosition(index: Int) {
        ensureController()
        queueManager.playAt(index)
    }

    /** 按 `queueId` 跳播（§9.3 QueueScreen 行点击）：落点在 QueueManager 锁内解析，防下标漂移 */
    suspend fun playAtQueueId(queueId: Long) {
        ensureController()
        queueManager.playAtQueueId(queueId)
    }

    actual suspend fun next() {
        ensureController()
        queueManager.skipToNext()
    }

    actual suspend fun previous() {
        ensureController()
        queueManager.skipToPrevious()
    }

    suspend fun skipByOffset(offset: Int) {
        ensureController()
        queueManager.skipByOffset(offset)
    }

    actual suspend fun toggleLoop() {
        ensureController()
        queueManager.toggleLoopMode()
    }

    actual suspend fun toggleShuffle() {
        ensureController()
        queueManager.togglePlaybackOrder()
    }

    /** §8.2 倍速：生效于当前播放器 + 持久化 DataStore */
    actual suspend fun setSpeed(speed: Float) {
        queueManager.setSpeed(speed)
        settings.setPlaybackSpeed(speed)
    }

    /** 清错误出口：QueueManager 源（合一流的 error 字段由其镜像供——单清源即够） */
    actual fun clearError() {
        queueManager.clearPlaybackError()
    }

    companion object {
        const val POSITION_POLL_MS = 500L
        const val CONTROLLER_TIMEOUT_MS = 10_000L

        /** pending future 的 10s 切片数——≈30s 总上界后 cancel+作废允许重建 */
        const val PENDING_TIMEOUT_SLICES = 3
        const val RECONNECT_INITIAL_MS = 1_000L
        const val RECONNECT_MAX_MS = 15_000L
        private const val TAG = "PlaybackController"
        private val DIRECT_EXECUTOR = Executor { it.run() }
    }
}
