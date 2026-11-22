package io.github.aimkiray.meowsync.core.network

import io.github.aimkiray.meowsync.core.model.PingResponse
import java.io.IOException
import java.net.SocketTimeoutException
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
 * T6c：commonMain `expect class PingRepository` 的 Android 落地——
 * `actual typealias` 使旧 `PingRepository` 引用面（DI/测试构造调用与
 * `ping(base: HttpUrl)` 重载）逐字不失效；本类承载搬迁前的全部实现。
 */
actual typealias PingRepository = OkHttpPingRepository

/**
 * §4.3 健康检查：`GET /ping` 在服务端根级豁免、**不随 base-path 前缀挂载**，
 * 故不走 Retrofit——裸 OkHttp 调 `scheme://host[:port]/ping`（剥离用户路径前缀）。
 * 不吞 CancellationException（取消正常向上传播）。
 */
class OkHttpPingRepository(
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
    is CleartextPolicyException -> PingResult.Fail.CleartextBlocked
    is SocketTimeoutException -> PingResult.Fail.Timeout
    is SSLException -> PingResult.Fail.Tls
    else -> PingResult.Fail.Unreachable
}
