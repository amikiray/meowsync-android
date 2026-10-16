package io.github.aimkiray.meowsync.core.playback

/**
 * §8.8 播放错误动作——自 android `PlaybackErrorHandler.ErrorAction` 上提
 * （单值同名同序；android 嵌套枚举经 `ErrorAction.valueOf(name)` 桥接，保持
 * `PlaybackErrorHandler.ErrorAction` API 面不动）。
 * SKIP_NEXT=标 failedReason 跳下一首；PAUSE_NETWORK=暂停等网络恢复；
 * SESSION_EXPIRED=会话失效重登录；LOG_ONLY=记录+toast 出口。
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
fun classifyPlaybackError(
    unplayableReason: UnplayableReason?,
    httpStatus: Int?,
    authMarked: Boolean,
    transientIo: Boolean = false,
    ioNetworkFailed: Boolean = false,
    ioNetworkTimeout: Boolean = false,
    ioUnspecified: Boolean = false,
): PlaybackErrorAction = when {
    // 401 + x-ms-auth → 会话失效（拦截器已报，双保险）
    authMarked && httpStatus == 401 -> PlaybackErrorAction.SESSION_EXPIRED
    // IOException 包裹 UnplayableException → 标 failedReason + 跳下一首
    unplayableReason != null -> PlaybackErrorAction.SKIP_NEXT
    // vault token/直链失效（重解析已自愈一次，仍失败即跳）
    httpStatus == 403 || httpStatus == 404 -> PlaybackErrorAction.SKIP_NEXT
    // 网络类 IO 错：不重跳——暂停等用户/网络恢复重试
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
