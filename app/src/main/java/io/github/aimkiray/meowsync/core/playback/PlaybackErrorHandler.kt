package io.github.aimkiray.meowsync.core.playback

import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import io.github.aimkiray.meowsync.core.network.ApiException
import io.github.aimkiray.meowsync.core.network.CleartextPolicyException
import io.github.aimkiray.meowsync.core.network.SessionManager
import io.github.aimkiray.meowsync.core.network.parseRetryAfterMs
import kotlinx.coroutines.CoroutineScope

/**
 * §8.8 播放错误处理：`Player.Listener.onPlayerError` 分类 →
 * `SKIP_NEXT`（Unplayable / vault 403·404——终态直跳）/
 * `PAUSE_NETWORK`（IO 网络错、IO_UNSPECIFIED 携带 ApiException 5xx/429 或
 * 超时的**可恢复**故障——退避重试当前项）/
 * `SESSION_EXPIRED`（401 + x-ms-auth）/ `LOG_ONLY`（其他，记录+toast 出口）。
 *
 * **瞬时错误退避链**（429「请求太频繁」/5xx/网络瞬断，非终态）——动作执行
 * 核已上提 commonMain `PlaybackErrorCore` 单源（P1，`TransientRetryTracker`
 * 预算簿记 + `transientRetryDelayMs` 退避 + `retryCurrent`/`noteFailureAndSkip`
 * 收口逐字保留，语义全貌见其类头）；本壳只做 media3 归因面：
 * `PlaybackException` cause 链解构（UnplayableException/InvalidResponseCode-/
 * ApiException/x-ms-auth 头/可恢复 IO 标记）→ io* 语义桶 → [classify] 桥接。
 *
 * ⚠ 线程约定：`onPlayerError` 在播放器应用线程（主线程）触发；`QueueManager`→
 * `QueuePlayer` 调用有应用-looper 约束，而注入的 ApplicationScope 是 Default——
 * 执行核协程经 `launchOnPlayerThread`（`Dispatchers.Main.immediate`）落回主线程。
 * 退避挂起经 `delay` 协作取消——scope 取消/新错误到达都自然落空，不吞
 * `CancellationException`。
 */
class PlaybackErrorHandler(
    queueManager: QueueManager,
    sessionManager: SessionManager,
    scope: CoroutineScope,
) : PlaybackErrorCore(queueManager, sessionManager, scope), Player.Listener {

    /** §8.8 动作出口——与 common [PlaybackErrorAction] 同名同序（classify 桥接映射） */
    enum class ErrorAction { SKIP_NEXT, PAUSE_NETWORK, SESSION_EXPIRED, LOG_ONLY }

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
        cleartextBlocked: Boolean = false,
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
            cleartextBlocked = cleartextBlocked,
        ).name,
    )

    /** 换项即作废在途退避——陈旧重试不得反夺新项（预算键控 `queueId` 同步复位） */
    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
        cancelInFlightRetry()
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
        val cleartextBlocked =
            error.errorCode == PlaybackException.ERROR_CODE_IO_CLEARTEXT_NOT_PERMITTED ||
                error.causeChain().any { it is CleartextPolicyException }
        val action = classify(
            errorCode = error.errorCode,
            unplayableReason = unplayable?.reason,
            httpStatus = httpErr?.responseCode,
            authMarked = authMarked,
            transientIo = transientIo,
            cleartextBlocked = cleartextBlocked,
        )
        // 新错误到达即最新裁决——作废在途退避（任何错误事件都重算序列）
        cancelInFlightRetry()
        when (action) {
            ErrorAction.SKIP_NEXT -> dispatchSkipNext(
                unplayable?.reason?.name
                    ?: httpErr?.responseCode?.let { "HTTP_$it" }
                    ?: "UNKNOWN",
            )
            ErrorAction.PAUSE_NETWORK -> handleTransientError(
                // failedReason 兜底串：datasource HTTP 码 → 解析链 ApiException
                // 码（429/5xx 的 badge 归因）→ NETWORK（纯网络故障无 HTTP 层）
                reason = httpErr?.responseCode?.let { "HTTP_$it" }
                    ?: apiErr?.httpStatus?.let { "HTTP_$it" }
                    ?: "NETWORK",
                retryAfterMs = apiErr?.retryAfterMs
                    ?: httpErr?.headerFields?.entries
                        ?.firstOrNull { it.key.equals("Retry-After", ignoreCase = true) }
                        ?.value?.firstOrNull()?.let(::parseRetryAfterMs),
                isRateLimited = apiErr?.let {
                    it.code == 429 || it.httpStatus == 429
                } == true || httpErr?.responseCode == 429,
            )
            ErrorAction.SESSION_EXPIRED -> dispatchSessionExpired()
            ErrorAction.LOG_ONLY -> dispatchLogOnly(
                if (cleartextBlocked) {
                    CLEARTEXT_BLOCKED_PLAYBACK_MESSAGE
                } else {
                    error.message ?: "播放失败（${error.errorCode}）"
                },
            )
        }
    }

    /** cause 链（不含自身）：UnplayableException 经 IOException 包裹、Http 错为 datasource 异常 */
    private fun PlaybackException.causeChain(): Sequence<Throwable> =
        generateSequence(cause) { it.cause }
}
