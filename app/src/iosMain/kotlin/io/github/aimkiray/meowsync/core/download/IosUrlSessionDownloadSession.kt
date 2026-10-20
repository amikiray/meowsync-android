@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package io.github.aimkiray.meowsync.core.download

import platform.Foundation.NSOperationQueue
import platform.Foundation.NSURLSession
import platform.Foundation.NSURLSessionConfiguration
import platform.Foundation.NSURLSessionDelegateProtocol

// ── NSURLSession 构造面（自 `IosUrlSessionDownloadTransport` 属性初始化器
//    逐字提取——配置 apply 块、`sessionWithConfiguration` 调用序、delegate/
//    delegateQueue 接线逐位相同；仅 `backgroundSessionIdentifier?.let` 的
//    null 分支留在调用点，净荷轨缺位语义不变）──

/** delegate 回调串行队列（响应→数据→完成序天然成立） */
internal fun newDownloadDelegateQueue(): NSOperationQueue = NSOperationQueue().apply {
    name = "io.github.aimkiray.meowsync.download.urlsession"
    maxConcurrentOperationCount = 1
}

/** 两会话共用配置口径（S1b 提取——与原单会话 apply 块逐位同语义） */
internal fun NSURLSessionConfiguration.applyDownloadPolicy(): NSURLSessionConfiguration = apply {
    // 媒体流不缓存（okhttp 无缓存同口径）；cookie/credential 手动注入
    URLCache = null
    HTTPCookieStorage = null
    HTTPShouldSetCookies = false
    // 离线快速失败——引擎 watcher 恢复后重排（对齐 okhttp 无等待语义）
    waitsForConnectivity = false
}

/**
 * S1b 凭据轨：默认（前台）会话 dataTask——`willPerformHTTPRedirection`
 * 在前台会话上逐跳回调，S1 凭据门实时生效；所有将携带会话凭据的请求
 * 走此轨（`.part`+Range 续传面，android `OkHttpDownloader` 同件）。
 * `backgroundSessionIdentifier` 缺位时本轨即唯一会话（旧语义不变）。
 */
internal fun newForegroundDownloadSession(
    delegate: NSURLSessionDelegateProtocol,
    delegateQueue: NSOperationQueue,
): NSURLSession = NSURLSession.sessionWithConfiguration(
    configuration = NSURLSessionConfiguration.defaultSessionConfiguration()
        .applyDownloadPolicy(),
    delegate = delegate,
    delegateQueue = delegateQueue,
)

/**
 * S1b 净荷轨：后台（daemon 代管）会话 downloadTask——**只接零凭据请求**
 *（daemon 自动跟跳重定向不回调 S1 门；零凭据=结构性无泄面）。
 * `backgroundSessionIdentifier` 缺位为 null（由调用点 `?.let` 兜
 * 底——凭据轨承接全部流量）；杀进程后事件回放经
 * `handleEventsForBackgroundSession` 收口。
 */
internal fun newBackgroundDownloadSession(
    identifier: String,
    delegate: NSURLSessionDelegateProtocol,
    delegateQueue: NSOperationQueue,
): NSURLSession = NSURLSession.sessionWithConfiguration(
    configuration = NSURLSessionConfiguration
        .backgroundSessionConfigurationWithIdentifier(identifier)
        .applyDownloadPolicy(),
    delegate = delegate,
    delegateQueue = delegateQueue,
)
