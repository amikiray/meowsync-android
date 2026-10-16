package io.github.aimkiray.meowsync.core.network

import io.ktor.http.Url
import io.ktor.http.isSecure

/**
 * S2 定案③ 终链凭据注入的共享实现（自 `IosQueuePlayer.credentialHeaders`
 * 提取，`Phase-4 D1` 起供两条裸 AVFoundation/NSURLSession 路径共用）：
 *
 * 终链 host == 本仓服务端（`ServerUrlProvider.currentHttpUrlString()` 的
 * host，host-only 口径与 `DownloadTokenInterceptor` 一致）且路径命中媒体/
 * 受护段（`/downloads/`、`/audio-proxy/`、`*​/img-proxy`（S5 烟测逮缺：下载
 * 封面侧车经 img-proxy 代取须带 ms_session，服务端裸访 401——路径即
 * `/img-proxy` 尾段、无下级子段，故按 `endsWith` 判）、`*​/stream`
 * 覆盖 `file_` 下载流+provider 门控 GET+vault 终链、`RequestPolicies.needsToken`
 * GET 段）→
 * `Cookie: ms_session=…`（`SessionCookies` 同步读，secure/path 匹配口径
 * 不变）+ `x-download-token`（`downloadToken` 读口——iOS 即
 * `KeyValueStore.getString("download_token")`，与 `DownloadTokenStore`
 * 同键载体）。host 不匹配（外部 provider 直链）/未命中门控/非 http(s)
 * → 空表不注入。
 */
internal fun serverCredentialHeaders(
    serverUrlProvider: ServerUrlProvider,
    sessionCookies: SessionCookies,
    downloadToken: () -> String?,
    uri: String,
): Map<String, String> {
    if (!uri.startsWith("http://") && !uri.startsWith("https://")) return emptyMap()
    val base = serverUrlProvider.currentHttpUrlString()
        ?.let { runCatching { Url(it) }.getOrNull() }
        ?: return emptyMap()
    val url = runCatching { Url(uri) }.getOrNull() ?: return emptyMap()
    if (!url.host.equals(base.host, ignoreCase = true)) return emptyMap()
    val path = url.encodedPath
    val segments = path.split('/').filter { it.isNotEmpty() }
    val gated = path.contains("/downloads/") ||
        path.contains("/audio-proxy/") ||
        path.endsWith("/img-proxy") ||
        path.endsWith("/stream") ||
        RequestPolicies.needsToken("GET", segments)
    if (!gated) return emptyMap()
    val headers = LinkedHashMap<String, String>(2)
    val cookies = sessionCookies.cookiesForRequest(
        host = url.host,
        requestPath = path,
        secureScheme = url.protocol.isSecure(),
    )
    if (cookies.isNotEmpty()) {
        headers["Cookie"] = cookies.joinToString("; ") { "${it.name}=${it.value}" }
    }
    downloadToken()?.takeIf { it.isNotBlank() }?.let { headers["x-download-token"] = it }
    return headers
}
