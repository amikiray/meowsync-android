package app.meowsync.core.network

import app.meowsync.core.model.ApiErrorBody
import java.io.IOException
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import retrofit2.HttpException

/** §6.6 业务/HTTP 统一错误 */
class ApiException(
    val code: Int,            // body.code ?: httpStatus
    override val message: String,
    val httpStatus: Int,
) : IOException(message)

/** HttpException → ApiException：读 errorBody 的 {code,message} */
fun HttpException.toApiException(json: Json): ApiException {
    val parsed = runCatching {
        response()?.errorBody()?.string()?.let { json.decodeFromString<ApiErrorBody>(it) }
    }.getOrNull()
    return ApiException(
        code = parsed?.code?.takeIf { it != 0 } ?: code(),
        message = parsed?.message ?: "HTTP ${code()}",
        httpStatus = code(),
    )
}

/** §6.6 各 repo 统一包装：HttpException → ApiException；IO/超时异常原样透传 */
suspend fun <T> apiCall(json: Json, block: suspend () -> T): T =
    try {
        block()
    } catch (e: HttpException) {
        throw e.toApiException(json)
    }
