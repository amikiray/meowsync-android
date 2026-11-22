package io.github.aimkiray.meowsync.core.network

import java.io.IOException
import java.net.InetAddress
import java.net.Proxy
import java.util.concurrent.TimeUnit
import okhttp3.Cookie
import okhttp3.Dns
import okhttp3.HttpUrl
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
        /** 判定本体已上提 commonMain `RequestPolicies`；保留限定名入口（调用/测试不变） */
        fun isMediaPath(encodedPath: String): Boolean = RequestPolicies.isMediaPath(encodedPath)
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
        /** 矩阵本体已上提 commonMain `RequestPolicies`；返回覆写值 ms，null = 客户端默认（30s） */
        fun timeoutForPath(encodedPath: String): Int? = RequestPolicies.timeoutForPath(encodedPath)
    }
}

/**
 * §6.6 会话失效：仅 `HTTP 401` + `x-ms-auth: required`（大小写不敏感）触发；
 * 裸 401（如登录密码错）不触发登出。诊断只报告非 2xx 的 HTTP 状态码，不读响应体。
 */
class SessionExpiryInterceptor(
    private val onSessionExpired: () -> Unit,
    private val onHttpError: ((status: Int) -> Unit)? = null,
) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val response = chain.proceed(chain.request())
        if (!response.isSuccessful) {
            onHttpError?.invoke(response.code)
            if (response.code == 401 &&
                isSessionAuthMarked(response.header(SESSION_AUTH_HEADER))
            ) {
                onSessionExpired()
            }
        }
        return response
    }
}

internal fun HttpUrl.httpOrigin(): HttpOrigin? = HttpOrigin.of(scheme, host, port)

internal val LOOPBACK_DNS = Dns { host ->
    if (host == "localhost") listOf(InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)))
    else Dns.SYSTEM.lookup(host)
}

internal fun requireDirectCleartextRoute(chain: Interceptor.Chain) {
    if (!chain.request().url.isHttps && chain.connection()?.route()?.proxy?.type() != Proxy.Type.DIRECT) {
        throw CleartextPolicyException()
    }
}

/** OkHttp application interceptors only run once; this guard runs after Bridge on every wire hop. */
internal class OutboundHopInterceptor(
    private val tokenProvider: () -> String?,
    private val serverUrlStore: ServerUrlStore,
    private val cookies: SessionCookieJar,
) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val scope = request.tag(CredentialScope::class.java) ?: throw CleartextPolicyException()
        val target = request.url.httpOrigin()
        scope.enter(target)
        requireDirectCleartextRoute(chain)
        fun trusted() = scope.permits(target, serverUrlStore.currentHttpUrlString(), cookies.generation())
        val builder = request.newBuilder().removeHeader("Cookie")
        val sendCredentials = trusted()
        if (!sendCredentials || scope.crossedOrigin) SESSION_CREDENTIAL_HEADERS.forEach { builder.removeHeader(it) }
        if (sendCredentials) {
            val cookieHeader = cookies.loadForRequest(request.url).joinToString("; ") { "${it.name}=${it.value}" }
            if (cookieHeader.isNotEmpty()) builder.header("Cookie", cookieHeader)
            if ((scope.crossedOrigin || request.header(DOWNLOAD_TOKEN_HEADER) == null) &&
                RequestPolicies.needsToken(request.method, request.url.pathSegments)
            ) {
                tokenProvider()?.takeIf { it.isNotBlank() }?.let { builder.header(DOWNLOAD_TOKEN_HEADER, it) }
            }
            if (scope.generation != cookies.generation()) {
                SESSION_CREDENTIAL_HEADERS.forEach { builder.removeHeader(it) }
            }
        }
        val response = chain.proceed(builder.build())
        // Reject the next cleartext URL before OkHttp can resolve/connect to it.
        if (response.code in REDIRECT_CODES) {
            try {
                response.header("Location")?.let(request.url::resolve)?.let { url ->
                    val next = url.httpOrigin()
                    scope.checkNext(next)
                    if (next != target && request.method != "GET" && request.method != "HEAD") {
                        throw IOException("Cross-origin write redirect blocked")
                    }
                }
            } catch (e: IOException) {
                response.close()
                throw e
            }
        }
        if (trusted()) {
            try {
                cookies.saveFromResponse(request.url, Cookie.parseAll(request.url, response.headers), scope.generation)
                return response
            } catch (e: Exception) {
                response.close()
                throw e
            }
        }
        return response.newBuilder().removeHeader(SESSION_AUTH_HEADER).build()
    }

    private companion object { val REDIRECT_CODES = setOf(300, 301, 302, 303, 307, 308) }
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
 * host:port；此处只记可达性，不参与凭据授权。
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
