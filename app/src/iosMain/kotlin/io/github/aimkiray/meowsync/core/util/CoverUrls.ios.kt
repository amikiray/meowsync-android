package io.github.aimkiray.meowsync.core.util

import io.ktor.http.URLBuilder
import io.ktor.http.Url
import io.ktor.http.appendPathSegments
import io.ktor.http.parameters

/**
 * iOS actual：ktor `URLBuilder` 同构拼接——path 段逐段追加（自动编码）+
 * query 与 android `HttpUrl.newBuilder` 同序；base 非法 → null
 * （android `toHttpUrlOrNull()` 失败 → null 同口径）。
 */
internal actual fun platformCoverFileUrl(base: String, trackId: String, coverV: Long?): String? {
    val builder = runCatching { URLBuilder(Url(base)) }.getOrNull() ?: return null
    builder.appendPathSegments(listOf("downloads", "songs", trackId, "file"), encodeSlash = true)
    builder.parameters.append("playlistId", "local_uploads")
    builder.parameters.append("kind", "cover")
    coverV?.let { builder.parameters.append("v", it.toString()) }
    return builder.buildString()
}
