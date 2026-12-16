package io.github.aimkiray.meowsync.core.network

/**
 * 当前服务器 base URL 的窄读口（T6c：commonMain `coverUrl` 与 VM 对
 * `ServerUrlStore.currentHttpUrl(): HttpUrl` 的 KMP 桥——`HttpUrl` 是 okhttp
 * 型不能进 common）。
 *
 * androidMain `ServerUrlStore` 接口继承本口并以 `currentHttpUrl()?.toString()`
 * 默认实现——调用面/语义零变（同步读，无存值→null）。
 */
interface ServerUrlProvider {
    /** 当前 server base URL 串（已归一含尾斜杠）；未设置 → null */
    fun currentHttpUrlString(): String?
}

/**
 * §4.5/§8.6 媒体 URL 归一（播放 `StreamUrlResolver` 与下载 `ApiDownloadPlanResolver` 单源共用）：
 * - `/` 开头（非 `//`）→ 拼到 [baseUrl]（含 base-path 前缀，如 `/audio-proxy/t/<token>`）；
 * - `https://` → 原样；
 * - `http://` →
 *   1. [baseUrl] 为 `https://` 且 host 相同、端口为默认 80 或等于 [baseUrl] 端口（反代未透传
 *      `X-Forwarded-Proto` 时服务端回传 `http://<同域名>/audio-proxy/...`）→ 升级到 [baseUrl] 对应 `https://` origin；
 *   2. host 属于已知支持 HTTPS 的网易音频 CDN（`music.126.net` / `*.music.126.net`，默认端口）→
 *      升级为 `https://`（与 `CoverThumbs` 口径对齐，同时满足 Android `OutboundPolicy` 与 iOS ATS）；
 *   3. 其余 `http://`（如局域网 IP 服务）原样透传。
 * - 其他形态判非法（返回 null）。
 */
internal fun resolveAbsoluteMediaUrl(baseUrl: String?, url: String): String? {
    if (url.startsWith("/")) {
        if (url.startsWith("//")) return null
        val base = baseUrl ?: return null
        return base.removeSuffix("/") + url
    }
    if (url.startsWith("https://", ignoreCase = true)) return url
    if (!url.startsWith("http://", ignoreCase = true)) return null
    val parsed = platformParseHttpUrl(url) ?: return url
    if (parsed.username.isNotEmpty() || parsed.password.isNotEmpty()) return url
    val host = parsed.host.lowercase()
    val parsedBase = baseUrl?.let(::platformParseHttpUrl)
    if (parsedBase != null &&
        parsedBase.scheme.equals("https", ignoreCase = true) &&
        host == parsedBase.host.lowercase() &&
        (parsed.isDefaultPort() || parsed.port == parsedBase.port)
    ) {
        return rewriteHttpToHttps(url, host, parsedBase.port, parsedBase.isDefaultPort())
    }
    if (parsed.isDefaultPort() && isHttpsCapableMediaHost(host)) {
        return rewriteHttpToHttps(url, host, port = 443, isDefaultHttpsPort = true)
    }
    return url
}

private fun isHttpsCapableMediaHost(host: String): Boolean =
    host == "music.126.net" || host.endsWith(".music.126.net")

/** Preserve path/query/fragment verbatim to avoid re-encoding signed CDN query parameters. */
private fun rewriteHttpToHttps(
    url: String,
    host: String,
    port: Int,
    isDefaultHttpsPort: Boolean,
): String {
    val afterScheme = url.substring("http://".length)
    val pathStart = afterScheme.indexOfAny(charArrayOf('/', '?', '#'))
    val suffix = if (pathStart >= 0) afterScheme.substring(pathStart) else ""
    val formattedHost = if (':' in host && !host.startsWith("[")) "[$host]" else host
    val portPart = if (isDefaultHttpsPort) "" else ":$port"
    return "https://$formattedHost$portPart$suffix"
}

/**
 * §4.5/§8.6 url 形态归一：委托 [resolveAbsoluteMediaUrl]，保持 `ServerUrlStore.absoluteUrl`
 * 既有调用面不变。
 */
fun ServerUrlProvider.absoluteUrl(url: String): String? =
    resolveAbsoluteMediaUrl(currentHttpUrlString(), url)
