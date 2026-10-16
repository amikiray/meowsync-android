package io.github.aimkiray.meowsync.core.playback

import io.github.aimkiray.meowsync.core.network.ApiException
import io.github.aimkiray.meowsync.core.network.ServerUrlProvider
import io.github.aimkiray.meowsync.core.network.SessionManager
import io.ktor.http.Url
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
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
    val reason: String,                     // UnplayableReason.name / HTTP_n / NETWORK / UNKNOWN
    val unplayableReason: UnplayableReason?,
    val httpStatus: Int?,
    val transientIo: Boolean,
    /** 解析链 `ApiException.retryAfterMs`（429 退避服从服务端延迟；NSError 面无响应头通道） */
    val retryAfterMs: Long? = null,
    /** 429 限流（code/httpStatus 任一）——退避期用户提示选型 */
    val rateLimited: Boolean = false,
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
 *   拦截面拿到 NSHTTPURLResponse 时喂入）——DI 侧当前无 headers 源恒 null；
 *   I4 起媒体链 401 的 SESSION_EXPIRED 收口改由「失败终链 host==serverUrl」
 *   判据兜底（errorLog 事件不携带响应头，原 android 判据在 iOS 无证物）
 * - cause 链 `UnplayableException`/`isTransientIoCause` 扫描 ⇐
 *   [resolveError] Throwable cause 链（同 actual）+ NSError underlying 链
 *   （[UNPLAYABLE_REASON_USER_INFO_KEY] / `unplayable:<reason>` 串协议）
 *
 * 线程约定同 android：QueueManager→QueuePlayer 调用有主线程约束，协程显式
 * `Dispatchers.Main.immediate` 落回（AVPlayer 回调线程不保证主线程）。
 *
 * 瞬时错误退避链与 android `PlaybackErrorHandler` 同型（`TransientRetryTracker`
 * 簿记 + `transientRetryDelayMs` 退避）：PAUSE_NETWORK 不再一把 pause 死等——
 * 429/5xx/瞬断按 1s/2s/4s 退避重激活当前项（`QueueManager.retryCurrent` →
 * `IosQueuePlayer.play()` 失败槽 `activate` 重解析），`Retry-After` 服从
 * 服务端延迟（`ApiException.retryAfterMs`）；耗尽收口 `noteFailureAndSkip`，
 * 不留 ERROR 壳。退避挂起 `delay` 协作取消——新错误/换项到达即作废在途
 * 序列（换项沿 `queueState.current.queueId` 边沿检出，见 init——android
 * `onMediaItemTransition→retryJob.cancel()` 对等）。
 */
class IosPlaybackErrorMapper(
    private val queueManager: QueueManager,
    private val sessionManager: SessionManager,
    private val scope: CoroutineScope,
    private val serverUrlProvider: ServerUrlProvider,
) {

    /**
     * 瞬时错误重试预算簿记（common `TransientRetryTracker`——android
     * `PlaybackErrorHandler` 同型同口径）。`internal var` 供测试注入。
     */
    internal var retryTracker = TransientRetryTracker()

    /** 在途退避任务——新错误/换项到达即取消（退避序列随每个错误事件重算） */
    private var retryJob: Job? = null

    init {
        // 换项即作废在途退避——android `PlaybackErrorHandler.onMediaItemTransition`
        // →`retryJob.cancel()` 对等：QM `current.queueId` 边沿（跳曲/换队/同位
        // 顶替）= 媒体项转移，transition 后陈旧退避不得再 `retryCurrent` 反夺
        // 新项；预算键位与 `TransientRetryTracker` 的 queueId 键控同口径
        //（`lastQueueId` 基线吸收首发射——非边沿不触发）。
        scope.launch(Dispatchers.Main.immediate) {
            var lastQueueId = queueManager.queueState.value.current?.queueId
            queueManager.queueState.collect { s ->
                val qid = s.current?.queueId
                if (qid != lastQueueId) retryJob?.cancel()
                lastQueueId = qid
            }
        }
    }

    /**
     * @param error `item.error()`（AVPlayerItemFailedToPlay 通知对应的 item 错误）
     * @param errorLog `item.errorLog()`——httpStatus 提取面（可为空）
     * @param resolveError Kotlin 解析层 Throwable（解析在交 AVPlayer 前失败时
     *   传入；链上 `UnplayableException`/`ApiException`/超时族与 android cause
     *   链同语义）
     * @param responseHeaders 媒体响应头（资源加载拦截面拿到 NSHTTPURLResponse
     *   时喂入，用于 `x-ms-auth` 检测；errorLog 事件不携带 headers）
     * @param unplayableReason 结构化不可播分类（首选通道）
     * @param failedUri 失败物化项的终链 URL（`IosQueuePlayer` 从死 item 的
     *   `AVURLAsset` 取证）——媒体链 401 的 host 判据输入；解析层失败
     *   （resolveError 支）无终链 → null
     */
    fun onItemFailedToPlay(
        error: NSError?,
        errorLog: AVPlayerItemErrorLog? = null,
        resolveError: Throwable? = null,
        responseHeaders: Map<String, String>? = null,
        unplayableReason: UnplayableReason? = null,
        failedUri: String? = null,
    ) {
        // 失败面先发于 ENDED 发射——本钩经 `IosQueuePlayer.reportItemFailure`
        // 同帧调用（随后的 reconcileAndEmit 才上抛 `slot.failed` 派生
        // ENDED）：先行登记「ENDED 属失败派生」，QueueManager ENDED 检出
        // 据此保留 shouldBePlaying（失败≠播完）——否则本帧的 ENDED 对账
        // 会把意图清零，下方退避 `delay` 到点后 `retryCurrent` 意图门
        // 恒拦，退避永不落地、耗尽收口永不触发。任何动作分发都一样：
        // 经本入口的失败上报同帧必有失败派生 ENDED 跟随。
        queueManager.markEndedFromFailure()
        val c = classifyIosPlaybackError(
            error, errorLog, resolveError, responseHeaders, unplayableReason,
            failedUri = failedUri,
            serverBase = serverUrlProvider.currentHttpUrlString(),
        )
        // 新错误到达即最新裁决——作废在途退避（任何错误事件都重算序列）
        retryJob?.cancel()
        when (c.action) {
            PlaybackErrorAction.SKIP_NEXT -> {
                retryTracker.reset()
                scope.launch(Dispatchers.Main.immediate) {
                    // ≥3 连失败由 QueueManager 停播并返回 false → 提示兜底
                    val skipped = queueManager.noteFailureAndSkip(c.reason)
                    if (!skipped) queueManager.reportPlaybackError("连续播放失败，已停止")
                }
            }
            PlaybackErrorAction.PAUSE_NETWORK -> handleTransientError(c)
            PlaybackErrorAction.SESSION_EXPIRED -> {
                retryTracker.reset()
                scope.launch(Dispatchers.Main.immediate) {
                    sessionManager.onSessionExpired()
                }
            }
            PlaybackErrorAction.LOG_ONLY -> {
                retryTracker.reset()
                queueManager.reportPlaybackError(
                    error?.localizedDescription ?: resolveError?.message ?: "播放失败",
                )
            }
        }
    }

    /**
     * 瞬时错误分级重试（android `PlaybackErrorHandler.handleTransientError`
     * 同口径）：预算内 → 退避后 `retryCurrent` 重激活当前项（失败槽
     * `activate` 重解析，不跳格不占 `consecutiveFailures`）；预算耗尽/无
     * 当前项 → 收口失败跳曲链（与 SKIP 同路径，只走一次不重复跳两格）。
     */
    private fun handleTransientError(c: IosPlaybackErrorClassification) {
        val queueId = queueManager.queueState.value.current?.queueId
        val attempt = retryTracker.note(queueId)
        if (queueId == null || attempt > TRANSIENT_RETRY_MAX_ATTEMPTS) {
            retryTracker.reset()
            scope.launch(Dispatchers.Main.immediate) {
                val skipped = queueManager.noteFailureAndSkip(c.reason)
                if (!skipped) queueManager.reportPlaybackError("连续播放失败，已停止")
            }
            return
        }
        val delayMs = transientRetryDelayMs(attempt, c.retryAfterMs)
        queueManager.reportPlaybackError(
            if (c.rateLimited) "请求太频繁，稍后自动重试" else "网络中断，稍后自动重试",
        )
        retryJob = scope.launch(Dispatchers.Main.immediate) {
            delay(delayMs)
            queueManager.retryCurrent()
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
    failedUri: String? = null,
    serverBase: String? = null,
): IosPlaybackErrorClassification {
    val nsChain = error?.underlyingChain() ?: emptySequence()
    val throwableChain = generateSequence(resolveError) { it.cause }
        .take(ERROR_CHAIN_MAX_DEPTH)

    // unplayable：结构化参数（首选）→ Throwable 链 typed 异常（android 同构）→
    // NSError userInfo 键 / localizedDescription 的 unplayable:<reason> 串协议
    val unplayable = unplayableReason
        ?: throwableChain.filterIsInstance<UnplayableException>().firstOrNull()?.reason
        ?: nsChain.mapNotNull { it.unplayableReasonFromError() }.firstOrNull()

    // 解析链 ApiException——httpStatus 第三来源 + Retry-After/429 面
    //（resolve 层失败无 errorLog/NSError 媒体证物，song_url 429/5xx 全在此）
    val apiErr = throwableChain.filterIsInstance<ApiException>().firstOrNull()

    // httpStatus：errorLog 末条有效事件（errorStatusCode>0；≤0=非 HTTP 层错误）
    // 优先；回退——自定义 ResourceLoader 路径 errorLog 可为 nil，此时 AVPlayer
    // 把 HTTP 状态翻成 NSURLErrorDomain 码沉在 underlying 链（s2 探针实测
    // -1100=404 / -1013=401），沿链映射回 HTTP 码走同一张语义表；
    // 再回退——解析链 ApiException.httpStatus（resolve 层 HTTP 归因，
    // 与 android cause 链 ApiException 码面同构）
    val httpStatus = errorLog?.events
        ?.filterIsInstance<AVPlayerItemErrorLogEvent>()
        ?.lastOrNull { it.errorStatusCode > 0 }
        ?.errorStatusCode?.toInt()
        ?: nsChain.mapNotNull { it.httpStatusFromUrlErrorCode() }.firstOrNull()
        ?: apiErr?.httpStatus

    // authMarked：android 判据为 `x-ms-auth` 响应头命中（仅 key、大小写不敏感）
    // ——errorLog 事件不携带响应头，iOS 侧 headers 面恒空；I4 回退判据：
    // 媒体链 401 且失败终链 host:port == 当前 serverUrl host:port——本服务端
    // 媒体端点的 401 恒为鉴权拒（ms_session/x-download-token 失效），语义等价
    // 「x-ms-auth: required」（该头本就只由本服务端签发）；外部 provider
    // 终链（CDN/vault 直链）host 不匹配不误伤。解析层 401 不经此径（ktor 链
    //  MeowSyncTransport 已按真响应头触发 onSessionExpired）——本判据只兜
    // AVPlayer 直拉媒体数据这一路。host+port 双比：同 host 异 port 的邻居
    // 服务 401 不应踢回 login
    val failedUrl = failedUri?.let { runCatching { Url(it) }.getOrNull() }
    val baseUrl = serverBase?.let { runCatching { Url(it) }.getOrNull() }
    val serverMediaLink = failedUrl != null && baseUrl != null &&
        failedUrl.host == baseUrl.host && failedUrl.port == baseUrl.port
    val authMarked = (
        responseHeaders?.keys
            ?.any { it.equals("x-ms-auth", ignoreCase = true) } == true
        ) || (httpStatus == 401 && serverMediaLink)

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
    // failedReason 兜底串与 android 同口径：瞬态无 HTTP 层 → NETWORK（"网络错误"徽标）
    val reason = unplayable?.name
        ?: httpStatus?.let { "HTTP_$it" }
        ?: if (transientIo) "NETWORK" else "UNKNOWN"
    return IosPlaybackErrorClassification(
        action, reason, unplayable, httpStatus, transientIo,
        retryAfterMs = apiErr?.retryAfterMs,
        rateLimited = httpStatus == 429 ||
            apiErr?.let { it.code == 429 || it.httpStatus == 429 } == true,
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
