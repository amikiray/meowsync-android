package app.meowsync.core.network

import app.meowsync.core.model.ApiErrorBody
import app.meowsync.core.util.JsonUtil
import java.util.concurrent.TimeUnit
import kotlinx.serialization.decodeFromString
import okhttp3.Interceptor
import okhttp3.Response

/** §4.1 User-Agent：`MeowSync-Android/<versionName> (Android <sdk>)` */
class UserAgentInterceptor(private val userAgent: String) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response =
        chain.proceed(chain.request().newBuilder().header("User-Agent", userAgent).build())
}

/**
 * §6.3 `_t=<epochMillis>` 反缓存：注入每个 GET API 请求；
 * 媒体/文件流路径豁免——audio-proxy vault、downloads/songs 文件流、
 * bilibili/youtube/qq 的 stream 端点。encodedPath 含 base-path 前缀，
 * 故按路径片段包含判定。
 */
class AntiCacheInterceptor : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        if (request.method != "GET" || isMediaPath(request.url.encodedPath)) {
            return chain.proceed(request)
        }
        val url = request.url.newBuilder()
            .addQueryParameter("_t", System.currentTimeMillis().toString())
            .build()
        return chain.proceed(request.newBuilder().url(url).build())
    }

    companion object {
        fun isMediaPath(encodedPath: String): Boolean =
            encodedPath.contains("/audio-proxy/") ||
                encodedPath.contains("/downloads/songs/") ||
                encodedPath.endsWith("/stream")
    }
}

/** §6.4 超时矩阵：按路径末段覆写 readTimeout；未命中走客户端默认 30s */
class TimeoutOverrideInterceptor : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val timeoutMs = timeoutForPath(chain.request().url.encodedPath)
            ?: return chain.proceed(chain.request())
        return chain.withReadTimeout(timeoutMs, TimeUnit.MILLISECONDS).proceed(chain.request())
    }

    companion object {
        /** 返回覆写值 ms；null = 用客户端默认（30s） */
        fun timeoutForPath(encodedPath: String): Int? {
            val segments = encodedPath.split('/').filter { it.isNotEmpty() }
            val last = segments.lastOrNull()
            val prev = segments.getOrNull(segments.size - 2)
            val prev2 = segments.getOrNull(segments.size - 3)
            return when {
                last == "playlist_detail" || last == "playlist_track_all" -> 120_000
                last == "song_detail" -> 60_000
                last == "song_url" || last == "song_url_v1" -> 90_000
                last == "external" && prev == "lyric" -> 80_000
                last == "import" && prev == "playlists" -> 600_000
                last == "refresh" && prev2 == "playlists" -> 600_000   // /playlists/{id}/refresh
                last == "ping" -> 10_000
                (last == "pull" || last == "push") && prev == "sync" -> 60_000
                else -> null
            }
        }
    }
}

/**
 * §6.6 会话失效：仅 `HTTP 401` + `x-ms-auth: required`（大小写不敏感）触发；
 * 裸 401（如登录密码错）不触发登出。非 2xx 时 peekBody 读 {code,message} 供诊断钩子
 *（peekBody 不消耗流，响应原样回链）。
 */
class SessionExpiryInterceptor(
    private val onSessionExpired: () -> Unit,
    private val onHttpError: ((status: Int, error: ApiErrorBody?) -> Unit)? = null,
) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val response = chain.proceed(chain.request())
        if (!response.isSuccessful) {
            if (onHttpError != null) {
                val error = runCatching {
                    response.peekBody(PEEK_BYTES).string()
                        .takeIf { it.isNotBlank() }
                        ?.let { JsonUtil.json.decodeFromString<ApiErrorBody>(it) }
                }.getOrNull()
                onHttpError.invoke(response.code, error)
            }
            if (response.code == 401 &&
                response.header(AUTH_HEADER).equals(AUTH_REQUIRED, ignoreCase = true)
            ) {
                onSessionExpired()
            }
        }
        return response
    }

    private companion object {
        const val AUTH_HEADER = "x-ms-auth"
        const val AUTH_REQUIRED = "required"
        const val PEEK_BYTES = 1024L * 1024L
    }
}

/**
 * §4.9 写保护头：服务端配置 DOWNLOAD_TOKEN 时，对 downloads、playlists、sync
 * 路由前缀的非 GET/HEAD 请求注入 `x-download-token`。token 缺省时照常请求。
 * （provider 钩子归 U1；写值由 U7 设置页经 DataStore 落到 DownloadTokenStore）
 */
class DownloadTokenInterceptor(private val tokenProvider: () -> String?) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        if (request.method == "GET" || request.method == "HEAD") return chain.proceed(request)
        if (request.header(TOKEN_HEADER) != null) return chain.proceed(request)
        if (request.url.pathSegments.none { it in PROTECTED_SEGMENTS }) return chain.proceed(request)
        val token = tokenProvider()?.takeIf { it.isNotBlank() } ?: return chain.proceed(request)
        return chain.proceed(request.newBuilder().header(TOKEN_HEADER, token).build())
    }

    private companion object {
        const val TOKEN_HEADER = "x-download-token"
        val PROTECTED_SEGMENTS = setOf("downloads", "playlists", "sync")
    }
}
