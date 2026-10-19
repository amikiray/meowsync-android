@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package io.github.aimkiray.meowsync.core.network

import io.ktor.http.Url
import io.ktor.http.isSecure
import platform.Foundation.NSMutableURLRequest
import platform.Foundation.NSURL
import platform.Foundation.NSURLRequest
import platform.Foundation.setValue

/**
 * iOS 会话凭据请求头清单——Cookie（ms_session）+ x-download-token +
 * Authorization（本仓当前不发 Authorization，列内是防御性收口：防未来
 * Bearer 注入面加入后凭据随 302 跟跳外泄）。跨源剥除点共享本表：
 * 下载传输 delegate 重定向闸、Ktor Darwin `configureRequest` 出站闸
 *（IosMeowSyncNetwork）与净荷轨出站摘帽。
 */
internal val SESSION_CREDENTIAL_HEADERS = listOf("Cookie", "x-download-token", "Authorization")

/**
 * NSURL 生效端口：显式 `:port` 缺省时按 scheme 回落默认（http=80 /
 * https=443，其余 null）——`https://h` 与 `https://h:443` 必须同判。
 */
private fun NSURL.effectivePort(): Int? =
    port?.intValue ?: when (scheme?.lowercase()) {
        "http" -> 80
        "https" -> 443
        else -> null
    }

/**
 * scheme+host+port 三元组同源判据（=「可携会话凭据」域边界）：
 * - host 大小写不敏感；port 按生效端口对齐（隐式默认≡显式默认）；
 * - scheme **必须相等**——任何 scheme 变化都判跨源：https→http 降级使
 *   会话凭据不过明文信道（比 OkHttp `canReuseConnectionFor`（仅
 *   host+port，放行 https→http 凭据跟跳）更严）；
 * - **已知行为：http→https 升级同样判跨源、凭据被剥**。Ktor `HttpRedirect`
 *   自身只拦 `allowHttpsDowngrade=false` 的降级、**放行 http→https 升级**
 *   跟跳，故升级后的请求仍经本判据（scheme 不等）剥 Cookie/
 *   x-download-token/Authorization。表现面是该次 gated GET（downloads/
 *   stream/img-proxy/受护 API）因缺凭据 401 或失败，**不是**会话被删
 *  （会话失效只由 401 + `x-ms-auth: required` 钩子触发）。部署建议：
 *   服务端配置的 base URL 必须是**最终 scheme**，不要依赖升级跳转把
 *   http 入口纠正到 https——这是安全性优先的取舍，不为此放宽闸。
 * - 成员缺失一律跨源（保守收口：判不了的请求不携凭据）。
 * 消费方：下载传输 `willPerformHTTPRedirection` 闸、Ktor 出站闸。
 */
internal fun sameOrigin(a: NSURL?, b: NSURL?): Boolean {
    val schemeA = a?.scheme ?: return false
    val schemeB = b?.scheme ?: return false
    val hostA = a.host ?: return false
    val hostB = b.host ?: return false
    return schemeA.equals(schemeB, ignoreCase = true) &&
        hostA.equals(hostB, ignoreCase = true) &&
        a.effectivePort() == b.effectivePort()
}

/**
 * [sameOrigin] 的 ktor `Url` 基址版（Ktor 出站闸——base 来自服务端配置，
 * `Url.port` 已是含 scheme 默认回落的生效端口）。
 */
internal fun sameOrigin(url: NSURL?, base: Url): Boolean {
    val scheme = url?.scheme ?: return false
    val host = url.host ?: return false
    return scheme.equals(base.protocol.name, ignoreCase = true) &&
        host.equals(base.host, ignoreCase = true) &&
        url.effectivePort() == base.port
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
 * 终链 host == 本仓服务端（`ServerUrlProvider.currentHttpUrlString()` 的
 * host，host-only 口径与 `DownloadTokenInterceptor` 一致）且路径命中媒体/
 * 受护段（`/downloads/`、`*​/img-proxy`（S5 烟测逮缺：下载
 * 封面侧车经 img-proxy 代取须带 ms_session，服务端裸访 401——路径即
 * `/img-proxy` 尾段、无下级子段，故按 `endsWith` 判）、`*​/stream`
 * 覆盖 `file_` 下载流+provider 门控 GET、`RequestPolicies.needsToken`
 * GET 段）→
 * `Cookie: ms_session=…`（`SessionCookies` 同步读，secure/path 匹配口径
 * 不变）+ `x-download-token`（`downloadToken` 读口——iOS 即
 * `KeyValueStore.getString("download_token")`，与 `DownloadTokenStore`
 * 同键载体）。host 不匹配（外部 provider 直链）/未命中门控/非 http(s)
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
    if (!uri.startsWith("http://") && !uri.startsWith("https://")) return emptyMap()
    val base = serverUrlProvider.currentHttpUrlString()
        ?.let { runCatching { Url(it) }.getOrNull() }
        ?: return emptyMap()
    val url = runCatching { Url(uri) }.getOrNull() ?: return emptyMap()
    if (!url.host.equals(base.host, ignoreCase = true)) return emptyMap()
    val path = url.encodedPath
    val segments = path.split('/').filter { it.isNotEmpty() }
    val gated = path.contains("/downloads/") ||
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
