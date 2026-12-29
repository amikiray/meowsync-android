@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package io.github.aimkiray.meowsync.core.playback

import io.github.aimkiray.meowsync.core.network.CredentialScope
import io.github.aimkiray.meowsync.core.network.ServerUrlProvider
import io.github.aimkiray.meowsync.core.network.SessionCookies
import io.github.aimkiray.meowsync.core.network.httpOrigin
import io.github.aimkiray.meowsync.core.network.serverCredentialHeaders
import io.ktor.http.Url
import io.ktor.http.encodedPath
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import platform.Foundation.*

internal fun NSURL.checkedMediaUrl(): Url? {
    if (user != null || password != null) return null
    val raw = absoluteString ?: return null
    val parsed = runCatching { Url(raw) }.getOrNull() ?: return null
    val origin = httpOrigin() ?: return null
    val path = NSURLComponents.componentsWithURL(this, resolvingAgainstBaseURL = true)?.percentEncodedPath ?: return null
    return parsed.takeIf {
        it.user == null && it.password == null && it.httpOrigin() == origin &&
            it.encodedPath.ifEmpty { "/" } == path.ifEmpty { "/" }
    }
}

internal data class IosMediaContext(val base: String?, val generation: Long?) {
    companion object {
        fun capture(server: ServerUrlProvider, cookies: SessionCookies) =
            IosMediaContext(server.currentHttpUrlString(), cookies.generation())
    }
}

/** All iOS producers of the shared resolver cache use one credential boundary. */
internal class IosMediaResolution(
    private val resolver: StreamUrlResolver,
    private val server: ServerUrlProvider,
    private val cookies: SessionCookies,
) {
    private val cacheFence = Mutex()
    private var cacheContext: IosMediaContext? = null

    fun capture() = IosMediaContext.capture(server, cookies)
    fun isCurrent(context: IosMediaContext) = context == capture()

    suspend fun snapshot(
        trackId: String,
        context: IosMediaContext,
        forceRefresh: Boolean = false,
    ): StreamUrlResolver.ResolveSnapshot = cacheFence.withLock {
        check(isCurrent(context)) { "Media resolution context changed" }
        if (cacheContext != context) {
            resolver.resetStreamUrlCache()
            cacheContext = context
        }
        if (forceRefresh) resolver.invalidateStreamUrls(trackId)
        resolver.resolveEpochSnapshot(trackId).also {
            check(it.baseUrl == context.base && isCurrent(context)) { "Media resolution context changed" }
        }
    }

    suspend fun resolve(
        trackId: String,
        context: IosMediaContext,
        forceRefresh: Boolean = false,
    ): ResolvedStream = try {
        resolver.resolve(snapshot(trackId, context, forceRefresh))
    } catch (_: StreamUrlResolver.StaleResolveSnapshotException) {
        // Re-snapshot once under the same IosMediaContext: if base/cookie generation changed,
        // snapshot() fails closed with "Media resolution context changed"; if only quality/qqLoggedIn/
        // trackEpoch changed mid-probe, resolve cleanly with fresh settings.
        resolver.resolve(snapshot(trackId, context, forceRefresh = false))
    }
}

internal class IosProtectedMediaScope(
    private val server: ServerUrlProvider,
    private val cookies: SessionCookies,
    private val downloadToken: () -> String?,
    private val context: IosMediaContext,
    private val baseUrl: Url,
) {
    val generation = context.generation
    fun isCurrent() = generation != null && context == IosMediaContext.capture(server, cookies)

    fun chain() = Chain()

    internal inner class Chain {
        private val scope = CredentialScope(baseUrl.httpOrigin(), context.base, generation, pinnedLocalhost = false)
        private var hops = 0
        private var currentUrl: Url? = null

        fun enter(target: Url): Map<String, String> {
            check(isCurrent() && hops < 10)
            if (hops == 0) check(target.httpOrigin() == baseUrl.httpOrigin())
            scope.enter(target.httpOrigin())
            hops++
            currentUrl = target
            val headers = if (trusts(target)) {
                serverCredentialHeaders(server, cookies, downloadToken, target.toString())
            } else emptyMap()
            check(isCurrent())
            return headers
        }

        fun expects(target: Url) = currentUrl == target && isCurrent()

        fun trusts(target: Url) = expects(target) && !scope.crossedOrigin &&
            scope.permits(target.httpOrigin(), server.currentHttpUrlString(), cookies.generation())
    }
}
