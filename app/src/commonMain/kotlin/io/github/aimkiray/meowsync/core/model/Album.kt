package io.github.aimkiray.meowsync.core.model

import io.github.aimkiray.meowsync.core.util.FlexibleStringIdSerializer
import kotlinx.serialization.Serializable

@Serializable
data class Album(
    @Serializable(with = FlexibleStringIdSerializer::class) val id: String? = null,
    val name: String? = null,
    val picUrl: String? = null,
    @Serializable(with = FlexibleStringIdSerializer::class) val pic_str: String? = null,
)
