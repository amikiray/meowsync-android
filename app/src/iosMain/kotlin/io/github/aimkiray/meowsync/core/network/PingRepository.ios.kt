package io.github.aimkiray.meowsync.core.network

import io.github.aimkiray.meowsync.core.data.normalizeHttpUrlOrNull
import io.github.aimkiray.meowsync.core.model.PingResponse
import io.ktor.client.HttpClient
import io.ktor.client.engine.darwin.DarwinHttpRequestException
import io.ktor.client.network.sockets.ConnectTimeoutException
import io.ktor.client.network.sockets.SocketTimeoutException
import io.ktor.client.plugins.HttpRequestTimeoutException
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.URLBuilder
import io.ktor.http.Url
import io.ktor.utils.io.cancel
import io.ktor.utils.io.readRemaining
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.io.readByteArray
import kotlinx.serialization.json.Json
import platform.Foundation.NSURLErrorDomain
import platform.Foundation.NSURLErrorTimedOut

/**
 * iOS actual：ktor-darwin `GET <scheme>://<host>[:port]/ping`——与 android
 * `OkHttpPingRepository` 同口径：剥离用户路径前缀直打根级 `/ping`，HTTP 2xx
 * 且 body `{"ok":true}` 判 Ok；NSError `NSURLErrorDomain` 归因 Timeout/Tls/
 * Unreachable（`classifyPingFailure` 的 iOS 映射，SocketTimeout/SSL 族等价）。
 * 注入 client 含 MeowSyncTransport 插件——非 2xx 在传输层抛 `ApiException`，
 * 故 catch 链显式映射 `Fail.Http`（拿到 HTTP 响应即服务器活着，与 android
 * `resp.code → Fail.Http` 同语义）；其后 `!in 200..299` 支为残余兜底。
 */
actual class PingRepository(
    private val client: HttpClient,
    private val json: Json,
) {
    actual suspend fun ping(rawUrl: String): PingResult {
        // 入参归一化复用 DataPlatform 缝（android=okhttp 判据；非法 → InvalidUrl 同口径）
        val base = normalizeHttpUrlOrNull(rawUrl) ?: return PingResult.Fail.InvalidUrl
        val target = runCatching {
            URLBuilder(Url(base)).apply {
                // = okhttp encodedPath("/ping")：整路径替换（ktor3 无 encodedPath，
                // encodedPathSegments 首段空串即根斜杠）
                encodedPathSegments = listOf("", "ping")
                parameters.clear()      // = okhttp encodedQuery(null)
                fragment = ""           // = okhttp fragment(null)
            }.build()
        }.getOrNull() ?: return PingResult.Fail.InvalidUrl

        return try {
            client.prepareGet(target).execute { resp ->
                if (resp.status.value !in 200..299) {
                    return@execute PingResult.Fail.Http(resp.status.value)
                }
                val ch = resp.bodyAsChannel()
                val text = ch.readRemaining(MAX_PING_BODY_BYTES).readByteArray().decodeToString()
                ch.cancel()
                if (bodyOk(text)) PingResult.Ok else PingResult.Fail.BadResponse
            }
        } catch (e: HttpRequestTimeoutException) {
            PingResult.Fail.Timeout
        } catch (e: CancellationException) {
            throw e    // 取消正常向上传播（与 android 同约定）
        } catch (e: ApiException) {
            // 传输插件对非 2xx 抛 ApiException——拿到 HTTP 响应即服务器活着
            //（toReachable 同 android 语义：Http → true），httpStatus 即响应码
            PingResult.Fail.Http(e.httpStatus)
        } catch (e: Throwable) {
            classifyIosPingFailure(e)
        }
    }

    private companion object {
        private const val MAX_PING_BODY_BYTES = 4096L
    }

    private fun bodyOk(body: String): Boolean = runCatching {
        json.decodeFromString<PingResponse>(body).ok
    }.getOrDefault(false)
}

/**
 * iOS 探活失败归因：ktor 超时异常族 + darwin NSError `NSURLErrorDomain` 码
 * 映射（-1001 Timeout；ATS -1022 明文拦截经 [isAtsCleartextBlocked]；
 * TLS 码族经 [isTlsNsError]；其余→Unreachable）——与 android
 * `classifyPingFailure` 的子类序同构（先超时再 TLS 再兜底）。
 */
internal fun classifyIosPingFailure(e: Throwable): PingResult.Fail = when (e) {
    is CleartextPolicyException -> PingResult.Fail.CleartextBlocked
    is HttpRequestTimeoutException,
    is ConnectTimeoutException,
    is SocketTimeoutException,
    -> PingResult.Fail.Timeout
    is DarwinHttpRequestException -> {
        val ns = e.origin
        when {
            ns.domain == NSURLErrorDomain && ns.code == NSURLErrorTimedOut ->
                PingResult.Fail.Timeout
            ns.isAtsCleartextBlocked() -> PingResult.Fail.CleartextBlocked
            ns.isTlsNsError() -> PingResult.Fail.Tls
            else -> PingResult.Fail.Unreachable
        }
    }
    else -> PingResult.Fail.Unreachable
}
