package io.github.aimkiray.meowsync.core.model

import kotlinx.serialization.Serializable

/** §5.2 鉴权模型 */
@Serializable
data class AuthStatusResponse(val code: Int, val data: AuthStatus? = null)

@Serializable
data class AuthStatus(
    val authEnabled: Boolean = false,
    val setupRequired: Boolean = false,
    val authenticated: Boolean = false,
    val username: String? = null,
)

@Serializable
data class CredentialsBody(val username: String, val password: String)

@Serializable
data class AuthUserResponse(val code: Int, val data: AuthUser? = null)

/** login/setup 只回 {username}；/auth/me 才带 role */
@Serializable
data class AuthUser(val username: String, val role: String? = null)

@Serializable
data class AuthMeResponse(val code: Int, val data: AuthUser? = null)

@Serializable
data class ApiErrorBody(val code: Int = 0, val message: String? = null)
