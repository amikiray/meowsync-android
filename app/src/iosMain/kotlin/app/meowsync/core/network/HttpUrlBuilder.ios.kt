package app.meowsync.core.network

import io.ktor.http.URLBuilder
import io.ktor.http.Url
import io.ktor.http.appendPathSegments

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
            it.protocol.name.equals("http", ignoreCase = true) ||
                it.protocol.name.equals("https", ignoreCase = true)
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
        apply { delegate.appendPathSegments(listOf(segment)) }

    override fun addQueryParameter(name: String, value: String): HttpUrlBuilder =
        apply { delegate.parameters.append(name, value) }

    override fun build(): String = delegate.buildString()
}
