@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package io.github.aimkiray.meowsync.core.playback

import io.github.aimkiray.meowsync.core.network.SESSION_AUTH_HEADER
import io.github.aimkiray.meowsync.core.network.SessionCookiesStorage
import io.github.aimkiray.meowsync.core.network.isSessionAuthMarked
import io.ktor.http.Url
import io.ktor.http.parseServerSetCookieHeader
import kotlinx.cinterop.ObjCSignatureOverride
import platform.AVFoundation.AVAssetResourceLoader
import platform.AVFoundation.AVAssetResourceLoaderDelegateProtocol
import platform.AVFoundation.AVAssetResourceLoadingRequest
import platform.darwin.NSObject
import platform.Foundation.*
import platform.UniformTypeIdentifiers.UTType

internal const val PROTECTED_MEDIA_ERROR = "MeowSyncProtectedMedia"
internal const val PROTECTED_MEDIA_AUTH_MARK = "MeowSyncTrustedAuthRequired"

// Foundation may fold multiple Set-Cookie fields; an Expires comma is not followed by a cookie name and '='.
private val SET_COOKIE_SEPARATOR = Regex(",\\s*(?=[!#$%&'*+.^_`|~0-9A-Za-z-]+=)")

private fun mediaError(status: Int = 0, authMarked: Boolean = false, cause: NSError? = null): NSError =
    NSError.errorWithDomain(PROTECTED_MEDIA_ERROR, status.toLong(), when {
        authMarked -> mapOf(PROTECTED_MEDIA_AUTH_MARK to "required")
        cause?.isTransientUrlError() == true -> mapOf(NSUnderlyingErrorKey to
            NSError.errorWithDomain(NSURLErrorDomain, cause.code, null))
        else -> null
    })

internal fun buildProtectedMediaRequest(
    url: NSURL,
    chain: IosProtectedMediaScope.Chain,
    range: IosMediaRange,
    upstream: Map<String, String>,
): NSURLRequest {
    val target = checkNotNull(url.checkedMediaUrl())
    check(!url.pathExtension.equals("m3u8", ignoreCase = true))
    val headers = chain.enter(target)
    return NSMutableURLRequest.requestWithURL(url).apply {
        setHTTPMethod("GET")
        setHTTPShouldHandleCookies(false)
        setValue(range.header, forHTTPHeaderField = "Range")
        setValue("identity", forHTTPHeaderField = "Accept-Encoding")
        if (chain.trusts(target)) {
            upstream.forEach { (name, value) ->
                if (name.equals("User-Agent", true) || name.equals("Accept", true)) setSafeHeader(name, value)
            }
        }
        headers.forEach { (name, value) -> setSafeHeader(name, value) }
        check(chain.expects(target))
    }
}

private fun NSMutableURLRequest.setSafeHeader(name: String, value: String) {
    check(value.none { it < ' ' || it == '\u007f' })
    setValue(value, forHTTPHeaderField = name)
}

/** Both delegate APIs run on the main serial queue; dispose and failure reporting run there too. */
internal class IosProtectedMediaLoader(
    private val opaque: NSURL,
    private val real: NSURL,
    private val credentials: IosProtectedMediaScope,
    private val cookieStorage: SessionCookiesStorage,
    private val stream: ResolvedStream,
) : NSObject(), AVAssetResourceLoaderDelegateProtocol, NSURLSessionDataDelegateProtocol {
    private class Window(
        val loading: AVAssetResourceLoadingRequest,
        val task: NSURLSessionDataTask,
        val chain: IosProtectedMediaScope.Chain,
        val range: IosMediaRange,
        val metadataOnly: Boolean,
    ) {
        var response: IosMediaResponse? = null
        var received = 0L
        var wanted = 0L
    }

    private val windows = mutableMapOf<ULong, Window>()
    private var session: NSURLSession? = null
    private var closed = false

    private fun session(): NSURLSession = session ?: NSURLSession.sessionWithConfiguration(
        NSURLSessionConfiguration.ephemeralSessionConfiguration.apply {
            HTTPShouldSetCookies = false
            HTTPCookieStorage = null
            URLCredentialStorage = null
            URLCache = null
            requestCachePolicy = NSURLRequestReloadIgnoringLocalCacheData
            timeoutIntervalForRequest = 20.0
            timeoutIntervalForResource = 15.0 * 60
        },
        delegate = this,
        delegateQueue = NSOperationQueue.mainQueue,
    ).also { session = it }

    @ObjCSignatureOverride
    override fun resourceLoader(
        resourceLoader: AVAssetResourceLoader,
        shouldWaitForLoadingOfRequestedResource: AVAssetResourceLoadingRequest,
    ): Boolean {
        val loading = shouldWaitForLoadingOfRequestedResource
        if (loading.cancelled || loading.finished) return true
        val data = loading.dataRequest
        val range = if (data == null) IosMediaRange(0, 1) else IosMediaRange.from(
            data.requestedOffset, data.currentOffset, data.requestedLength, data.requestsAllDataToEndOfResource,
        )
        if (closed || loading.request.URL != opaque || !credentials.isCurrent() || range == null) {
            fail(loading)
            return true
        }
        val empty = range.start == range.endExclusive
        if ((empty || data == null) && loading.contentInformationRequest == null) {
            loading.finishLoading()
            return true
        }
        val metadataOnly = empty || data == null
        val networkRange = if (metadataOnly) IosMediaRange(0, 1) else range
        val chain = credentials.chain()
        val task = runCatching { session().dataTaskWithRequest(buildProtectedMediaRequest(real, chain, networkRange, stream.headers)) }.getOrNull()
        if (task == null) {
            fail(loading)
        } else {
            windows[task.taskIdentifier] = Window(loading, task, chain, networkRange, metadataOnly)
            task.resume()
        }
        return true
    }

    @ObjCSignatureOverride
    override fun resourceLoader(resourceLoader: AVAssetResourceLoader, didCancelLoadingRequest: AVAssetResourceLoadingRequest) {
        windows.values.firstOrNull { it.loading == didCancelLoadingRequest }?.let { window ->
            windows.remove(window.task.taskIdentifier)
            window.task.cancel()
        }
    }

    override fun URLSession(
        session: NSURLSession,
        task: NSURLSessionTask,
        willPerformHTTPRedirection: NSHTTPURLResponse,
        newRequest: NSURLRequest,
        completionHandler: (NSURLRequest?) -> Unit,
    ) {
        val window = windows[task.taskIdentifier]
        val next = window?.let {
            runCatching {
                consumeCookies(window, willPerformHTTPRedirection)
                buildProtectedMediaRequest(checkNotNull(newRequest.URL), window.chain, window.range, stream.headers)
            }.getOrNull()
        }
        if (window != null && next == null) finish(window, mediaError())
        completionHandler(next)
    }

    override fun URLSession(
        session: NSURLSession,
        dataTask: NSURLSessionDataTask,
        didReceiveResponse: NSURLResponse,
        completionHandler: (Long) -> Unit,
    ) {
        val window = windows[dataTask.taskIdentifier]
        if (window == null) {
            completionHandler(NSURLSessionResponseCancel)
            return
        }
        val http = didReceiveResponse as? NSHTTPURLResponse
        val target = http?.let { runCatching { consumeCookies(window, it) }.getOrNull() }
        if (http == null || target == null) {
            finish(window, mediaError())
            completionHandler(NSURLSessionResponseCancel)
            return
        }
        val status = http.statusCode.toInt()
        val mime = http.MIMEType?.lowercase() ?: stream.mimeHint?.lowercase()
        val encoding = http.valueForHTTPHeaderField("Content-Encoding")
        val response = if ((encoding == null || encoding.equals("identity", true)) &&
            mime?.contains("mpegurl") != true && mime?.startsWith("multipart/") != true
        ) IosMediaResponse.parse(
            status, window.range, http.valueForHTTPHeaderField("Content-Range")?.trim(),
            http.expectedContentLength, http.valueForHTTPHeaderField("Accept-Ranges")?.trim().equals("bytes", true),
        ) else null
        if (response == null) {
            val auth = window.chain.trusts(target) && isSessionAuthMarked(http.valueForHTTPHeaderField(SESSION_AUTH_HEADER))
            finish(window, mediaError(status.takeIf { it in 400..599 } ?: 0, authMarked = status == 401 && auth))
            completionHandler(NSURLSessionResponseCancel)
            return
        }
        window.response = response
        window.wanted = minOf(response.bodyLength, window.range.endExclusive?.minus(window.range.start) ?: Long.MAX_VALUE)
        window.loading.contentInformationRequest?.apply {
            contentType = mime?.let { UTType.typeWithMIMEType(it)?.identifier } ?: "public.audio"
            contentLength = response.total
            byteRangeAccessSupported = response.seekable
        }
        if (window.metadataOnly || response.eof || window.wanted == 0L) {
            finish(window)
            completionHandler(NSURLSessionResponseCancel)
        } else {
            completionHandler(NSURLSessionResponseAllow)
        }
    }

    private fun consumeCookies(window: Window, response: NSHTTPURLResponse): Url {
        check(!window.loading.cancelled && !window.loading.finished)
        val target = checkNotNull(response.URL?.checkedMediaUrl())
        check(window.chain.expects(target))
        if (window.chain.trusts(target)) {
            response.valueForHTTPHeaderField("Set-Cookie")?.split(SET_COOKIE_SEPARATOR)?.forEach { line ->
                val cookie = runCatching { parseServerSetCookieHeader(line) }.getOrNull() ?: return@forEach
                if (cookie.name == "ms_session" && (!cookie.secure || target.protocol.name == "https") &&
                    (cookie.domain == null || cookie.domain?.removePrefix(".").equals(target.host, true))) {
                    cookieStorage.addCookie(target, cookie, credentials.generation)
                }
            }
        }
        return target
    }

    override fun URLSession(session: NSURLSession, dataTask: NSURLSessionDataTask, didReceiveData: NSData) {
        val window = windows[dataTask.taskIdentifier] ?: return
        if (window.loading.cancelled) {
            finish(window)
            return
        }
        val response = window.response
        val count = didReceiveData.length
        if (!credentials.isCurrent() || response == null || count > (response.bodyLength - window.received).toULong()) {
            finish(window, mediaError())
            return
        }
        val feed = minOf(count, (window.wanted - window.received).toULong())
        window.received += feed.toLong()
        if (feed != 0uL) {
            val bytes = if (feed == count) didReceiveData else didReceiveData.subdataWithRange(NSMakeRange(0uL, feed))
            window.loading.dataRequest?.respondWithData(bytes)
        }
        // A 200 can be intentionally cut short when AV only asked for a prefix.
        if (window.received == window.wanted && window.wanted < response.bodyLength) finish(window)
    }

    override fun URLSession(session: NSURLSession, task: NSURLSessionTask, didCompleteWithError: NSError?) {
        val window = windows[task.taskIdentifier] ?: return
        val complete = credentials.isCurrent() && didCompleteWithError == null &&
            window.response != null && window.received == window.wanted
        finish(window, if (complete) null else mediaError(cause = didCompleteWithError))
    }

    override fun URLSession(session: NSURLSession, didBecomeInvalidWithError: NSError?) {
        if (this.session != session) return
        this.session = null
        windows.values.toList().forEach { finish(it, mediaError(cause = didBecomeInvalidWithError)) }
    }

    override fun URLSession(
        session: NSURLSession,
        didReceiveChallenge: NSURLAuthenticationChallenge,
        completionHandler: (Long, NSURLCredential?) -> Unit,
    ) = handleChallenge(didReceiveChallenge, completionHandler)

    override fun URLSession(
        session: NSURLSession,
        task: NSURLSessionTask,
        didReceiveChallenge: NSURLAuthenticationChallenge,
        completionHandler: (Long, NSURLCredential?) -> Unit,
    ) {
        if (didReceiveChallenge.protectionSpace.authenticationMethod == NSURLAuthenticationMethodServerTrust) {
            completionHandler(NSURLSessionAuthChallengePerformDefaultHandling, null)
            return
        }
        // Reject every HTTP login scheme. Some Foundation paths expose the 401 only here.
        val window = windows[task.taskIdentifier]
        val response = didReceiveChallenge.failureResponse as? NSHTTPURLResponse
        if (window != null && response?.statusCode == 401L) {
            val target = runCatching { consumeCookies(window, response) }.getOrNull()
            if (target != null) finish(window, mediaError(401, authMarked = window.chain.trusts(target) &&
                isSessionAuthMarked(response.valueForHTTPHeaderField(SESSION_AUTH_HEADER))))
        }
        completionHandler(NSURLSessionAuthChallengeCancelAuthenticationChallenge, null)
    }

    private fun handleChallenge(challenge: NSURLAuthenticationChallenge, complete: (Long, NSURLCredential?) -> Unit) {
        val tls = challenge.protectionSpace.authenticationMethod == NSURLAuthenticationMethodServerTrust
        complete(if (tls) NSURLSessionAuthChallengePerformDefaultHandling else NSURLSessionAuthChallengeCancelAuthenticationChallenge, null)
    }

    private fun finish(window: Window, error: NSError? = null) {
        if (windows.remove(window.task.taskIdentifier) == null) return
        if (!window.loading.cancelled && !window.loading.finished) {
            if (error == null) window.loading.finishLoading() else fail(window.loading, error)
        }
        window.task.cancel()
    }

    private fun fail(loading: AVAssetResourceLoadingRequest, error: NSError = mediaError()) {
        loading.finishLoadingWithError(error)
    }

    private fun isCurrent(): Boolean = !closed && credentials.isCurrent()

    // An AV failure without linked loader evidence cannot be attributed to a different loading window.
    fun reportableError(error: NSError?): NSError = if (!isCurrent()) mediaError() else
        error?.underlyingChain()?.firstOrNull { it.domain == PROTECTED_MEDIA_ERROR } ?: mediaError()

    fun dispose() {
        closed = true
        windows.values.toList().forEach { finish(it, mediaError()) }
        session?.invalidateAndCancel()
        session = null
    }
}
