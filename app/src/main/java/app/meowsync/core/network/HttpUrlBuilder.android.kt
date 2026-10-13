package app.meowsync.core.network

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
