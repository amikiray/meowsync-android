package io.github.aimkiray.meowsync.core.playback

import io.github.aimkiray.meowsync.core.util.platformMonotonicMillis
import kotlin.time.TimeSource

/**
 * §8.8 播放错误动作——自 android `PlaybackErrorHandler.ErrorAction` 上提
 * （单值同名同序；android 嵌套枚举经 `ErrorAction.valueOf(name)` 桥接，保持
 * `PlaybackErrorHandler.ErrorAction` API 面不动）。
 * SKIP_NEXT=标 failedReason 跳下一首；PAUSE_NETWORK=可恢复故障退避重试
 * （`TransientRetryTracker`/`transientRetryDelayMs`——1s/2s/4s 封顶
 * `TRANSIENT_RETRY_MAX_ATTEMPTS` 次，耗尽收口 `noteFailureAndSkip`，
 * 不再落 ERROR 壳干等）；SESSION_EXPIRED=会话失效重登录；
 * LOG_ONLY=记录+toast 出口。
 */
enum class PlaybackErrorAction { SKIP_NEXT, PAUSE_NETWORK, SESSION_EXPIRED, LOG_ONLY }

/**
 * §8.8 播放错误分类语义表（平台无关）——与 android `PlaybackErrorHandler.classify`
 * 原 `when` 逐环等价。原 `errorCode` 参数为 media3 私有类型，上提后由调用方
 * 分解为 io* 语义标记喂入：
 * - android（PlaybackErrorHandler 委托处）：media3 `PlaybackException.errorCode` ——
 *   `ERROR_CODE_IO_NETWORK_CONNECTION_FAILED`→[ioNetworkFailed]、
 *   `ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT`→[ioNetworkTimeout]、
 *   `ERROR_CODE_IO_UNSPECIFIED`→[ioUnspecified]
 * - iOS（IosPlaybackErrorMapper）：NSError `NSURLErrorDomain` 码族 +
 *   解析层 Throwable 链归并同语义桶
 *
 * @param unplayableReason 解析链不可播分类（[UnplayableException] 或其 NSError 承载）
 * @param httpStatus 媒体 HTTP 响应码（android=`InvalidResponseCodeException.responseCode`；
 *   iOS=`AVPlayerItemErrorLogEvent.errorStatusCode`）
 * @param authMarked 响应头含 `x-ms-auth`（大小写不敏感，仅 key 命中）
 * @param transientIo cause/underlying 链含可恢复网络故障（[isTransientIoCause] 或
 *   NSURLError 可恢复族扫描结果）
 */
internal const val CLEARTEXT_BLOCKED_PLAYBACK_MESSAGE =
    "音频地址为明文 HTTP，被安全策略拦截，请改用 HTTPS 或局域网地址"

fun classifyPlaybackError(
    unplayableReason: UnplayableReason?,
    httpStatus: Int?,
    authMarked: Boolean,
    transientIo: Boolean = false,
    ioNetworkFailed: Boolean = false,
    ioNetworkTimeout: Boolean = false,
    ioUnspecified: Boolean = false,
    cleartextBlocked: Boolean = false,
): PlaybackErrorAction = when {
    // 401 + x-ms-auth → 会话失效（拦截器已报，双保险）
    authMarked && httpStatus == 401 -> PlaybackErrorAction.SESSION_EXPIRED
    // 明文 HTTP 策略拦截属确定性拒绝，退避重试不会成功，不归 PAUSE_NETWORK
    cleartextBlocked -> PlaybackErrorAction.LOG_ONLY
    // IOException 包裹 UnplayableException → 标 failedReason + 跳下一首
    unplayableReason != null -> PlaybackErrorAction.SKIP_NEXT
    // vault token/直链失效（重解析已自愈一次，仍失败即跳）
    httpStatus == 403 || httpStatus == 404 -> PlaybackErrorAction.SKIP_NEXT
    // 媒体流限流(429)与服务端临时故障(5xx)：退避重试（使双端 Retry-After/退避链可达）
    httpStatus == 429 || httpStatus in 500..599 -> PlaybackErrorAction.PAUSE_NETWORK
    // 网络类 IO 错：非终态——退避重试当前项，耗尽收口失败跳曲链
    ioNetworkFailed || ioNetworkTimeout -> PlaybackErrorAction.PAUSE_NETWORK
    // 解析链可恢复故障（song_url 5xx/429、resolve 超时）经 UNSPECIFIED 桶透传
    ioUnspecified && transientIo -> PlaybackErrorAction.PAUSE_NETWORK
    else -> PlaybackErrorAction.LOG_ONLY
}

/**
 * cause 链单点判定（平台缝）——解析/传输层可恢复网络故障：`ApiException`
 * 5xx/429（song_url 限流或服务端故障）、socket 超时（连接/读写）、
 * `TimeoutCancellationException`（resolve 30s 上限，§8.5）→ `PAUSE_NETWORK` 语义。
 * - android actual：原实现逐字（`java.net.SocketTimeoutException` 判定）
 * - ios actual：ktor 超时异常族同判 + `DarwinHttpRequestException` 解包 NSError，
 *   沿 underlying 链按 `NSURLErrorDomain` 超时/断网族判定
 */
internal expect fun Throwable.isTransientIoCause(): Boolean

// ── §8.8 瞬时错误退避重试（双端错误面同口径状态机）──

/** 单项瞬时错误重试次数上限——耗尽由调用方收口 `noteFailureAndSkip` */
internal const val TRANSIENT_RETRY_MAX_ATTEMPTS = 3

/** 指数退避基准/封顶（attempt 1 起：1s→2s→4s→…≤8s） */
internal const val TRANSIENT_RETRY_BASE_MS = 1_000L
internal const val TRANSIENT_RETRY_MAX_MS = 8_000L

/** `Retry-After` 服务端指令服从上限——长封禁不再为单项粘死等待，钳顶后按序重试 */
internal const val RETRY_AFTER_CAP_MS = 60_000L

/** 距上次瞬时错误超此窗 → 视为新序列（播放健康期自然复位重试预算） */
internal const val TRANSIENT_SEQUENCE_RESET_MS = 120_000L

/**
 * 瞬时错误重试的退避时长——`Retry-After`（[ApiException.retryAfterMs]/
 * datasource `headerFields` 提取）优先且钳 [RETRY_AFTER_CAP_MS]；
 * 无指令走指数序列（[TRANSIENT_RETRY_BASE_MS] 起翻倍，封 [TRANSIENT_RETRY_MAX_MS]）。
 * @param attempt 第几次重试（1 起——`TransientRetryTracker.note` 返回值）
 */
internal fun transientRetryDelayMs(attempt: Int, retryAfterMs: Long?): Long =
    retryAfterMs?.coerceIn(0L, RETRY_AFTER_CAP_MS)
        ?: (TRANSIENT_RETRY_BASE_MS shl (attempt - 1).coerceAtMost(30))
            .coerceAtMost(TRANSIENT_RETRY_MAX_MS)

/**
 * §8.8 瞬时错误重试预算簿记——android `PlaybackErrorHandler` 与 iOS
 * `IosPlaybackErrorMapper` 共用同一状态机口径：
 * - 预算按当前队列项 `queueId` 键控：换项（跳曲/换队）自动复位；
 * - 距上次瞬时错误超 [TRANSIENT_SEQUENCE_RESET_MS] 亦复位——
 *   重试成功的曲目恢复播放后，隔窗再败不继承已耗预算；
 * - [reset] 由非瞬时动作（SKIP_NEXT/SESSION_EXPIRED/LOG_ONLY）与重试
 *   耗尽收口调用。
 * 非线程安全——调用约定为播放器应用线程（与两端 onError 回调面一致）。
 *
 * @param nowMs 时钟注入——默认单调钟（`platformMonotonicMillis` 探测可用性，
 *   JVM 单测 android.jar stub 返兜底 0/抛异常时回落 `TimeSource.Monotonic`，
 *   与 `StreamUrlResolver.defaultMonotonicClock` 同选型）；
 *   返 0 的冻结时钟下 `now - lastAtMs = 0` 不超窗——序列连续语义仍成立。
 */
internal class TransientRetryTracker(
    private val nowMs: () -> Long = defaultMonotonicClock(),
) {
    private var itemKey: Long = -1L
    private var attempts = 0
    private var lastAtMs: Long = Long.MIN_VALUE

    /**
     * 记一次瞬时错误：换项/超窗复位后序号 +1 返回（1 起）。
     * [currentItemKey] 为 null（无当前项）时按全新序列计——调用方对
     * null 键本就不进重试支，返回值仅供对称。
     */
    fun note(currentItemKey: Long?): Int {
        val now = nowMs()
        if (currentItemKey == null || currentItemKey != itemKey ||
            now - lastAtMs > TRANSIENT_SEQUENCE_RESET_MS
        ) {
            itemKey = currentItemKey ?: -1L
            attempts = 0
        }
        lastAtMs = now
        return ++attempts
    }

    /** 序列终了复位——非瞬时动作落地/重试耗尽收口后调用 */
    fun reset() {
        itemKey = -1L
        attempts = 0
        lastAtMs = Long.MIN_VALUE
    }

    private companion object {
        /**
         * 单调钟选型——探测 `platformMonotonicMillis()` 一次（JVM 单测
         * android.jar stub 抛 RuntimeException 时回落 `TimeSource.Monotonic`；
         * `isReturnDefaultValues` 返 0 的宿主取冻结时钟，语义见类头注）。
         */
        fun defaultMonotonicClock(): () -> Long =
            if (runCatching { platformMonotonicMillis() }.isSuccess) {
                { platformMonotonicMillis() }
            } else {
                val mark = TimeSource.Monotonic.markNow()
                val fallback: () -> Long = { mark.elapsedNow().inWholeMilliseconds }
                fallback
            }
    }
}
