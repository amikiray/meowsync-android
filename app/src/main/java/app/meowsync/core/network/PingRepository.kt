package app.meowsync.core.network

import app.meowsync.core.model.PingResponse
import java.io.IOException
import java.net.SocketTimeoutException
import javax.inject.Inject
import javax.net.ssl.SSLException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * §4.3 探活结果契约——供 UI 区分失败归因（TLS/超时/不可达/HTTP 错误）。
 * 成功仅当 HTTP 2xx 且 body `{"ok":true}`。
 */
sealed interface PingResult {
    data object Ok : PingResult

    sealed interface Fail : PingResult {
        /** 入参非合法 http(s) URL（仅 rawUrl 重载可产出） */
        data object InvalidUrl : Fail

        /** 连接/读写超时（SocketTimeoutException） */
        data object Timeout : Fail

        /** TLS 握手或证书校验失败（SSLException 族，含自签/hostname 不匹配） */
        data object Tls : Fail

        /** DNS 失败/连接拒绝/网络不可达等其余 IO 失败 */
        data object Unreachable : Fail

        /** 服务端有响应但非 2xx */
        data class Http(val code: Int) : Fail

        /** 2xx 但 body 断言失败（ok!=true 或解析失败——疑似非 meowsync 服务） */
        data object BadResponse : Fail
    }
}

/**
 * §4.3 健康检查：`GET /ping` 在服务端根级豁免、**不随 base-path 前缀挂载**，
 * 故不走 Retrofit——裸 OkHttp 调 `scheme://host[:port]/ping`（剥离用户路径前缀）。
 * 不吞 CancellationException（取消正常向上传播）。
 */
class PingRepository @Inject constructor(
    private val client: OkHttpClient,
    private val json: Json,
) {
    suspend fun ping(base: HttpUrl): PingResult = withContext(Dispatchers.IO) {
        val url = base.newBuilder()
            .encodedPath("/ping")
            .encodedQuery(null)
            .fragment(null)
            .build()
        try {
            client.newCall(Request.Builder().url(url).get().build()).execute().use { resp ->
                when {
                    !resp.isSuccessful -> PingResult.Fail.Http(resp.code)
                    bodyOk(resp.body?.string()) -> PingResult.Ok
                    else -> PingResult.Fail.BadResponse
                }
            }
        } catch (e: IOException) {
            classifyPingFailure(e)
        }
    }

    suspend fun ping(rawUrl: String): PingResult =
        rawUrl.toHttpUrlOrNull()?.let { ping(it) } ?: PingResult.Fail.InvalidUrl

    private fun bodyOk(body: String?): Boolean = runCatching {
        body?.let { json.decodeFromString<PingResponse>(it).ok } == true
    }.getOrDefault(false)
}

/**
 * IOException → 探活失败归因（SocketTimeoutException、SSLException 均为其子类，
 * 先判更具体的子类）。internal 供单测用合成异常直接断言映射。
 */
internal fun classifyPingFailure(e: IOException): PingResult.Fail = when (e) {
    is SocketTimeoutException -> PingResult.Fail.Timeout
    is SSLException -> PingResult.Fail.Tls
    else -> PingResult.Fail.Unreachable
}
