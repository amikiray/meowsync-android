package io.github.aimkiray.meowsync.core.network

/**
 * TLS/证书类失败判据（`LoginViewModel.loginErrorMessage` 的 SSL 分支）——
 * commonMain 无 `javax.net.ssl.SSLException` 公共对应型。
 * - androidMain：`e is SSLException` 逐字委托（自签/hostname 不匹配全族命中）；
 * - iosMain：ktor-darwin `DarwinHttpRequestException` 内 NSError 的
 *   `NSURLErrorDomain` TLS 码族（-1200..-1206/-9800 系）判定。
 */
internal expect fun isSslError(e: Throwable): Boolean

/**
 * 平台引擎私有取消形态判据（`MeowSyncTransport` `isCancellation` 的补集——
 * 不经协程 job、也不以 okhttp `IOException("Canceled")` 字面量表面化的
 * 取消路径；common 侧对 cause 链逐环调用本钩）：
 * - androidMain：恒 `false`——OkHttp 引擎取消仅经协程 CE 或
 *   `IOException("Canceled")` 表面化，common 两条判据已覆盖；
 * - iosMain：ktor-darwin `DarwinHttpRequestException.origin` 的 NSError
 *   判 `NSURLErrorDomain`+`NSURLErrorCancelled`(-999)——NSURLSession 非
 *   协程 task 级取消（`HttpClient.close`/task cancel/系统掐断）以
 *   IOException 子类、message≠"Canceled" 表面化，漏判即被
 *   `onServerFailure` 误计失联（poke 看门狗即刻重探，探挂即误置不可达）。
 */
internal expect fun isPlatformCancellation(e: Throwable): Boolean
