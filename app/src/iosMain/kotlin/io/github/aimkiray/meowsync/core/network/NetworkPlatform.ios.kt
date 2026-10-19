package io.github.aimkiray.meowsync.core.network

import io.ktor.client.engine.darwin.DarwinHttpRequestException
import platform.Foundation.NSError
import platform.Foundation.NSURLErrorAppTransportSecurityRequiresSecureConnection
import platform.Foundation.NSURLErrorClientCertificateRejected
import platform.Foundation.NSURLErrorClientCertificateRequired
import platform.Foundation.NSURLErrorDomain
import platform.Foundation.NSURLErrorSecureConnectionFailed
import platform.Foundation.NSURLErrorServerCertificateHasBadDate
import platform.Foundation.NSURLErrorServerCertificateHasUnknownRoot
import platform.Foundation.NSURLErrorServerCertificateNotYetValid
import platform.Foundation.NSURLErrorServerCertificateUntrusted

/**
 * `NSURLErrorDomain` 的 TLS/证书码族（对齐 okhttp `SSLException` 判定集：
 * 握手失败/证书不受信/过期/未生效/客户端证书——不含 ATS -1022，其语义
 * 是「明文被系统策略拦」而非证书校验失败，单列归因见
 * [isAtsCleartextBlocked]）。
 */
internal fun NSError.isTlsNsError(): Boolean {
    if (domain != NSURLErrorDomain) return false
    return code in longArrayOf(
        NSURLErrorSecureConnectionFailed,
        NSURLErrorServerCertificateHasBadDate,
        NSURLErrorServerCertificateUntrusted,
        NSURLErrorServerCertificateHasUnknownRoot,
        NSURLErrorServerCertificateNotYetValid,
        NSURLErrorClientCertificateRejected,
        NSURLErrorClientCertificateRequired,
    )
}

/**
 * ATS 明文拦截判定（`NSURLErrorAppTransportSecurityRequiresSecureConnection`
 * -1022）：`NSAllowsLocalNetworking` 只放行私网明文，公网 http 被系统策略
 * 拒绝——语义独立于 [isTlsNsError]（无 TLS 会话可谈），单列归因供上层
 * 映射 `PingResult.Fail.CleartextBlocked` 给引导文案。
 */
internal fun NSError.isAtsCleartextBlocked(): Boolean =
    domain == NSURLErrorDomain &&
        code == NSURLErrorAppTransportSecurityRequiresSecureConnection

/** iOS actual：darwin 引擎 NSError 归因——TLS 码族命中即 SSL 类失败。 */
internal actual fun isSslError(e: Throwable): Boolean =
    (e as? DarwinHttpRequestException)?.origin?.isTlsNsError() == true
