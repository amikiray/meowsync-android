@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package io.github.aimkiray.meowsync.core.playback

import io.github.aimkiray.meowsync.core.network.ServerUrlProvider
import io.github.aimkiray.meowsync.core.network.SessionCookies
import io.github.aimkiray.meowsync.core.network.SessionCookiesStorage
import io.github.aimkiray.meowsync.core.network.checkOutboundHop
import io.github.aimkiray.meowsync.core.network.httpOrigin
import io.github.aimkiray.meowsync.core.network.isGatedMediaPath
import io.ktor.http.encodedPath
import platform.AVFoundation.AVPlayerItem
import platform.AVFoundation.AVPlayerItemErrorLogEvent
import platform.AVFoundation.AVURLAsset
import platform.AVFoundation.errorLog
import platform.AVFoundation.asset
import platform.AVFoundation.resourceLoader
import platform.Foundation.NSError
import platform.Foundation.NSURL
import platform.Foundation.NSUUID
import platform.darwin.dispatch_get_main_queue

internal class IosPlayerMedia(
    val item: AVPlayerItem,
    val context: IosMediaContext,
    val loader: IosProtectedMediaLoader? = null,
) {
    fun dispose() {
        if (loader == null) return
        (item.asset as? AVURLAsset)?.resourceLoader?.setDelegate(null, queue = null)
        loader.dispose()
    }
}

internal fun buildPlayerItem(
    stream: ResolvedStream,
    serverUrlProvider: ServerUrlProvider,
    sessionCookies: SessionCookies,
    context: IosMediaContext,
    downloadToken: () -> String?,
): IosPlayerMedia {
    check(context == IosMediaContext.capture(serverUrlProvider, sessionCookies)) { "Media resolution context changed" }
    val url = requireNotNull(NSURL.URLWithString(stream.uri)) { "Malformed media URL" }
    fun nativeItem() = IosPlayerMedia(AVPlayerItem.playerItemWithAsset(AVURLAsset(uRL = url, options = null)), context)
    if (url.fileURL) return nativeItem()
    val target = requireNotNull(url.checkedMediaUrl()) { "Invalid HTTP media URL" }
    checkOutboundHop(target.httpOrigin(), previous = null)
    val baseUrl = context.base?.let { NSURL.URLWithString(it)?.checkedMediaUrl() }
    if (baseUrl == null || target.httpOrigin() != baseUrl.httpOrigin() || !isGatedMediaPath(target.encodedPath)) {
        return nativeItem()
    }
    val opaque = checkNotNull(NSURL.URLWithString("meowsync-media://item/${NSUUID().UUIDString}"))
    val loader = IosProtectedMediaLoader(
        opaque, url, IosProtectedMediaScope(serverUrlProvider, sessionCookies, downloadToken, context, baseUrl),
        SessionCookiesStorage(sessionCookies), stream,
    )
    val asset = AVURLAsset(uRL = opaque, options = null)
    asset.resourceLoader.setDelegate(loader, queue = dispatch_get_main_queue())
    return IosPlayerMedia(AVPlayerItem.playerItemWithAsset(asset), context, loader)
}

/** Protected failures come from the actual hop, not AVFoundation's synthetic URL/error log. */
internal fun isTerminalLinkSuspect(media: IosPlayerMedia, error: NSError?): Boolean {
    media.loader?.let { loader ->
        val reported = loader.reportableError(error)
        // Verified session-expiry 401 (x-ms-auth: required) must bypass terminal link self-heal
        // and route straight to reportItemFailure -> SESSION_EXPIRED.
        if (reported.code == 401L && reported.userInfo[PROTECTED_MEDIA_AUTH_MARK] == "required") {
            return false
        }
        return when (reported.code) {
            401L, 403L, 404L -> true
            else -> false
        }
    }
    val item = media.item
    val logStatus = item.errorLog()?.events
        ?.filterIsInstance<AVPlayerItemErrorLogEvent>()
        ?.lastOrNull { it.errorStatusCode > 0 }
        ?.errorStatusCode?.toInt()
    if (logStatus == 401 || logStatus == 403 || logStatus == 404) return true
    val mapped = error?.underlyingChain()
        ?.mapNotNull { it.httpStatusFromUrlErrorCode() }
        ?.firstOrNull()
    return mapped == 401 || mapped == 403 || mapped == 404
}
