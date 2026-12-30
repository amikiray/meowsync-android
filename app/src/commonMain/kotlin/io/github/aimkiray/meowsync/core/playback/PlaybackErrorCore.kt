package io.github.aimkiray.meowsync.core.playback

import io.github.aimkiray.meowsync.core.network.SessionManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * §8.8 播放错误面的**动作执行核**——android `PlaybackErrorHandler` 与 iOS
 * `IosPlaybackErrorMapper` 的公共骨架（P1 上提，原两端近逐字的四臂分发 +
 * 瞬时退避链合并为单源；`PrefetcherCore` 同范式——分类语义表本体已在
 * `PlaybackErrorPolicy` 的 `classifyPlaybackError`，本核只做动作执行）。
 *
 * 单源化内容（原两端逐字段）：
 * - `retryTracker`（`TransientRetryTracker` 预算簿记）/`retryJob`（在途退避）；
 * - `cancelInFlightRetry`——新错误到达即最新裁决/换项作废在途退避
 *  （android `onMediaItemTransition→retryJob.cancel()`、iOS queueId 边沿检出
 *   同口径收口）；
 * - 四臂分发（`dispatchSkipNext`/`dispatchSessionExpired`/`dispatchLogOnly`/
 *   [handleTransientError]）——两臂提示串「连续播放失败，已停止」「请求太
 *   频繁，稍后自动重试」「网络中断，稍后自动重试」逐字保留。
 *
 * 平台缝：仅 [launchOnPlayerThread]——协程落播放器应用线程（两端同为
 * `Dispatchers.Main.immediate`；`QueueManager`→`QueuePlayer` 调用有应用
 * 线程约束，而注入的 app scope 是后台 dispatcher）。平台壳全留归因段：
 * android media3 `PlaybackException` cause 链解构/`errorCode`→io* 桶映射；
 * iOS NSError/errorLog/解析链 Throwable 归因（`classifyIosPlaybackError`）。
 */
open class PlaybackErrorCore(
    protected val queueManager: QueueManager,
    private val sessionManager: SessionManager,
    protected val scope: CoroutineScope,
) {

    /**
     * 瞬时错误重试预算簿记（common `TransientRetryTracker`——两端同型同口径）。
     * `internal var` 供测试注入假时钟验证隔窗复位语义。
     */
    internal var retryTracker = TransientRetryTracker()

    /** 在途退避任务——新错误/换项即取消（退避序列随每个错误事件重算） */
    private var retryJob: Job? = null

    /**
     * 作废在途退避——新错误到达即最新裁决（任何错误事件都重算序列）；
     * 换项调用（android `onMediaItemTransition` / iOS queueId 边沿检出）
     * 防陈旧重试反夺新项（预算键控 `queueId` 同步复位）。
     */
    protected fun cancelInFlightRetry() {
        retryJob?.cancel()
        retryJob = null
    }

    /** Called when playback service/player detaches so ApplicationScope retry timers cannot resurrect a stopped service. */
    internal fun reset() {
        cancelInFlightRetry()
        retryTracker.reset()
    }

    /**
     * 播放器应用线程收口——两端同为 `scope.launch(Dispatchers.Main.immediate)`
     *（`QueueManager`→`QueuePlayer` 调用有主线程约束；AVPlayer/media3 回调
     * 线程不保证主线程）。`protected open`：测试可覆写换虚拟调度器钉退避
     * 时序（生产壳不覆写）。
     */
    protected open fun launchOnPlayerThread(block: suspend () -> Unit): Job =
        scope.launch(Dispatchers.Main.immediate) { block() }

    /** SKIP_NEXT 臂：标 failedReason 跳下一首；≥3 连失败 QM 停播返 false → 提示兜底 */
    protected fun dispatchSkipNext(reason: String) {
        retryTracker.reset()
        launchOnPlayerThread {
            // ≥3 连失败由 QueueManager 停播并返回 false → 提示兜底
            val skipped = queueManager.noteFailureAndSkip(reason)
            if (!skipped) queueManager.reportPlaybackError("连续播放失败，已停止")
        }
    }

    /** SESSION_EXPIRED 臂：会话失效（401 + x-ms-auth / iOS 终链 host 判据）→ 重登录面 */
    protected fun dispatchSessionExpired() {
        retryTracker.reset()
        launchOnPlayerThread {
            sessionManager.onSessionExpired()
        }
    }

    /** LOG_ONLY 臂：其他错误记录+toast 出口，同时收口播放意图避免播放器滞留 IDLE+playWhenReady=true */
    protected fun dispatchLogOnly(message: String) {
        retryTracker.reset()
        queueManager.reportPlaybackError(message)
        launchOnPlayerThread {
            queueManager.pause()
        }
    }

    /**
     * 瞬时错误分级重试：预算内 → 退避后 `retryCurrent` 重激活当前项（不跳格、
     * 不占 `consecutiveFailures`）；预算耗尽/无当前项 → 收口既有失败跳曲链
     *（与 SKIP_NEXT 同路径，只走一次不重复跳两格）。退避挂起 `delay` 协作
     * 取消——scope 取消/新错误/换项到达都自然落空，不吞 CancellationException。
     */
    protected fun handleTransientError(
        reason: String,
        retryAfterMs: Long?,
        isRateLimited: Boolean,
    ) {
        val queueId = queueManager.queueState.value.current?.queueId
        val attempt = retryTracker.note(queueId)
        if (queueId == null || attempt > TRANSIENT_RETRY_MAX_ATTEMPTS) {
            dispatchSkipNext(reason)
            return
        }
        val delayMs = transientRetryDelayMs(attempt, retryAfterMs)
        queueManager.reportPlaybackError(
            if (isRateLimited) "请求太频繁，稍后自动重试" else "网络中断，稍后自动重试",
        )
        retryJob = launchOnPlayerThread {
            delay(delayMs)
            if (queueManager.queueState.value.current?.queueId == queueId) {
                queueManager.retryCurrent()
            }
        }
    }
}
