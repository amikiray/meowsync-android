package io.github.aimkiray.meowsync.core.network

import io.ktor.http.URLBuilder
import io.ktor.http.Url
import io.ktor.http.appendPathSegments
import io.ktor.http.takeFrom

/**
 * iOS actual：ktor `URLBuilder` 同构实现——`base` 解析派生、path 段追加、
 * 同序 query 追加、`buildString` 序列化。`StreamUrlResolver` 业务数据全为
 * ASCII 安全集（id/bvid/mid/整数/固定字面量），两编码器输出一致；
 * `host` 按 `HttpUrl.host` 口径小写归一（IDN 边角留待 iOS 实现期校验）。
 * 非法输入/非 http(s) scheme → null（对齐 android `toHttpUrlOrNull` 口径）。
 */
internal actual fun platformHttpUrlBuilder(base: String): HttpUrlBuilder? =
    runCatching { Url(base) }.getOrNull()
        ?.takeIf {
            it.host.isNotBlank() &&
                (it.protocolOrNull?.name.equals("http", ignoreCase = true) ||
                    it.protocolOrNull?.name.equals("https", ignoreCase = true))
        }
        ?.let(::KtorHttpUrlBuilder)

private class KtorHttpUrlBuilder(url: Url) : HttpUrlBuilder {
    private val delegate = URLBuilder(url)

    override val host: String = url.host.lowercase()

    override fun addPathSegments(segments: String): HttpUrlBuilder =
        apply {
            delegate.appendPathSegments(segments.split('/').filter { it.isNotEmpty() })
        }

    override fun addPathSegment(segment: String): HttpUrlBuilder =
        apply { delegate.appendPathSegments(listOf(segment), encodeSlash = true) }

    override fun addQueryParameter(name: String, value: String): HttpUrlBuilder =
        apply { delegate.parameters.append(name, value) }

    override fun build(): String = delegate.buildString()
}

/**
 * iOS actual：ktor `Url` 同构读面——`port` 为生效端口（specifiedPort ?:
 * protocol.defaultPort），`user`/`password` null 归一 ""；`resolve` 经
 * `URLBuilder.takeFrom` 相对引用合并（RFC 3986 路径归并与 okhttp
 * `HttpUrl.resolve` 同口径——img-proxy 幂等闸只消费 `/`-起头相对形
 * 与已绝对形）。非 http(s)/host 空 → null（对齐 `toHttpUrlOrNull`）。
 */
internal actual fun platformParseHttpUrl(url: String): ParsedHttpUrl? =
    runCatching { Url(url) }.getOrNull()
        ?.takeIf {
            it.host.isNotEmpty() &&
                (it.protocolOrNull?.name.equals("http", ignoreCase = true) ||
                    it.protocolOrNull?.name.equals("https", ignoreCase = true))
        }
        ?.let(::KtorParsedUrl)

private class KtorParsedUrl(private val url: Url) : ParsedHttpUrl {
    override val scheme: String get() = url.protocol.name
    override val host: String get() = url.host.lowercase()
    override val port: Int get() = url.port
    override val username: String get() = url.user.orEmpty()
    override val password: String get() = url.password.orEmpty()
    override val encodedPath: String get() = url.encodedPath

    override fun queryParameter(name: String): String? = url.parameters[name]

    override fun isDefaultPort(): Boolean = url.port == url.protocol.defaultPort

    override fun resolve(link: String): ParsedHttpUrl? =
        runCatching { URLBuilder(url).takeFrom(link).build() }.getOrNull()
            ?.takeIf { it.host.isNotEmpty() }
            ?.let(::KtorParsedUrl)

    override fun urlString(): String = url.toString()
}
