@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package io.github.aimkiray.meowsync.core.network

import io.ktor.http.Url
import platform.Foundation.NSMutableURLRequest
import platform.Foundation.NSURL
import platform.Foundation.NSURLRequest
import platform.Foundation.setValue

internal fun NSURL.httpOrigin(): HttpOrigin? {
    val scheme = scheme?.lowercase() ?: return null
    val host = host ?: return null
    val port = port?.intValue ?: if (scheme == "https") 443 else 80
    return HttpOrigin.of(scheme, host, port)
}

internal fun sameOrigin(a: NSURL?, b: NSURL?): Boolean = a?.httpOrigin()?.let { it == b?.httpOrigin() } == true

internal fun sameOrigin(url: NSURL?, base: Url): Boolean = url?.httpOrigin()?.let { it == base.httpOrigin() } == true

// The native download redirect gate needs the matched Cookie's Path, not only its rendered header.
internal class ScopedCookieHeaders(val cookiePath: String) : AbstractMutableMap<String, String>() {
    private val headers = LinkedHashMap<String, String>()
    override val entries get() = headers.entries
    override fun put(key: String, value: String): String? = headers.put(key, value)
}

/**
 * 请求副本剥除会话凭据——`mutableCopyWithZone(null)` 保留 method/body/
 * 其余头（Range、User-Agent 等续传与内容协商面不动），仅摘除
 * [SESSION_CREDENTIAL_HEADERS]（`setValue(nil)` 即删，头名大小写不敏感）。
 * 未显式设置的 Cookie 由请求自身 cookie 通道携带，副本沿用
 * `httpShouldHandleCookies` 原值——同源透传行为不回归。
 *（自 `IosUrlSessionDownloadTransport` 私有件上提——Ktor 出站闸同用。）
 */
internal fun NSURLRequest.withoutSessionCredentials(): NSURLRequest {
    val sanitized = mutableCopyWithZone(null) as NSMutableURLRequest
    SESSION_CREDENTIAL_HEADERS.forEach {
        sanitized.setValue(null, forHTTPHeaderField = it)
    }
    return sanitized
}

/**
 * 终链头合并——`ResolvedStream.headers`（上游预留位）+ 本次门控注入头
 * （[serverCredentialHeaders] 结果）。
 *
 * 安全边界：AVPlayer/AVURLAsset 的注入头按资产携带、**不经过 Ktor 出站
 * 闸**。因此上游预留位里的 [SESSION_CREDENTIAL_HEADERS] 一律剔除：非 gated
 * 终链（[injected] 空）不得经 AVPlayer 外带上游 Cookie/x-download-token/
 * Authorization（「vault 不注入」保证不被未来上游静默绕过）；gated 终链
 * 只保留本次 [injected] 的门控头，上游同名凭据（含大小写变体）被覆盖而
 * 不叠加。非凭据头（Range/User-Agent 等）原样透传。
 */
internal fun mergeTerminalHeaders(
    upstream: Map<String, String>,
    injected: Map<String, String>,
): Map<String, String> {
    val merged = LinkedHashMap<String, String>(upstream.size + injected.size)
    merged.putAll(injected)
    upstream.forEach { (name, value) ->
        if (SESSION_CREDENTIAL_HEADERS.none { it.equals(name, ignoreCase = true) }) {
            merged[name] = value
        }
    }
    return merged
}

/**
 * S2 定案③ 终链凭据注入的共享实现（自 `IosQueuePlayer.credentialHeaders`
 * 提取，`Phase-4 D1` 起供两条裸 AVFoundation/NSURLSession 路径共用）：
 *
 * 终链与配置的服务端同源，且路径命中媒体/
 * 受护段（`/downloads/`、`*​/img-proxy`（S5 烟测逮缺：下载
 * 封面侧车经 img-proxy 代取须带 ms_session，服务端裸访 401——路径即
 * `/img-proxy` 尾段、无下级子段，故按 `endsWith` 判）、`*​/stream`
 * 覆盖 `file_` 下载流+provider 门控 GET、`RequestPolicies.needsToken`
 * GET 段）→
 * `Cookie: ms_session=…`（`SessionCookies` 同步读，secure/path 匹配口径
 * 不变）+ `x-download-token`（`downloadToken` 读口——iOS 即
 * `KeyValueStore.getString("download_token")`，与 `DownloadTokenStore`
 * 同键载体）。非同源（外部 provider 直链）/未命中门控/非 http(s)
 * → 空表不注入。
 *
 * **`/audio-proxy/` 不入注入门（M2/S2② 定案）**：vault 终链
 * `/audio-proxy/t/<token>` 是路径鉴权公开读——token 在路径里，无头
 * 200/Range 206 可达，会话头对服务端纯冗余；而 AVURLAsset/NSURLSession
 * 的注入头是「按资产/按请求」非「按目标 host」——一旦注入，其后任何
 * 302 跟跳都原样携带。vault 不注入即在源头消掉「公开终链带凭据跳外域」
 * 面（凭据轨 gated 源路径仍由逐跳 delegate 闸守跨源跟跳）。
 */
internal fun serverCredentialHeaders(
    serverUrlProvider: ServerUrlProvider,
    sessionCookies: SessionCookies,
    downloadToken: () -> String?,
    uri: String,
): Map<String, String> {
    if (!uri.startsWith("http://", ignoreCase = true) && !uri.startsWith("https://", ignoreCase = true)) return emptyMap()
    val generation = sessionCookies.generation() ?: return emptyMap()
    val base = serverUrlProvider.currentHttpUrlString()
        ?.let { runCatching { Url(it) }.getOrNull() }
        ?: return emptyMap()
    val url = runCatching { Url(uri) }.getOrNull() ?: return emptyMap()
    val origin = url.httpOrigin() ?: return emptyMap()
    if (origin != base.httpOrigin() || origin != NSURL.URLWithString(uri)?.httpOrigin()) return emptyMap()
    val path = url.encodedPath
    if (!isGatedMediaPath(path)) return emptyMap()
    val cookie = sessionCookies.cookiesForRequest(origin, path).singleOrNull()
    val headers: MutableMap<String, String> = if (cookie != null) ScopedCookieHeaders(cookie.path) else LinkedHashMap(1)
    if (cookie != null) headers["Cookie"] = "${cookie.name}=${cookie.value}"
    downloadToken()?.takeIf { it.isNotBlank() }?.let { headers[DOWNLOAD_TOKEN_HEADER] = it }
    return if (sessionCookies.generation() == generation) headers else emptyMap()
}

internal fun isGatedMediaPath(path: String): Boolean =
    path.contains("/downloads/") || path.endsWith("/img-proxy") || path.endsWith("/stream") ||
        RequestPolicies.needsToken("GET", path.split('/').filter { it.isNotEmpty() })
