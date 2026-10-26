@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package io.github.aimkiray.meowsync.core.download

import io.github.aimkiray.meowsync.core.network.sameOrigin
import io.github.aimkiray.meowsync.core.network.withoutSessionCredentials
import io.github.aimkiray.meowsync.core.util.iosNsLog
import platform.Foundation.NSHTTPURLResponse
import platform.Foundation.NSLock
import platform.Foundation.NSMutableURLRequest
import platform.Foundation.NSURL
import platform.Foundation.NSURLRequest
import platform.Foundation.NSURLSession
import platform.Foundation.NSURLSessionTask
import platform.Foundation.setValue

// ── 凭据轨出站/跟跳面（自 `IosUrlSessionDownloadTransport` 私有成员逐字
//    提取——唯一差异为 `userAgent`/`stateLock`/`transfersFor` 入参化；
//    注入头序、摘帽兜底、同源判据、日志逐字不变）──

/**
 * 请求构造（S1b）：[credentialHeaders] 由调用点一次算定并兼作分轨谓词；
 * [forDaemon]=true 的净荷轨请求出站再经 `withoutSessionCredentials`
 * 机械摘帽一遍——「daemon 永不持会话凭据」由构造保证（分轨判定已保证
 * 注入表为空，此处防今后注入面回归的双保险）；剥离失败亦无凭据可留，
 * 原件兜底放行。
 */
internal fun buildDownloadRequest(
    url: String,
    resumeFrom: Long,
    credentialHeaders: Map<String, String>,
    forDaemon: Boolean,
    userAgent: String,
): NSURLRequest {
    val nsUrl = NSURL.URLWithString(url)
        ?: throw IllegalArgumentException("malformed url: ${redactUrlForLog(url)}")
    val request = NSMutableURLRequest.requestWithURL(nsUrl)
    request.setValue(userAgent, forHTTPHeaderField = "User-Agent")
    if (resumeFrom > 0) request.setValue("bytes=$resumeFrom-", forHTTPHeaderField = "Range")
    credentialHeaders.forEach { (k, v) -> request.setValue(v, forHTTPHeaderField = k) }
    if (!forDaemon) return request
    return runCatching { request.withoutSessionCredentials() }
        .getOrElse { request }
}

/**
 * S1：跨域重定向凭据门（ObjC selector
 * `URLSession:task:willPerformHTTPRedirection:newRequest:completionHandler:`
 * 的剥离本体——自 SessionDelegate override 逐字提取；[stateLock]/
 * [transfersFor] 为传输态域锁与会话分表回查口，主类持锁实例不变）。
 * 默认实现会把原请求头原样带到重定向目标——服务端 `/stream`、
 * `/audio-proxy/t/<token>` 302 到外部 CDN 时 Cookie/x-download-token
 * 即泄漏给第三方域。判据是 [sameOrigin] scheme+host+port 三元组
 *（S1 加强：原仅 host——同 host 异 scheme 的 https→http 降级与
 * 显式异 port 同属凭据不可携域）；同源重定向原样放行（服务端内部
 * 跳转保会话）。
 * 源侧取证：`willPerformHTTPRedirection.URL`（302 应答所属请求
 * URL，逐跳口径比 `originalRequest` 更准——多跳链上按当前跳源
 * 判定）优先，`task.originalRequest` 次之，`transfersFor(session)`
 * 回查所属会话分表的 requestUrl 兜底；皆不可知按跨域处理
 *（安全优先）。摘除失败时
 * `completionHandler(null)` 取消跟随——302 原文返回由
 * `classifyDownloadResponse` 归 HTTP 3xx 失败，不 crash 不泄漏。
 * S1b：本门只在 sessionFg（前台会话）上真实触发——background
 * 会话恒自动跟跳不回调；净荷轨请求构造期即零凭据（`buildDownloadRequest`
 * 出站摘帽），即使本门在 daemon 上缺席亦无凭据可泄。
 */
internal fun stripRedirectSessionCredentials(
    session: NSURLSession,
    task: NSURLSessionTask,
    willPerformHTTPRedirection: NSHTTPURLResponse,
    newRequest: NSURLRequest,
    stateLock: NSLock,
    transfersFor: (NSURLSession) -> HashMap<ULong, IosDownloadTransfer>,
    completionHandler: (NSURLRequest?) -> Unit,
) {
    val sourceUrl = willPerformHTTPRedirection.URL
        ?: task.originalRequest?.URL
        // T-ROUTE：本门只在 dataTask 上触发——命中 downloadTask transfer
        // 为跨轨撞键，其 requestUrl 不可作同源判据（按跨域兜底处理）。
        // T-GEN 边界：查表止步轨型判据、不做 sameTaskIdentity 本体对拍
        // ——本门仅 sessionFg（前台会话）真触发（bg 恒自动跟跳不回调），
        // fg task 随进程同亡、daemon 不代管不回放其事件，无跨代撞键面；
        // 同代内 taskIdentifier 唯一，键命中即本体相符。与六条数据回调的
        // lookupTransferForTask/claimTransferForCompletion 口径差异记档
        ?: stateLock.locked { transfersFor(session)[task.taskIdentifier] }
            ?.takeUnless { it.isDownloadTask }
            ?.let { NSURL.URLWithString(it.requestUrl) }
    val targetUrl = newRequest.URL
    if (sameOrigin(sourceUrl, targetUrl)) {
        completionHandler(newRequest)
        return
    }
    val sanitized = runCatching { newRequest.withoutSessionCredentials() }
        .onFailure {
            // delegate 回调内 Throwable 逸出 ObjC 边界=crash——改为取消跟随
            iosNsLog("DLTransport: 重定向凭据摘除失败（取消跟随）：${it.message}")
        }
        .getOrNull()
    // 仅记 host+scheme，不落任何凭据值/路径
    iosNsLog(
        "DLTransport: 跨源重定向 " +
            "${sourceUrl?.scheme ?: "?"}://${sourceUrl?.host ?: "?"} -> " +
            "${targetUrl?.scheme ?: "?"}://${targetUrl?.host ?: "?"} " +
            "——${if (sanitized != null) "摘会话凭据头后放行" else "取消跟随"}",
    )
    completionHandler(sanitized)
}
