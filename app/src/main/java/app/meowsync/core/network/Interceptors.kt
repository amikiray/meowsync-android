package app.meowsync.core.network

import app.meowsync.core.model.ApiErrorBody
import app.meowsync.core.util.JsonUtil
import java.io.IOException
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
 * §6.3 `_t=<epochMillis>` 反缓存：注入每个发往当前服务端的 GET API 请求；
 * 媒体/文件流路径豁免——audio-proxy vault、img-proxy 封面代取、
 * downloads/songs 文件流、bilibili/youtube/qq 的 stream 端点。
 * encodedPath 含 base-path 前缀，
 * 故按路径片段包含判定。本拦截器在 BaseUrlInterceptor 之后运行，
 * request.url.host 已是重写后的真实 host；直链（CDN 封面等）host 不匹配即放行。
 */
class AntiCacheInterceptor(private val serverUrlStore: ServerUrlStore) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        if (request.method != "GET" ||
            isMediaPath(request.url.encodedPath) ||
            request.url.host != serverUrlStore.currentHttpUrl()?.host
        ) {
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
                encodedPath.endsWith("/img-proxy") ||
                encodedPath.contains("/img-proxy/") ||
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
                last == "retry" && prev == "match" -> 60_000    // web retryMatch timeout 60s（服务端预算 ~55s）
                last == "lyric-translate" && prev == "ai" -> 240_000   // 服务端翻译 deadline ~150s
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
 * §4.9 写保护头：服务端配置 DOWNLOAD_TOKEN 时注入 `x-download-token`：
 * - 非 GET/HEAD 且路径含 downloads/playlists/sync/song-meta/match/ai 受护段；
 * - GET 且路径末段为 `qq/stream`、`bilibili/stream`（`prefer=best` 档位要求 GET 也带 token）。
 * token 只发给与当前 serverUrl 同 host 的请求（本拦截器在 BaseUrlInterceptor
 * 重写之后运行，request.url.host 已是真实 host；直链 host 不匹配即放行）。
 * token 缺省或请求已自带该头时照常放行。
 * （provider 钩子归 U1；写值由 U7 设置页经 DataStore 落到 DownloadTokenStore）
 */
class DownloadTokenInterceptor(
    private val tokenProvider: () -> String?,
    private val serverUrlStore: ServerUrlStore,
) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        if (request.url.host != serverUrlStore.currentHttpUrl()?.host) return chain.proceed(request)
        if (request.header(TOKEN_HEADER) != null) return chain.proceed(request)
        if (!needsToken(request.method, request.url.pathSegments)) return chain.proceed(request)
        val token = tokenProvider()?.takeIf { it.isNotBlank() } ?: return chain.proceed(request)
        return chain.proceed(request.newBuilder().header(TOKEN_HEADER, token).build())
    }

    private companion object {
        const val TOKEN_HEADER = "x-download-token"
        // 对账服务端 protectedWrite 前缀集（netease-api-server.js）：downloads/
        // playlists/ai/settings/song-meta/match/uploads/lyric-align/sync。
        // 本端写面涉及的全列——"match"=POST /match/retry、"ai"=POST /ai/lyric-translate
        // （DOWNLOAD_TOKEN+无会话部署下裸写恒 401 的同型缺口，连带收口）；
        // settings/uploads/lyric-align 本端无写口端点暂不列，增端点时须同步补段
        val PROTECTED_SEGMENTS = setOf(
            "downloads", "playlists", "sync", "song-meta", "match", "ai",
        )
        val STREAM_TOKEN_OWNERS = setOf("qq", "bilibili")

        fun needsToken(method: String, segments: List<String>): Boolean = when (method) {
            "GET" -> segments.size >= 2 &&
                segments.last() == "stream" &&
                segments[segments.size - 2] in STREAM_TOKEN_OWNERS
            "HEAD" -> false
            else -> segments.any { it in PROTECTED_SEGMENTS }
        }
    }
}

/**
 * 服务器可达性记账（OfflineBanner 数据源 [ServerReachability] 的输入侧）：
 * 仅对发往当前 server host:port 的**用户流量**记账——拿到任意 HTTP 响应（含
 * 4xx/5xx，服务器活着）→ `noteContact(host, port)`（host/port 传 request.url
 * 实拍，不在记账点重读 store——应答到手时 base 或已切换，重读会把旧应答
 * 记到新 host 名下=TOCTOU）；IOException → `noteFailure()`（不直接置 false，
 * 由看门狗探测裁决）。`call.cancel()` 的取消同样抛 `IOException("Canceled")`
 * ——导航取消在途请求等并非服务器失联证据，`isCanceled` 时跳过记账（否则
 * 误清新鲜度+误 poke）。直链（CDN 封面等 host:port 不匹配）与 `/ping` 探活
 * 路径均放行不记账——探活结果由看门狗自身映射，若失败探测再回本拦截器
 * noteFailure→poke→立即重探即成忙等环（ping 走同一 OkHttpClient 链）。
 * 本拦截器在 BaseUrlInterceptor 之后运行，request.url 已是重写后的真实
 * host:port。（口径注记：本处升级为 host+port 精确匹配；AntiCache /
 * DownloadToken 仍维持 host-only 同口径，本批不改它们。）
 */
class ServerContactInterceptor(
    private val serverUrlStore: ServerUrlStore,
    private val reachability: ServerReachability,
) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val base = serverUrlStore.currentHttpUrl()
        if (base == null ||
            request.url.host != base.host ||
            request.url.port != base.port ||
            request.url.encodedPath == PING_PATH
        ) {
            return chain.proceed(request)
        }
        return try {
            chain.proceed(request).also {
                reachability.noteContact(request.url.host, request.url.port)
            }
        } catch (e: IOException) {
            if (!chain.call().isCanceled()) reachability.noteFailure()
            throw e
        }
    }

    private companion object {
        /** PingRepository 探活固定打根级 /ping（剥离 base-path 前缀，恒等此值） */
        const val PING_PATH = "/ping"
    }
}
