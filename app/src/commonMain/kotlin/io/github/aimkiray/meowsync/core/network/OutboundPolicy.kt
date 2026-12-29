package io.github.aimkiray.meowsync.core.network

import io.ktor.http.Url
import kotlinx.io.IOException

internal const val DOWNLOAD_TOKEN_HEADER = "x-download-token"
internal val SESSION_CREDENTIAL_HEADERS = listOf("Cookie", DOWNLOAD_TOKEN_HEADER, "Authorization")

internal fun normalizeHost(host: String): String = host.removeSurrounding("[", "]").lowercase()

internal data class HttpOrigin private constructor(val scheme: String, val host: String, val port: Int) {
    companion object {
        fun of(scheme: String, host: String, port: Int): HttpOrigin? {
            val normalized = scheme.lowercase()
            if (normalized != "https" && normalized != "http" || host.isEmpty() || port !in 1..65535) return null
            return HttpOrigin(normalized, normalizeHost(host), port)
        }
    }

    val key: String get() = "$scheme://[$host]:$port"
}

internal fun Url.httpOrigin(): HttpOrigin? = HttpOrigin.of(protocol.name, host, port)

/** Only literal private/loopback addresses; localhost is allowed only with a pinned resolver. */
internal fun HttpOrigin.allowsCleartext(pinnedLocalhost: Boolean = false): Boolean {
    if (pinnedLocalhost && host == "localhost") return true
    if (host == "::1" || host == "0:0:0:0:0:0:0:1") return true
    if (IPV6_ULA.matches(host)) return true
    val octets = host.split('.')
    if (octets.size != 4) return false
    val address = octets.map { part ->
        val n = part.toIntOrNull() ?: return false
        if (n !in 0..255 || n.toString() != part) return false
        n
    }
    return address[0] == 10 || address[0] == 127 ||
        address[0] == 172 && address[1] in 16..31 || address[0] == 192 && address[1] == 168
}

// Parsed HTTP URLs supply IPv6 literals; no link-local, mapped IPv4, zones or DNS names.
private val IPV6_ULA = Regex("f[cd][0-9a-f]{2}:[0-9a-f:]+")

internal class CleartextPolicyException : IOException("Use HTTPS or a private LAN IP address for HTTP")

internal fun checkOutboundHop(target: HttpOrigin?, previous: HttpOrigin?, pinnedLocalhost: Boolean = false) {
    if (target == null || target.scheme == "http" &&
        (!target.allowsCleartext(pinnedLocalhost) || previous != null && target != previous)
    ) throw CleartextPolicyException()
}

/** Per logical call, scoped to its original configured service even if settings change mid-flight. */
internal class CredentialScope(
    private val server: HttpOrigin?,
    private val serverUrl: String?,
    val generation: Long?,
    private val pinnedLocalhost: Boolean,
) {
    private var previous: HttpOrigin? = null
    private var startedAtServer = false
    var crossedOrigin = false
        private set

    fun checkNext(target: HttpOrigin?) = checkOutboundHop(target, previous, pinnedLocalhost)

    fun enter(target: HttpOrigin?) {
        checkNext(target)
        if (previous == null) startedAtServer = target == server
        if (previous != null && previous != target) crossedOrigin = true
        previous = target
    }

    fun permits(target: HttpOrigin?, currentServerUrl: String?, currentGeneration: Long?): Boolean =
        startedAtServer && server != null && target == server && currentServerUrl == serverUrl &&
            generation != null && currentGeneration == generation
}

internal fun cookiePathMatches(requestPath: String, cookiePath: String): Boolean =
    requestPath == cookiePath || requestPath.startsWith(if (cookiePath.endsWith('/')) cookiePath else "$cookiePath/")
