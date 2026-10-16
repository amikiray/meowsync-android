package io.github.aimkiray.meowsync.core.network

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Android actual：`base.toHttpUrlOrNull()` 解析 + `HttpUrl.newBuilder()` 派生——
 * `StreamUrlResolver` 各端点 URL 的序列化/编码产出与搬迁前逐字节等价
 *（`newBuilder()` 继承 base path/query 语义不变；`host` 为 `HttpUrl.host`
 * 归一口径——小写/IDN）。
 */
internal actual fun platformHttpUrlBuilder(base: String): HttpUrlBuilder? =
    base.toHttpUrlOrNull()?.let(::OkHttpHttpUrlBuilder)

private class OkHttpHttpUrlBuilder(url: HttpUrl) : HttpUrlBuilder {
    private val delegate = url.newBuilder()

    /** `HttpUrl.Builder` 无 host 读口——归一 host 自解析产物 `HttpUrl` 保留 */
    override val host: String = url.host

    override fun addPathSegments(segments: String): HttpUrlBuilder =
        apply { delegate.addPathSegments(segments) }

    override fun addPathSegment(segment: String): HttpUrlBuilder =
        apply { delegate.addPathSegment(segment) }

    override fun addQueryParameter(name: String, value: String): HttpUrlBuilder =
        apply { delegate.addQueryParameter(name, value) }

    override fun build(): String = delegate.build().toString()
}

/**
 * Android actual：`HttpUrl` 读面直委——与 common `proxiedCoverUrl`/`isProxiedImg`
 * 引用的 okhttp 语义逐字同构（`port` 生效端口、`defaultPort` 判据、
 * `resolve` 相对引用、`queryParameter` 解码单值）。
 */
internal actual fun platformParseHttpUrl(url: String): ParsedHttpUrl? =
    url.toHttpUrlOrNull()?.let(::OkHttpParsedUrl)

private class OkHttpParsedUrl(private val url: HttpUrl) : ParsedHttpUrl {
    override val scheme: String get() = url.scheme
    override val host: String get() = url.host
    override val port: Int get() = url.port
    override val username: String get() = url.username
    override val password: String get() = url.password
    override val encodedPath: String get() = url.encodedPath

    override fun queryParameter(name: String): String? = url.queryParameter(name)

    override fun isDefaultPort(): Boolean = url.port == HttpUrl.defaultPort(url.scheme)

    override fun resolve(link: String): ParsedHttpUrl? =
        url.resolve(link)?.let(::OkHttpParsedUrl)

    override fun urlString(): String = url.toString()
}
