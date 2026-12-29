@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package io.github.aimkiray.meowsync.core.download

import io.github.aimkiray.meowsync.core.network.ScopedCookieHeaders
import io.github.aimkiray.meowsync.core.network.cookiePathMatches
import io.github.aimkiray.meowsync.core.network.httpOrigin
import io.github.aimkiray.meowsync.core.network.sameOrigin
import io.github.aimkiray.meowsync.core.network.withoutSessionCredentials
import io.ktor.http.Url
import io.ktor.http.encodedPath
import platform.Foundation.NSHTTPURLResponse
import platform.Foundation.NSLock
import platform.Foundation.NSMutableURLRequest
import platform.Foundation.NSURL
import platform.Foundation.NSURLRequest
import platform.Foundation.NSURLProtocol
import platform.Foundation.NSURLSession
import platform.Foundation.NSURLSessionTask
import platform.Foundation.setValue
import platform.Foundation.valueForHTTPHeaderField

/** The background daemon never receives session headers, even if a caller supplies them. */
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
    if (!forDaemon) {
        credentialHeaders.forEach { (k, v) -> request.setValue(v, forHTTPHeaderField = k) }
        (credentialHeaders as? ScopedCookieHeaders)?.let {
            NSURLProtocol.setProperty(it.cookiePath, forKey = COOKIE_PATH, inRequest = request)
        }
    }
    return request
}

private const val COOKIE_PATH = "MeowSync.SessionCookiePath"
private const val CLEAN_REDIRECT_CHAIN = "MeowSync.CleanRedirectChain"

internal fun NSURLSessionTask.hasCrossedOrigin(): Boolean =
    taskDescription == CLEAN_REDIRECT_CHAIN

internal fun stripRedirectSessionCredentials(
    session: NSURLSession,
    task: NSURLSessionTask,
    willPerformHTTPRedirection: NSHTTPURLResponse,
    newRequest: NSURLRequest,
    stateLock: NSLock,
    transfersFor: (NSURLSession) -> HashMap<ULong, IosDownloadTransfer>,
    completionHandler: (NSURLRequest?) -> Unit,
) {
    val original = task.originalRequest
    val transfer = stateLock.locked { transfersFor(session)[task.taskIdentifier] }
        ?.takeIf { !it.isDownloadTask && sameTaskIdentity(it.task, task) }
    val originalUrl = original?.URL ?: transfer?.let { NSURL.URLWithString(it.requestUrl) }
    val source = willPerformHTTPRedirection.URL
    val crossesOrigin = !sameOrigin(originalUrl, newRequest.URL) || !sameOrigin(source, newRequest.URL)
    if (crossesOrigin) {
        task.taskDescription = CLEAN_REDIRECT_CHAIN
        transfer?.withTransferLock { transfer.crossedOrigin = true }
    }
    val next = runCatching {
        cleanDownloadRedirect(original, source, newRequest, task.taskDescription == CLEAN_REDIRECT_CHAIN)
    }.getOrNull()
    completionHandler(next)
}

/** Once the foreground task leaves its origin it may follow a CDN, but cannot resurrect copied headers. */
internal fun cleanDownloadRedirect(
    original: NSURLRequest?,
    source: NSURL?,
    newRequest: NSURLRequest,
    crossedOrigin: Boolean,
): NSURLRequest? {
    val target = newRequest.URL ?: return null
    val origin = target.httpOrigin() ?: return null
    if (origin.scheme == "http" && !sameOrigin(source, target)) return null
    if (crossedOrigin || !sameOrigin(original?.URL, target) || !sameOrigin(source, target)) {
        return newRequest.withoutSessionCredentials()
    }
    val cookiePath = original?.let { NSURLProtocol.propertyForKey(COOKIE_PATH, inRequest = it) as? String }
    val targetPath = target.absoluteString?.let { Url(it).encodedPath }
    val cookie = if (cookiePath != null && targetPath != null && cookiePathMatches(targetPath, cookiePath)) {
        original?.valueForHTTPHeaderField("Cookie")
    } else null
    return (newRequest.mutableCopyWithZone(null) as NSMutableURLRequest).apply {
        setValue(cookie, forHTTPHeaderField = "Cookie")
    }
}
