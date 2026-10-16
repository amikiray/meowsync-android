package io.github.aimkiray.meowsync.core.network

/**
 * TLS/证书类失败判据（`LoginViewModel.loginErrorMessage` 的 SSL 分支）——
 * commonMain 无 `javax.net.ssl.SSLException` 公共对应型。
 * - androidMain：`e is SSLException` 逐字委托（自签/hostname 不匹配全族命中）；
 * - iosMain：ktor-darwin `DarwinHttpRequestException` 内 NSError 的
 *   `NSURLErrorDomain` TLS 码族（-1200..-1206/-9800 系）判定。
 */
internal expect fun isSslError(e: Throwable): Boolean
