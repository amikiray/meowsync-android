package io.github.aimkiray.meowsync.core.playback

import io.github.aimkiray.meowsync.core.network.ApiException
import io.ktor.client.engine.darwin.DarwinHttpRequestException
import io.ktor.client.network.sockets.SocketTimeoutException
import kotlinx.coroutines.TimeoutCancellationException
import platform.Foundation.NSError
import platform.Foundation.NSUnderlyingErrorKey
import platform.Foundation.NSURLErrorCallIsActive
import platform.Foundation.NSURLErrorCannotConnectToHost
import platform.Foundation.NSURLErrorCannotFindHost
import platform.Foundation.NSURLErrorCannotLoadFromNetwork
import platform.Foundation.NSURLErrorDNSLookupFailed
import platform.Foundation.NSURLErrorDataNotAllowed
import platform.Foundation.NSURLErrorDomain
import platform.Foundation.NSURLErrorFileDoesNotExist
import platform.Foundation.NSURLErrorInternationalRoamingOff
import platform.Foundation.NSURLErrorNetworkConnectionLost
import platform.Foundation.NSURLErrorNotConnectedToInternet
import platform.Foundation.NSURLErrorTimedOut
import platform.Foundation.NSURLErrorUserAuthenticationRequired
import platform.Foundation.NSURLErrorUserCancelledAuthentication

/** underlying/cause 链遍历深度上限——理论性链环防护（深度截断即可，无需 visited 集） */
internal const val ERROR_CHAIN_MAX_DEPTH = 16

/**
 * NSError underlying 链（`userInfo[NSUnderlyingErrorKey]` 链接）——与 android
 * `PlaybackException.causeChain()` 同语义：AVPlayer 顶层常为
 * `AVFoundationErrorDomain`/`NSOSStatusErrorDomain` 泛码，NSURLError 真因
 * 沉在 underlying 层（对齐 ExoPlayer 包层/真因经 cause 链暴露的结构）。
 */
internal fun NSError.underlyingChain(): Sequence<NSError> =
    generateSequence(this) { it.userInfo[NSUnderlyingErrorKey] as? NSError }
        .take(ERROR_CHAIN_MAX_DEPTH)

/**
 * `NSURLErrorDomain` 可恢复族（超时/断网系）→ `PAUSE_NETWORK` 语义。
 * 对齐 android 两侧判据的并集：`ERROR_CODE_IO_NETWORK_CONNECTION_FAILED/TIMEOUT`
 * （连接级失败）+ `isTransientIoCause` 的超时分支；不含取消（-999，非网络故障）、
 * TLS/证书族（-1200 系，android 同口径落 LOG_ONLY）、`BadServerResponse`（-1011，
 * 走 httpStatus 面）。
 */
private val TRANSIENT_URL_ERROR_CODES = longArrayOf(
    NSURLErrorTimedOut,               // -1001 连接/读写超时
    NSURLErrorCannotFindHost,         // -1003 DNS 解析失败
    NSURLErrorCannotConnectToHost,    // -1004 建连失败
    NSURLErrorNetworkConnectionLost,  // -1005 传输中断
    NSURLErrorDNSLookupFailed,        // -1006
    NSURLErrorNotConnectedToInternet, // -1009 断网
    NSURLErrorInternationalRoamingOff,// -1018 国际漫游未开
    NSURLErrorCallIsActive,           // -1019 通话占线
    NSURLErrorDataNotAllowed,         // -1020 蜂窝受限
    NSURLErrorCannotLoadFromNetwork,  // -2000 网络层不可载
)

/** 单点判定：NSError 即 `NSURLErrorDomain` 可恢复族（与 android 单元素判定同形） */
internal fun NSError.isTransientUrlError(): Boolean =
    domain == NSURLErrorDomain && code in TRANSIENT_URL_ERROR_CODES

/**
 * NSError → HTTP 状态码回退（httpStatus 第二来源，errorLog 提取优先）：AVPlayer
 * 会把媒体 HTTP 层错误翻成 `NSURLErrorDomain` 码——s2 探针实测 `-1100`=404
 *（`s2-vault-expiry.txt` 重启后旧 vault 链）、`-1013`=401（`s2-probe-ios.log`
 * 裸链拒鉴）。自定义 ResourceLoader 路径 errorLog 可为 nil，靠本映射维持
 * vault 404/`x-ms-auth`+401 的 SKIP_NEXT/SESSION_EXPIRED 语义。
 * 仅映射有精确 HTTP 语义的码；`NSURLErrorBadServerResponse`(-1011) 无精确
 * HTTP 码对应，保持不映射（交原可恢复族/io 桶判定），其余 NSURLError 码同。
 */
internal fun NSError.httpStatusFromUrlErrorCode(): Int? =
    if (domain != NSURLErrorDomain) null else when (code) {
        NSURLErrorFileDoesNotExist -> 404            // -1100
        NSURLErrorUserCancelledAuthentication,       // -1012
        NSURLErrorUserAuthenticationRequired -> 401  // -1013（s2 probe 实测值）
        else -> null
    }

/**
 * iOS actual：`ApiException` 5xx/429 与超时异常族判定同 android 逐字
 * （`SocketTimeoutException` 为 ktor expect——经 MeowSyncTransport 边界统一
 * 翻译，nonJvm 实为 `kotlinx.io.InterruptedIOException` 子类）；darwin 引擎
 * NSError 经 [DarwinHttpRequestException.origin] 解包，沿 underlying 链
 * 按 `NSURLErrorDomain` 可恢复族判定。
 */
internal actual fun Throwable.isTransientIoCause(): Boolean = when {
    this is ApiException ->
        code == 429 || httpStatus == 429 || code in 500..599 || httpStatus in 500..599
    this is SocketTimeoutException || this is TimeoutCancellationException -> true
    else -> (this as? DarwinHttpRequestException)?.origin
        ?.underlyingChain()?.any { it.isTransientUrlError() } == true
}
