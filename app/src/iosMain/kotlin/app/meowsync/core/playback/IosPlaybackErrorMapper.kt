package app.meowsync.core.playback

import app.meowsync.core.network.SessionManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import platform.AVFoundation.AVPlayerItemErrorLog
import platform.AVFoundation.AVPlayerItemErrorLogEvent
import platform.Foundation.NSError
import platform.Foundation.NSURLErrorDomain
import platform.Foundation.NSURLErrorTimedOut

/**
 * [NSError.userInfo] 承载 `UnplayableReason` 的键——NSError 不能携带 Kotlin
 * 异常，此键 = android cause 链 `UnplayableException` typed 异常的结构化
 * 等价物（壳层封错时写 `reason.name`）。
 */
const val UNPLAYABLE_REASON_USER_INFO_KEY = "meowsync.unplayableReason"

/** §8.8 iOS 归因输出：common 动作 + SKIP_NEXT 的 `failedReason` 标串 */
internal data class IosPlaybackErrorClassification(
    val action: PlaybackErrorAction,
    val reason: String,                     // UnplayableReason.name / HTTP_n / UNKNOWN
    val unplayableReason: UnplayableReason?,
    val httpStatus: Int?,
    val transientIo: Boolean,
)

/**
 * §8.8 iOS 播放错误面（AVPlayer 侧）——`AVPlayerItem` 失败
 * （`AVPlayerItemFailedToPlay` 通知 / status 轮询检出 Failed）与解析层失败
 * 统一入口；NSError/errorLog 归因 → common [classifyPlaybackError] 语义表，
 * 动作分发与 android `PlaybackErrorHandler` 逐环同构。
 *
 * 与 android 归面对照：
 * - media3 errorCode 桶 ⇐ NSError `NSURLErrorDomain` 码族
 *   （-1001 超时→timeout 桶；其余可恢复族→failed 桶；其他→UNSPECIFIED 桶）
 * - `InvalidResponseCodeException.responseCode` ⇐ errorLog 事件
 *   `errorStatusCode`（末条有效事件；errorLog 不携带响应头）
 * - `x-ms-auth` 头检测 ⇐ [responseHeaders] 显式传入（AVAssetResourceLoader
 *   拦截面拿到 NSHTTPURLResponse 时喂入）
 * - cause 链 `UnplayableException`/`isTransientIoCause` 扫描 ⇐
 *   [resolveError] Throwable cause 链（同 actual）+ NSError underlying 链
 *   （[UNPLAYABLE_REASON_USER_INFO_KEY] / `unplayable:<reason>` 串协议）
 *
 * 线程约定同 android：QueueManager→QueuePlayer 调用有主线程约束，协程显式
 * `Dispatchers.Main.immediate` 落回（AVPlayer 回调线程不保证主线程）。
 */
class IosPlaybackErrorMapper(
    private val queueManager: QueueManager,
    private val sessionManager: SessionManager,
    private val scope: CoroutineScope,
) {

    /**
     * @param error `item.error()`（AVPlayerItemFailedToPlay 通知对应的 item 错误）
     * @param errorLog `item.errorLog()`——httpStatus 提取面（可为空）
     * @param resolveError Kotlin 解析层 Throwable（解析在交 AVPlayer 前失败时
     *   传入；链上 `UnplayableException`/`ApiException`/超时族与 android cause
     *   链同语义）
     * @param responseHeaders 媒体响应头（资源加载拦截面拿到 NSHTTPURLResponse
     *   时喂入，用于 `x-ms-auth` 检测；errorLog 事件不携带 headers）
     * @param unplayableReason 结构化不可播分类（首选通道）
     */
    fun onItemFailedToPlay(
        error: NSError?,
        errorLog: AVPlayerItemErrorLog? = null,
        resolveError: Throwable? = null,
        responseHeaders: Map<String, String>? = null,
        unplayableReason: UnplayableReason? = null,
    ) {
        val c = classifyIosPlaybackError(
            error, errorLog, resolveError, responseHeaders, unplayableReason,
        )
        when (c.action) {
            PlaybackErrorAction.SKIP_NEXT -> scope.launch(Dispatchers.Main.immediate) {
                // ≥3 连失败由 QueueManager 停播并返回 false → 提示兜底
                val skipped = queueManager.noteFailureAndSkip(c.reason)
                if (!skipped) queueManager.reportPlaybackError("连续播放失败，已停止")
            }
            PlaybackErrorAction.PAUSE_NETWORK -> scope.launch(Dispatchers.Main.immediate) {
                queueManager.pause()
                queueManager.reportPlaybackError("网络中断，已暂停")
            }
            PlaybackErrorAction.SESSION_EXPIRED -> scope.launch(Dispatchers.Main.immediate) {
                sessionManager.onSessionExpired()
            }
            PlaybackErrorAction.LOG_ONLY -> queueManager.reportPlaybackError(
                error?.localizedDescription ?: resolveError?.message ?: "播放失败",
            )
        }
    }
}

/**
 * NSError/errorLog → common 分类输入（纯函数）。io* 桶映射：
 * `NSURLErrorTimedOut`→timeout；其余可恢复族→failed；其余存在错误→UNSPECIFIED
 * （携带 transientIo 才放行 PAUSE_NETWORK，与 android IO_UNSPECIFIED 桶同语义）。
 */
internal fun classifyIosPlaybackError(
    error: NSError?,
    errorLog: AVPlayerItemErrorLog?,
    resolveError: Throwable?,
    responseHeaders: Map<String, String>?,
    unplayableReason: UnplayableReason?,
): IosPlaybackErrorClassification {
    val nsChain = error?.underlyingChain() ?: emptySequence()
    val throwableChain = generateSequence(resolveError) { it.cause }
        .take(ERROR_CHAIN_MAX_DEPTH)

    // unplayable：结构化参数（首选）→ Throwable 链 typed 异常（android 同构）→
    // NSError userInfo 键 / localizedDescription 的 unplayable:<reason> 串协议
    val unplayable = unplayableReason
        ?: throwableChain.filterIsInstance<UnplayableException>().firstOrNull()?.reason
        ?: nsChain.mapNotNull { it.unplayableReasonFromError() }.firstOrNull()

    // httpStatus：errorLog 末条有效事件（errorStatusCode>0；≤0=非 HTTP 层错误）
    // 优先；回退——自定义 ResourceLoader 路径 errorLog 可为 nil，此时 AVPlayer
    // 把 HTTP 状态翻成 NSURLErrorDomain 码沉在 underlying 链（s2 探针实测
    // -1100=404 / -1013=401），沿链映射回 HTTP 码走同一张语义表
    val httpStatus = errorLog?.events
        ?.filterIsInstance<AVPlayerItemErrorLogEvent>()
        ?.lastOrNull { it.errorStatusCode > 0 }
        ?.errorStatusCode?.toInt()
        ?: nsChain.mapNotNull { it.httpStatusFromUrlErrorCode() }.firstOrNull()

    // authMarked：与 android 同判据（仅 key 命中、大小写不敏感）
    val authMarked = responseHeaders?.keys
        ?.any { it.equals("x-ms-auth", ignoreCase = true) } == true

    // transientIo：NSError 链 NSURLError 可恢复族 ∪ Throwable 链 actual 判定
    val transientIo = nsChain.any { it.isTransientUrlError() } ||
        throwableChain.any { it.isTransientIoCause() }
    val ioNetworkTimeout = nsChain.any {
        it.domain == NSURLErrorDomain && it.code == NSURLErrorTimedOut
    }
    val ioNetworkFailed = nsChain.any {
        it.isTransientUrlError() && it.code != NSURLErrorTimedOut
    }
    val ioUnspecified = error != null || resolveError != null

    val action = classifyPlaybackError(
        unplayableReason = unplayable,
        httpStatus = httpStatus,
        authMarked = authMarked,
        transientIo = transientIo,
        ioNetworkFailed = ioNetworkFailed,
        ioNetworkTimeout = ioNetworkTimeout,
        ioUnspecified = ioUnspecified,
    )
    val reason = unplayable?.name
        ?: httpStatus?.let { "HTTP_$it" }
        ?: "UNKNOWN"
    return IosPlaybackErrorClassification(
        action, reason, unplayable, httpStatus, transientIo,
    )
}

/**
 * NSError → UnplayableReason：`userInfo` 结构化键（[UNPLAYABLE_REASON_USER_INFO_KEY]）
 * 优先，`localizedDescription` 的 `unplayable:<reason>` 字符串协议后备——对齐
 * android `IOException("unplayable:<reason>", e)` 传播形态。
 */
internal fun NSError.unplayableReasonFromError(): UnplayableReason? {
    (userInfo[UNPLAYABLE_REASON_USER_INFO_KEY] as? String)
        ?.toUnplayableReason()?.let { return it }
    return localizedDescription.removePrefix("unplayable:")
        .takeIf { it.length != localizedDescription.length }
        ?.toUnplayableReason()
}

private fun String.toUnplayableReason(): UnplayableReason? =
    UnplayableReason.entries.firstOrNull { it.name == this }
