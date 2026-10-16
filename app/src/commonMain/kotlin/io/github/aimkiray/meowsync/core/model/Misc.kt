package io.github.aimkiray.meowsync.core.model

import kotlinx.serialization.Serializable

/** §5.7 杂项响应模型 */
@Serializable
data class QqStatusResponse(val code: Int, val loggedIn: Boolean = false)

@Serializable
data class PingResponse(val ok: Boolean = false)

@Serializable
data class OkResponse(val code: Int)
