package io.github.aimkiray.meowsync.core.network

/**
 * SPEC §6.6 会话失效标记头名——响应 `x-ms-auth: required` 判会话失效。
 *（自 `OkHttpDownloader`/`SessionExpiryInterceptor`/`MeowSyncTransport`/
 * iOS `IosUrlSessionDownloadTransport` 四处同值私有常量上提，F-01 去重；
 * iOS 副本下批随该文件收敛波次再接。）
 */
internal const val SESSION_AUTH_HEADER = "x-ms-auth"

private const val SESSION_AUTH_REQUIRED = "required"

/**
 * §6.6 会话失效标记统一谓词：`x-ms-auth` 响应头的**值**是否为
 * `required`（大小写不敏感，头名查询大小写不敏感由各传输层保证）。
 * 头值取用归调用侧——okhttp `Response.header()` / ktor
 * `HttpResponse.headers[]` / `NSHTTPURLResponse.valueForHTTPHeaderField`
 * 三个取口各依其 API，本谓词只收值语义。
 *
 * SPEC §6.6 仅 `401 + x-ms-auth: required` 判会话失效：`code == 401`
 * 合取归调用侧（SessionExpiryInterceptor/MeowSyncTransport 显式与取）；
 * 下载传输只提取标记置 `authMarked`，归因在引擎 `errorReason`。
 */
internal fun isSessionAuthMarked(headerValue: String?): Boolean =
    headerValue.equals(SESSION_AUTH_REQUIRED, ignoreCase = true)
