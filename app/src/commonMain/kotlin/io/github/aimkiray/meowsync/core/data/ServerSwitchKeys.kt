package io.github.aimkiray.meowsync.core.data

import io.github.aimkiray.meowsync.core.network.platformParseHttpUrl

/**
 * S1 换服判等键——与「实际请求 URL」同一归一口径，而不是平台序列化串逐字比较：
 * - scheme / host 小写（`ParsedHttpUrl.host` 两侧 actual 均按 okhttp
 *   `HttpUrl.host` 口径归一，iOS actual 显式 `lowercase()`）；
 * - 默认端口折叠（http:80 / https:443）——显式与省略等价；
 * - base path 去掉**一个**尾斜杠，与 `MeowSyncTransport.onRequest` 的
 *   `base.encodedPath.removeSuffix("/") + API path` 拼接逐字同口径；
 *   path 前缀层级/大小写原样保留（path 大小写敏感，不折叠）。
 *
 * 复用既有平台解析入口 `platformParseHttpUrl`（android=okhttp `HttpUrl`，
 * iosMain=ktor `Url`），不新造平台归一化实现。非法/非 http(s)/缺 host →
 * null（无法判等，调用方按「不同地址」处理）。
 *
 * 归 core.data 而非 feature.onboarding：`PendingServerSwitchResumer` 的脏
 * 标记卫句与 `OnboardingViewModel` 的换服判等共用同一实现，feature 侧不再
 * 被 core 反向引用。
 */
internal fun serverSwitchKey(url: String?): String? {
    val parsed = url?.takeIf { it.isNotBlank() }?.let { platformParseHttpUrl(it) } ?: return null
    return buildString {
        append(parsed.scheme.lowercase())
        append("://")
        append(parsed.host.lowercase())
        if (!parsed.isDefaultPort()) {
            append(':')
            append(parsed.port)
        }
        // 仅折叠一个尾斜杠（同 removeSuffix("/")）；`/meowsync//` 与
        // `/meowsync` 拼出的请求 URL 不同，键也必须不同
        append(parsed.encodedPath.removeSuffix("/"))
    }
}
