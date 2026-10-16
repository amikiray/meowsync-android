package io.github.aimkiray.meowsync.core.model

import io.github.aimkiray.meowsync.core.util.FlexibleStringIdSerializer
import kotlinx.serialization.Serializable

@Serializable
data class Artist(
    val name: String? = null,
    // §0 约定：id 类字段传输上可能是数字——按 String 柔性解码
    @Serializable(with = FlexibleStringIdSerializer::class) val id: String? = null,
)
