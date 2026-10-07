package app.meowsync.core.network

import app.meowsync.core.model.PingResponse
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * §4.3 健康检查：`GET /ping` 在服务端根级豁免、**不随 base-path 前缀挂载**，
 * 故不走 Retrofit——裸 OkHttp 调 `scheme://host[:port]/ping`（剥离用户路径前缀）。
 */
class PingRepository @Inject constructor(
    private val client: OkHttpClient,
    private val json: Json,
) {
    suspend fun ping(base: HttpUrl): Boolean = withContext(Dispatchers.IO) {
        val url = base.newBuilder()
            .encodedPath("/ping")
            .encodedQuery(null)
            .fragment(null)
            .build()
        runCatching {
            client.newCall(Request.Builder().url(url).get().build()).execute().use { resp ->
                resp.isSuccessful && runCatching {
                    resp.body?.string()?.let { json.decodeFromString<PingResponse>(it).ok } == true
                }.getOrDefault(false)
            }
        }.getOrDefault(false)
    }

    suspend fun ping(rawUrl: String): Boolean =
        rawUrl.toHttpUrlOrNull()?.let { ping(it) } ?: false
}
