package io.github.aimkiray.meowsync.core.network

import io.github.aimkiray.meowsync.core.model.ApiErrorBody
import io.github.aimkiray.meowsync.core.util.JsonUtil
import io.ktor.client.HttpClient
import io.ktor.client.HttpClientConfig
import io.ktor.client.engine.HttpClientEngineConfig
import io.ktor.client.engine.HttpClientEngineFactory
import io.ktor.client.network.sockets.ConnectTimeoutException
import io.ktor.client.network.sockets.SocketTimeoutException
import io.ktor.client.plugins.HttpRequestTimeoutException
import io.ktor.client.plugins.HttpResponseValidator
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.api.SendingRequest
import io.ktor.client.plugins.api.createClientPlugin
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.plugins.cookies.CookiesStorage
import io.ktor.client.plugins.logging.DEFAULT
import io.ktor.client.plugins.logging.Logger
import io.ktor.client.plugins.timeout
import io.ktor.client.statement.bodyAsText
import io.ktor.client.statement.request
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.Url
import io.ktor.http.encodedPath
import io.ktor.http.isSuccess
import io.ktor.http.parseServerSetCookieHeader
import io.ktor.http.renderCookieHeader
import io.ktor.serialization.kotlinx.json.json
import io.ktor.util.AttributeKey
import kotlinx.coroutines.CancellationException
import kotlinx.io.IOException
import kotlinx.serialization.decodeFromString

/**
 * §6.7 占位 host——与 `BaseUrlInterceptor.PLACEHOLDER_HOST` 同值（该文件
 * 滞留 androidMain 供 okhttp 链使用，两处字面量须保持一致）。
 */
internal const val PLACEHOLDER_HOST = "meowsync.invalid"
private val REDIRECT_FOLLOW_CODES = setOf(301, 302, 303, 307, 308)

/**
 * Ktor 传输层行为配置——对照 Interceptors.kt 各拦截器的入参逐字段复刻：
 * - [baseUrl]：当前 serverUrl 读口（占位 host 请求按其重写；`null` = 未配置，
 *   命中占位 host 时抛 IOException，与 BaseUrlInterceptor 同语义）
 * - [downloadToken]：`x-download-token` 读口（§4.9，缺省/空白不注入）
 * - [cookieStorage]：每跳按 origin 读写 `ms_session`（共享 SessionCookies 内胆）
 * - [onSessionExpired]：401+`x-ms-auth: required` 触发（同 SessionExpiryInterceptor）
 * - [onHttpError]：非 2xx 的 {code,message} 诊断钩子（peek 语义——读 body 后即抛）
 * - [onServerContact]/[onServerFailure]：可达性记账（同 ServerContactInterceptor，
 *   仅 server host:port、/ping 豁免、IO 失败才记账、取消不记账）
 * - [nowMs]：时钟注入（`_t` 注入与 cookie 过期判定；平台层提供）
 * - [requestLogging]：DEBUG 请求日志只记录方法及 origin，不记录路径或 query。
 */
class MeowSyncClientConfig(
    val baseUrl: () -> String?,
    val userAgent: String,
    val cookieStorage: CookiesStorage,
    val downloadToken: () -> String? = { null },
    val nowMs: () -> Long,
    val onSessionExpired: () -> Unit = {},
    val onHttpError: ((status: Int, error: ApiErrorBody?) -> Unit)? = null,
    val onServerContact: (host: String, port: Int) -> Unit = { _, _ -> },
    val onServerFailure: () -> Unit = {},
    val requestLogging: Boolean = false,
    internal val pinnedLocalhost: Boolean = false,
)

private val CREDENTIAL_SCOPE = AttributeKey<CredentialScope>("meowsync-credential-scope")

/** PingRepository 探活固定打根级 /ping（剥离 base-path 前缀，恒等此值）——可达性记账豁免 */
private const val PING_PATH = "/ping"

/**
 * §6.4b UI 直等档豁免标记——`MeowSyncApi.neteaseApi(exemptUiRequestTimeout=true)`
 * 置位：下载侧侧车取数等非 UI 直等调用跳过 [RequestPolicies.requestTimeoutForPath]
 * 判定（§6.4 socket 档不受影响）。属性随 builder 传递、不上 wire；UI 直等
 * 调用缺省不置位，矩阵照旧。
 */
internal val EXEMPT_UI_REQUEST_TIMEOUT =
    AttributeKey<Boolean>("meowsync-exempt-ui-request-timeout")

private fun parseBaseUrl(raw: String): Url? = runCatching { Url(raw) }.getOrNull()

/** host+port 精确匹配（对齐 ServerContactInterceptor 口径）；Url.port 为生效端口 */
private fun Url.sameServerAs(base: Url): Boolean =
    normalizeHost(host) == normalizeHost(base.host) && port == base.port

/**
 * 取消判定（对应基线 `!call.isCanceled()` 豁免）：
 * - cause 链含 [CancellationException]——协程取消在途请求（Ktor/OkHttp 引擎实测
 *   传播 JobCancellationException）
 * - 链上 IOException("Canceled")——okhttp `call.cancel()` 的表面形态
 *   （engine.close、底层取消等不经协程 job 取消的路径仍会以它上报）
 * - 链上平台引擎私有取消形态（[isPlatformCancellation]）——Darwin 端
 *   NSURLSession 非协程 task 级取消表面化为 `DarwinHttpRequestException`
 *  （IOException、message≠"Canceled"），漏判即被下方失败记账误计失联；
 *   Android 恒 false 无扩展面
 */
private fun Throwable.isCancellation(): Boolean =
    generateSequence(this) { it.cause }.any {
        it is CancellationException ||
            (it is IOException && it.message == "Canceled") ||
            isPlatformCancellation(it)
    }

/**
 * §6.1 装配（Ktor 版——对照 buildOkHttpClient 拦截链逐环复刻）：
 * ContentNegotiation（JsonUtil.json）→ HttpTimeout（10s 连/30s socket 读写；
 *   客户端级不设 requestTimeout 总时限——长任务路径合法，总硬截止只按
 *   §6.4b 矩阵落在 UI 直等路径上，见 onRequest）→
 * MeowSyncTransport：占位 host 重写 → UA → `_t` 反缓存 → 超时矩阵；
 * 出站每跳校验 URL，按可信 origin 附加 Cookie/token，并剥除 Accept。
 * 响应侧：server host:port 记账 → 非 2xx peek {code,message}（onHttpError）→
 * 401+`x-ms-auth` 会话失效 → 抛 ApiException；IO 失败（非取消、非
 * ApiException）→ onServerFailure；ktor 超时异常族统一翻译为平台
 * SocketTimeoutException。
 * [configure] 供平台层追加引擎配置（Android OkHttp 引擎 socket 超时/重试）。
 */
fun <T : HttpClientEngineConfig> meowSyncHttpClient(
    engine: HttpClientEngineFactory<T>,
    config: MeowSyncClientConfig,
    configure: HttpClientConfig<T>.() -> Unit = {},
): HttpClient = HttpClient(engine) {
    install(ContentNegotiation) { json(JsonUtil.json) }
    // 客户端级不设 requestTimeoutMillis：基线 OkHttp 链只有 read/write/connect
    // 超时，无单请求总时限——ktor 的 requestTimeout 是硬截止（killer job），
    // 全局启用会杀掉慢但持续传数的长请求（import/refresh 600s 档尤甚）。
    // UI 直等路径的 20s 硬顶由 §6.4b 矩阵按路径覆写（onRequest），
    // 引擎侧另有 callTimeout 兜底排队无界（NetworkModule）。
    install(HttpTimeout) {
        connectTimeoutMillis = 10_000
        socketTimeoutMillis = 30_000
    }
    val sessions = config.cookieStorage as? SessionCookiesStorage
    fun credentialGeneration(): Long? = if (sessions == null) 0L else sessions.generation()
    install(createClientPlugin("MeowSyncTransport") {
        onRequest { request, _ ->
            val generation = credentialGeneration()
            val baseUrl = config.baseUrl()
            val base = baseUrl?.let(::parseBaseUrl)
            request.attributes.put(CREDENTIAL_SCOPE, CredentialScope(base?.httpOrigin(), baseUrl, generation, config.pinnedLocalhost))
            val apiPath = if (request.url.host == PLACEHOLDER_HOST) {
                val b = base ?: throw IOException("MeowSync server url not configured")
                val originalPath = request.url.encodedPath
                // 前缀拼接：base 尾斜杠与 API 路径头斜杠归一（同 BaseUrlInterceptor）
                request.url.protocol = b.protocol
                request.url.host = b.host
                request.url.port = b.specifiedPort
                request.url.encodedPath = b.encodedPath.removeSuffix("/") + originalPath
                originalPath
            } else {
                request.url.encodedPath
            }
            // §4.1 UA：每请求覆写（同 UserAgentInterceptor）
            request.headers.set(HttpHeaders.UserAgent, config.userAgent)

            val sameHost = base != null && normalizeHost(request.url.host) == normalizeHost(base.host)
            // §6.3 `_t` 反缓存：GET + 同 host + 非媒体路径（host-only 口径不变）；
            // 已带 `_t` 不重复 append——onRequest 会随重定向/重试的再发送被重跑
            if (request.method == HttpMethod.Get && sameHost &&
                !RequestPolicies.isMediaPath(request.url.encodedPath) &&
                request.url.parameters["_t"] == null
            ) {
                request.url.parameters.append("_t", config.nowMs().toString())
            }
            // §6.4/§6.4b 两矩阵合并为单次 timeout{} 写：Ktor `timeout{}` 每次
            // 整体替换 HttpTimeoutConfig——分写时后写矩阵会整组盖掉先写矩阵
            // 的字段（含把对方已设值清回默认）。当前两表按 RequestPolicies
            // 设计互不相交故无实害，单写从根上消除该回归引信（互斥性另有
            // TimeoutInterceptorTest 双表钉测兜底）。
            // socket 档：§6.4 按路径末段覆写——OkHttp 引擎 socketTimeout→
            // read+writeTimeout，即原 withReadTimeout 语义；
            // requestTimeout 档：§6.4b UI 直等路径的 20s 硬顶（协程级
            // killer，Send 阶段起跑——覆盖引擎 per-host=5 排队+执行全程，
            // 排队无界等待收口）；长任务/媒体路径不命中（RequestPolicies 注释）。
            // 调用方豁免：EXEMPT_UI_REQUEST_TIMEOUT 置位（neteaseApi 的
            // exemptUiRequestTimeout 参数——下载侧侧车等非 UI 直等调用）→
            // 跳过本档判定；socket 档不受影响照常按路径覆写。
            val socketTierMs = RequestPolicies.timeoutForPath(apiPath)
            val requestTierMs =
                if (request.attributes.getOrNull(EXEMPT_UI_REQUEST_TIMEOUT) == true) {
                    null
                } else {
                    RequestPolicies.requestTimeoutForPath(apiPath)
                }
            if (socketTierMs != null || requestTierMs != null) {
                request.timeout {
                    socketTierMs?.let { socketTimeoutMillis = it.toLong() }
                    requestTierMs?.let { requestTimeoutMillis = it.toLong() }
                }
            }
        }
        on(SendingRequest) { request, _ ->
            val url = request.url.build()
            val target = url.httpOrigin()
            val scope = request.attributes[CREDENTIAL_SCOPE]
            scope.enter(target)
            val trusted = scope.permits(target, config.baseUrl(), credentialGeneration())
            // Never persist or replay an arbitrary raw Cookie header; consult the Path/Secure-aware jar per hop.
            request.headers.remove(HttpHeaders.Accept)
            request.headers.remove(HttpHeaders.Cookie)
            if (!trusted || scope.crossedOrigin) SESSION_CREDENTIAL_HEADERS.forEach { request.headers.remove(it) }
            if (trusted) {
                val cookies = config.cookieStorage.get(url)
                if (cookies.isNotEmpty()) request.headers.set(HttpHeaders.Cookie, cookies.joinToString("; ", transform = ::renderCookieHeader))
                if (request.headers[DOWNLOAD_TOKEN_HEADER] == null &&
                    RequestPolicies.needsToken(request.method.value, url.segments)
                ) {
                    config.downloadToken()?.takeIf { it.isNotBlank() }
                        ?.let { request.headers.set(DOWNLOAD_TOKEN_HEADER, it) }
                }
                if (scope.generation != credentialGeneration()) {
                    SESSION_CREDENTIAL_HEADERS.forEach { request.headers.remove(it) }
                }
            }
            if (config.requestLogging) Logger.DEFAULT.log("${request.method.value} ${target?.scheme}://${target?.host}:${target?.port}")
        }
        onClose { config.cookieStorage.close() }
        onResponse { response ->
            val reqUrl = response.request.url
            val base = config.baseUrl()?.let(::parseBaseUrl)
            val scope = response.call.attributes.getOrNull(CREDENTIAL_SCOPE)
            val trusted = scope?.permits(reqUrl.httpOrigin(), config.baseUrl(), credentialGeneration()) == true
            if (trusted) {
                response.headers.getAll(HttpHeaders.SetCookie).orEmpty().forEach { line ->
                    val cookie = runCatching { parseServerSetCookieHeader(line) }.getOrNull() ?: return@forEach
                    val generation = scope.generation
                    if (sessions != null && generation != null) sessions.addCookie(reqUrl, cookie, generation)
                    else config.cookieStorage.addCookie(reqUrl, cookie)
                }
            }
            // 可达性记账：server host:port 任意 HTTP 响应（含 4xx/5xx——活着），/ping 豁免
            if (base != null && reqUrl.sameServerAs(base) && reqUrl.encodedPath != PING_PATH) {
                config.onServerContact(reqUrl.host, reqUrl.port)
            }
            val status = response.status
            val willFollowRedirect = (response.request.method == HttpMethod.Get || response.request.method == HttpMethod.Head) &&
                status.value in REDIRECT_FOLLOW_CODES &&
                response.headers[HttpHeaders.Location] != null
            // 仅 Ktor HttpRedirect 实际会跟随的 GET/HEAD 3xx 与 304 Not Modified（Coil 条件缓存重校验）豁免；
            // 其余非 2xx 均归一为 ApiException
            if (!status.isSuccess() && !willFollowRedirect && status != HttpStatusCode.NotModified) {
                val error = try {
                    response.bodyAsText()
                        .takeIf { it.isNotBlank() }
                        ?.let { JsonUtil.json.decodeFromString<ApiErrorBody>(it) }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    null
                }
                config.onHttpError?.invoke(status.value, error)
                if (trusted && status.value == 401 &&
                    isSessionAuthMarked(response.headers[SESSION_AUTH_HEADER])
                ) {
                    config.onSessionExpired()
                }
                throw ApiException(
                    code = error?.code?.takeIf { it != 0 } ?: status.value,
                    message = error?.message ?: "HTTP ${status.value}",
                    httpStatus = status.value,
                    retryAfterMs = parseRetryAfterMs(response.headers[HttpHeaders.RetryAfter]),
                )
            }
        }
    })
    // 失败记账：对 server host:port 的 IOException（含超时）→ noteFailure；
    // ApiException 不算失败（已拿到服务端应答、且 onResponse 已记账）。
    // 取消豁免：实测 Ktor/OkHttp 引擎取消在途请求传播的是 JobCancellationException
    //（非 IOException，天然豁免）；engine.close/底层 call.cancel() 等不经协程取消的
    // 路径则以 IOException("Canceled") 表面化；Darwin 同型路径（非协程 task
    // 取消/会话失效/系统掐断）表面化为 DarwinHttpRequestException(NSError -999)——
    // 经 isCancellation 的 isPlatformCancellation 平台钩豁免。
    // 三者均非服务器失联证据，跳过记账。
    // 超时翻译：ktor 引擎超时族（HttpRequestTimeoutException/ConnectTimeoutException）
    // 非 java.net.SocketTimeoutException 子类，而域外消费方（ScreenState/
    // PlaybackErrorHandler/PingRepository）判 java.net.SocketTimeoutException——
    // 在传输边界统一重抛为 expect 工厂 SocketTimeoutException（JVM actual 即
    // java.net.SocketTimeoutException，iOS 为 InterruptedIOException 子类），
    // 携带原 message/cause，使 `is SocketTimeoutException` 判定零适配保真。
    HttpResponseValidator {
        handleResponseExceptionWithRequest { cause, request ->
            val base = config.baseUrl()?.let(::parseBaseUrl)
            val isServerFailure = cause is HttpRequestTimeoutException ||
                (cause is IOException && cause !is ApiException && !cause.isCancellation())
            if (isServerFailure &&
                base != null && request.url.sameServerAs(base) &&
                request.url.encodedPath != PING_PATH
            ) {
                config.onServerFailure()
            }
            when (cause) {
                is HttpRequestTimeoutException -> throw SocketTimeoutException(
                    cause.message ?: "Request timeout", cause,
                )
                is ConnectTimeoutException -> throw SocketTimeoutException(
                    cause.message ?: "Connect timeout", cause,
                )
                else -> Unit
            }
        }
    }
    configure()
}
