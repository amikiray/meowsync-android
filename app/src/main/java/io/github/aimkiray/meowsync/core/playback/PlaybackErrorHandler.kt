package io.github.aimkiray.meowsync.core.playback

import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import io.github.aimkiray.meowsync.core.network.ApiException
import io.github.aimkiray.meowsync.core.network.SessionManager
import io.github.aimkiray.meowsync.core.network.parseRetryAfterMs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * §8.8 播放错误处理：`Player.Listener.onPlayerError` 分类 →
 * `SKIP_NEXT`（Unplayable / vault 403·404——终态直跳）/
 * `PAUSE_NETWORK`（IO 网络错、IO_UNSPECIFIED 携带 ApiException 5xx/429 或
 * 超时的**可恢复**故障——退避重试当前项）/
 * `SESSION_EXPIRED`（401 + x-ms-auth）/ `LOG_ONLY`（其他，记录+toast 出口）。
 *
 * **瞬时错误退避链**（429「请求太频繁」/5xx/网络瞬断，非终态）：
 * - 错误到达即最新裁决——作废在途退避，序列经 [TransientRetryTracker]
 *   按当前项 `queueId` 键控重算（换项/隔窗自复位）；
 * - `transientRetryDelayMs`：指数退避 1s/2s/4s（封 `TRANSIENT_RETRY_MAX_ATTEMPTS`
 *   次）；429/503 带 `Retry-After`（`ApiException.retryAfterMs` 或 datasource
 *   `headerFields`）则服从服务端延迟（钳 `RETRY_AFTER_CAP_MS`）；
 * - 落点 `queueManager.retryCurrent()`——`ExoQueuePlayer.play()` 对错误后
 *   IDLE 壳补 `prepare()` 重走 open→resolve（不跳格、不占
 *   `consecutiveFailures`）；
 * - 耗尽仍败 → 收口 `noteFailureAndSkip`（标 failedReason 跳后继；≥3 连
 *   停播提示）——不留「按 play 不重试」的 ERROR 死壳。
 *
 * 分类核心 `classify` 为纯函数（参数已提取，JVM 可测）——§8.8 语义表本体已
 * 上提 common `classifyPlaybackError`（PlaybackErrorPolicy.kt），此处仅做
 * media3 errorCode → io* 语义标记映射与 [ErrorAction] 桥接；media3 异常链
 * 解构在 `onPlayerError`（Android 集成面，assembleDebug/真机验收）。
 *
 * ⚠ 线程约定：`onPlayerError` 在播放器应用线程（主线程）触发；`QueueManager`→
 * `QueuePlayer` 调用有应用-looper 约束，而注入的 ApplicationScope 是 Default——
 * 协程必须显式 `Dispatchers.Main.immediate` 落回主线程。退避挂起经
 * `delay` 协作取消——scope 取消/新错误到达都自然落空，不吞
 * `CancellationException`。
 */
class PlaybackErrorHandler(
    private val queueManager: QueueManager,
    private val sessionManager: SessionManager,
    private val scope: CoroutineScope,
) : Player.Listener {

    /** §8.8 动作出口——与 common [PlaybackErrorAction] 同名同序（classify 桥接映射） */
    enum class ErrorAction { SKIP_NEXT, PAUSE_NETWORK, SESSION_EXPIRED, LOG_ONLY }

    /**
     * 瞬时错误重试预算簿记（common `TransientRetryTracker`——iOS mapper 同型）。
     * `internal var` 供单测注入假时钟验证隔窗复位语义。
     */
    internal var retryTracker = TransientRetryTracker()

    /** 在途退避任务——新错误/换项即取消（退避序列随每个错误事件重算） */
    private var retryJob: Job? = null

    /**
     * 纯分类逻辑（§8.8 表逐行）——委托 common [classifyPlaybackError]；
     * `transientIo`=cause 链含可恢复网络故障标记（见 [isTransientIoCause]）。
     */
    fun classify(
        errorCode: Int,
        unplayableReason: UnplayableReason?,
        httpStatus: Int?,
        authMarked: Boolean,
        transientIo: Boolean = false,
    ): ErrorAction = ErrorAction.valueOf(
        // 桥接约定前提：本枚举与 common `PlaybackErrorAction` 同名同序——
        // 单侧改枚举名/序即抛 IllegalArgumentException（防单侧漂移）
        classifyPlaybackError(
            unplayableReason = unplayableReason,
            httpStatus = httpStatus,
            authMarked = authMarked,
            transientIo = transientIo,
            ioNetworkFailed =
                errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
            ioNetworkTimeout =
                errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
            ioUnspecified = errorCode == PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
        ).name,
    )

    /** 换项即作废在途退避——陈旧重试不得反夺新项（预算键控 `queueId` 同步复位） */
    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
        retryJob?.cancel()
    }

    // headerFields（InvalidResponseCodeException）为 unstable
    @OptIn(UnstableApi::class)
    override fun onPlayerError(error: PlaybackException) {
        val unplayable = error.causeChain().filterIsInstance<UnplayableException>().firstOrNull()
        val httpErr = error.causeChain()
            .filterIsInstance<HttpDataSource.InvalidResponseCodeException>().firstOrNull()
        val apiErr = error.causeChain().filterIsInstance<ApiException>().firstOrNull()
        val authMarked = httpErr?.headerFields?.keys
            ?.any { it.equals("x-ms-auth", ignoreCase = true) } == true
        val transientIo = error.causeChain().any { it.isTransientIoCause() }
        val action = classify(
            errorCode = error.errorCode,
            unplayableReason = unplayable?.reason,
            httpStatus = httpErr?.responseCode,
            authMarked = authMarked,
            transientIo = transientIo,
        )
        // 新错误到达即最新裁决——作废在途退避（任何错误事件都重算序列）
        retryJob?.cancel()
        when (action) {
            ErrorAction.SKIP_NEXT -> {
                retryTracker.reset()
                val reason = unplayable?.reason?.name
                    ?: httpErr?.responseCode?.let { "HTTP_$it" }
                    ?: "UNKNOWN"
                scope.launch(Dispatchers.Main.immediate) {
                    // ≥3 连失败由 QueueManager 停播并返回 false → 提示兜底
                    val skipped = queueManager.noteFailureAndSkip(reason)
                    if (!skipped) queueManager.reportPlaybackError("连续播放失败，已停止")
                }
            }
            ErrorAction.PAUSE_NETWORK -> {
                // failedReason 兜底串：datasource HTTP 码 → 解析链 ApiException
                // 码（429/5xx 的 badge 归因）→ NETWORK（纯网络故障无 HTTP 层）
                val reason = httpErr?.responseCode?.let { "HTTP_$it" }
                    ?: apiErr?.httpStatus?.let { "HTTP_$it" }
                    ?: "NETWORK"
                val retryAfterMs = apiErr?.retryAfterMs
                    ?: httpErr?.headerFields?.entries
                        ?.firstOrNull { it.key.equals("Retry-After", ignoreCase = true) }
                        ?.value?.firstOrNull()?.let(::parseRetryAfterMs)
                handleTransientError(reason, retryAfterMs, isRateLimited = apiErr?.let {
                    it.code == 429 || it.httpStatus == 429
                } == true || httpErr?.responseCode == 429)
            }
            ErrorAction.SESSION_EXPIRED -> {
                retryTracker.reset()
                scope.launch(Dispatchers.Main.immediate) {
                    sessionManager.onSessionExpired()
                }
            }
            ErrorAction.LOG_ONLY -> {
                retryTracker.reset()
                queueManager.reportPlaybackError(
                    error.message ?: "播放失败（${error.errorCode}）",
                )
            }
        }
    }

    /**
     * 瞬时错误分级重试：预算内 → 退避后 `retryCurrent` 重激活当前项；
     * 预算耗尽/无当前项 → 收口既有失败跳曲链（与原 SKIP 同路径，只走一次
     * 不重复跳两格）。
     */
    private fun handleTransientError(
        reason: String,
        retryAfterMs: Long?,
        isRateLimited: Boolean,
    ) {
        val queueId = queueManager.queueState.value.current?.queueId
        val attempt = retryTracker.note(queueId)
        if (queueId == null || attempt > TRANSIENT_RETRY_MAX_ATTEMPTS) {
            retryTracker.reset()
            scope.launch(Dispatchers.Main.immediate) {
                val skipped = queueManager.noteFailureAndSkip(reason)
                if (!skipped) queueManager.reportPlaybackError("连续播放失败，已停止")
            }
            return
        }
        val delayMs = transientRetryDelayMs(attempt, retryAfterMs)
        queueManager.reportPlaybackError(
            if (isRateLimited) "请求太频繁，稍后自动重试" else "网络中断，稍后自动重试",
        )
        retryJob = scope.launch(Dispatchers.Main.immediate) {
            delay(delayMs)
            queueManager.retryCurrent()
        }
    }

    /** cause 链（不含自身）：UnplayableException 经 IOException 包裹、Http 错为 datasource 异常 */
    private fun PlaybackException.causeChain(): Sequence<Throwable> =
        generateSequence(cause) { it.cause }
}
