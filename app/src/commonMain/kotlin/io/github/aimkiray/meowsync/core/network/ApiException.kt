package io.github.aimkiray.meowsync.core.network

import io.github.aimkiray.meowsync.core.model.ApiErrorBody
import io.ktor.client.plugins.ResponseException
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import kotlinx.io.IOException
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json

/**
 * §6.6 业务/HTTP 统一错误。
 * 基类用 `kotlinx.io.IOException`——JVM actual 即 java.io.IOException（typealias），
 * 故 Android 侧 `is IOException` 判定（ScreenState/LoginViewModel）语义不变；
 * iOS actual 为 kotlinx-io 自带 IOException（Exception 子类）。
 */
class ApiException(
    val code: Int,            // body.code ?: httpStatus
    override val message: String,
    val httpStatus: Int,
    /**
     * `Retry-After` 响应头（秒→ms 已换算；无头/非数字形 → null）——429/503
     * 限流语义的消费面在 §8.8 播放错误退避链（`transientRetryDelayMs`）。
     */
    val retryAfterMs: Long? = null,
) : IOException(message)

/**
 * `Retry-After` 头 → ms：仅秒数形态（`toLongOrNull` 不解析 HTTP-date——
 * 本仓服务端恒发秒数，外部罕见形落 null 由调用方回退指数退避）。
 */
internal fun parseRetryAfterMs(raw: String?): Long? =
    raw?.trim()?.toLongOrNull()?.coerceAtLeast(0)?.times(1000L)

/**
 * §6.6 各 repo 统一包装：HTTP 非 2xx → ApiException；IO/超时异常原样透传。
 * 传输层（[KtorMeowSyncApi] 所在 client 的响应插件）已在收到非 2xx 时抛出
 * ApiException（{code,message} 已就地解析）；这里的 ResponseException 兜底
 * 仅覆盖绕过插件验证的残余路径（如引擎级 expectSuccess 校验），语义与
 * 旧 `HttpException.toApiException` 一致：code = body.code ?: status。
 */
suspend fun <T> apiCall(json: Json, block: suspend () -> T): T =
    try {
        block()
    } catch (e: ResponseException) {
        throw e.toApiException(json)
    }

/** ResponseException → ApiException：读 response body 的 {code,message} */
suspend fun ResponseException.toApiException(json: Json): ApiException {
    val status = response.status.value
    val parsed = try {
        response.bodyAsText()
            .takeIf { it.isNotBlank() }
            ?.let { json.decodeFromString<ApiErrorBody>(it) }
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (_: Throwable) {
        null
    }
    return ApiException(
        code = parsed?.code?.takeIf { it != 0 } ?: status,
        message = parsed?.message ?: "HTTP $status",
        httpStatus = status,
        retryAfterMs = parseRetryAfterMs(response.headers[HttpHeaders.RetryAfter]),
    )
}
