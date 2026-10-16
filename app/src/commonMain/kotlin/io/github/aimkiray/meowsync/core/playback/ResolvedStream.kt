package io.github.aimkiray.meowsync.core.playback

/**
 * §8.6 懒解析产物：`meowsync://resolve/<id>` → 终链。
 * `uri` 为 http(s)/file 终链；`headers`/`mimeHint` 预留（v1 所有终链均无需附加头）。
 */
data class ResolvedStream(
    val uri: String,
    val mimeHint: String? = null,
    val headers: Map<String, String> = emptyMap(),
)
