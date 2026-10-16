package io.github.aimkiray.meowsync.core.network

/**
 * okhttp `HttpUrl.Builder` 的 KMP 窄桥——`StreamUrlResolver` URL 构建缝
 *（`base.newBuilder().addPathSegments/.addQueryParameter` 链的公共等价物）。
 *
 * - androidMain actual 直委 `HttpUrl.newBuilder()`——URL 序列化/编码产出
 *   与搬迁前逐字节等价（与 `platformCoverFileUrl` 同一路数）；
 * - iosMain actual 为 ktor `URLBuilder` 同构实现（path 段追加 + 同序 query；
 *   本处业务数据全为 ASCII 安全集，两编码器输出一致——异构字符边角为 iOS
 *   实现期校验项）。
 */
internal interface HttpUrlBuilder {
    /** 已归一 host（`HttpUrl.host` 口径——小写/IDN 归一，cacheKey host 段用） */
    val host: String

    /** `'/'` 分段追加（`addPathSegments("a/b")` → 两段） */
    fun addPathSegments(segments: String): HttpUrlBuilder

    /** 单段追加（段内字符按 path-segment 规则编码） */
    fun addPathSegment(segment: String): HttpUrlBuilder

    fun addQueryParameter(name: String, value: String): HttpUrlBuilder

    /** 序列化终串（`HttpUrl.build().toString()` 等价） */
    fun build(): String
}

/**
 * `base` 解析 + builder 派生；非法/非 http(s) → null（android 口径
 * `toHttpUrlOrNull() == null`）。`ServerUrlProvider.currentHttpUrlString()`
 * 的产物重解析必成（实现侧已归一），null 等价「无可用 base」。
 */
internal expect fun platformHttpUrlBuilder(base: String): HttpUrlBuilder?

/**
 * 已解析 http(s) URL 的只读视图——`proxiedCoverUrl`/`isProxiedImg`（封面
 * img-proxy 归一）对 okhttp `HttpUrl` 读面（scheme/host/port/userinfo/
 * encodedPath/query/resolve）的 KMP 窄桥。
 *
 * - androidMain actual：`HttpUrl` 直委——`port` 为生效端口、
 *   `isDefaultPort` = `port == HttpUrl.defaultPort(scheme)`、
 *   `resolve` = `HttpUrl.resolve` 逐字语义；
 * - iosMain actual：ktor `Url` 同构映射（`user`/`password` null→""、
 *   `port` 生效端口 = specifiedPort ?: protocol.defaultPort、
 *   `resolve` 经 `URLBuilder.takeFrom` 相对引用合并）。
 */
internal interface ParsedHttpUrl {
    /** scheme 小写（http/https——解析入口已滤他 scheme） */
    val scheme: String

    /** 归一 host（`HttpUrl.host` 口径——小写） */
    val host: String

    /** 生效端口（显式端口或 scheme 默认端口） */
    val port: Int

    /** userinfo 用户名（缺省 ""） */
    val username: String

    /** userinfo 密码（缺省 ""） */
    val password: String

    /** 已编码 path（`/` 起头） */
    val encodedPath: String

    /** 单值 query 参数（解码后；无此键 → null） */
    fun queryParameter(name: String): String?

    /** 生效端口 == scheme 默认端口（http=80/https=443） */
    fun isDefaultPort(): Boolean

    /** `HttpUrl.resolve(link)` 等价——相对引用按本 URL 解析；解析失败 → null */
    fun resolve(link: String): ParsedHttpUrl?

    /** `HttpUrl.toString()` 等价序列化终串 */
    fun urlString(): String
}

/**
 * 绝对 http(s) URL 解析（android 口径 `toHttpUrlOrNull()`——非 http(s)
 * scheme/非法串 → null；协议相对 `//host` 不在此升格，调用方自补 scheme）。
 */
internal expect fun platformParseHttpUrl(url: String): ParsedHttpUrl?
