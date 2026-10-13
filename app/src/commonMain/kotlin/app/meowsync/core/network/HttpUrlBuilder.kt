package app.meowsync.core.network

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
