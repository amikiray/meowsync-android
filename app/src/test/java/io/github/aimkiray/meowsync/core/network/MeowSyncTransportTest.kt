package io.github.aimkiray.meowsync.core.network

import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.network.sockets.ConnectTimeoutException
import io.ktor.client.plugins.HttpRequestTimeoutException
import io.ktor.client.plugins.HttpTimeoutCapability
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.client.request.get
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.encodedPath
import io.ktor.http.headersOf
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * §6.1 传输插件边界行为：失败记账的取消豁免（IOException("Canceled") 与
 * CancellationException 均非失联证据）+ ktor 引擎超时异常族 →
 * java.net.SocketTimeoutException 翻译（域外消费方按该类型判超时）。
 * MockEngine 直接注入引擎侧异常——不走 MockWebServer，失败形态确定。
 */
class MeowSyncTransportTest {

    private val failures = AtomicInteger()
    private val contacts = AtomicInteger()

    private fun clientWith(
        handler: suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData,
    ) = meowSyncHttpClient(
        MockEngine,
        MeowSyncClientConfig(
            baseUrl = { "http://192.168.0.5:1234" },
            userAgent = "MeowSync-Android/0.1.0-test (Android 35)",
            cookieStorage = SessionCookiesStorage(
                SessionCookies(InMemoryCookieStore(), System::currentTimeMillis),
            ),
            nowMs = System::currentTimeMillis,
            onServerContact = { _, _ -> contacts.incrementAndGet() },
            onServerFailure = { failures.incrementAndGet() },
        ),
    ) {
        engine { addHandler(handler) }
    }

    // ── 取消豁免（对照基线 ServerContactInterceptor 的 !call.isCanceled()）──

    @Test
    fun `引擎报 IOException Canceled 不计服务器失联`() = runTest {
        val api = KtorMeowSyncApi(clientWith { throw IOException("Canceled") })
        runCatching { api.authStatus() }
        assertEquals(0, failures.get())
    }

    @Test
    fun `普通 IOException 仍记账为服务器失联`() = runTest {
        val api = KtorMeowSyncApi(clientWith { throw IOException("boom") })
        runCatching { api.authStatus() }
        assertEquals(1, failures.get())
    }

    @Test
    fun `cause 链含 CancellationException 的 IOException 不记账`() = runTest {
        val api = KtorMeowSyncApi(
            clientWith { throw IOException("closed", CancellationException("job cancelled")) },
        )
        runCatching { api.authStatus() }
        assertEquals(0, failures.get())
    }

    // ── ktor 超时异常族翻译（域外 is java.net.SocketTimeoutException 判定保真）──

    @Test
    fun `ConnectTimeoutException 翻译为 SocketTimeoutException`() = runTest {
        val api = KtorMeowSyncApi(
            clientWith { throw ConnectTimeoutException("connect timeout has expired") },
        )
        try {
            api.authStatus()
            fail("expected SocketTimeoutException")
        } catch (e: SocketTimeoutException) {
            assertEquals("connect timeout has expired", e.message)
            assertTrue(e.cause is ConnectTimeoutException)
        }
    }

    @Test
    fun `HttpRequestTimeoutException 翻译为 SocketTimeoutException 且记账失联`() = runTest {
        val api = KtorMeowSyncApi(
            clientWith { throw HttpRequestTimeoutException("http://x/", 1000L) },
        )
        try {
            api.authStatus()
            fail("expected SocketTimeoutException")
        } catch (e: SocketTimeoutException) {
            assertTrue(e.message!!.contains("Request timeout"))
            assertTrue(e.cause is HttpRequestTimeoutException)
        }
        assertEquals(1, failures.get())
    }

    @Test
    fun `HTTP 304 Not Modified 豁免不抛 ApiException`() = runTest {
        val client = clientWith {
            respond(
                "",
                HttpStatusCode.NotModified,
                headersOf(HttpHeaders.ETag, "\"v1\""),
            )
        }
        val resp = client.get("http://192.168.0.5:1234/img-proxy?url=test")
        assertEquals(HttpStatusCode.NotModified, resp.status)
    }

    // ── §6.4b 豁免标记：neteaseApi(exemptUiRequestTimeout) 置位跳过 requestTimeout 档 ──

    @Test
    fun `qq lyric 常规调用命中 20s requestTimeout 档`() = runTest {
        var requestTimeout: Long? = -1L   // 哨兵：handler 未跑则保持 -1
        var socketTimeout: Long? = -1L
        var path = ""
        var paramNames = emptySet<String>()
        val api = KtorMeowSyncApi(
            clientWith { request ->
                val cfg = request.getCapabilityOrNull(HttpTimeoutCapability)
                requestTimeout = cfg?.requestTimeoutMillis
                socketTimeout = cfg?.socketTimeoutMillis
                path = request.url.encodedPath
                paramNames = request.url.parameters.names()
                respond(
                    """{"code":200}""",
                    HttpStatusCode.OK,
                    headersOf(HttpHeaders.ContentType, "application/json"),
                )
            },
        )
        api.neteaseApi("qq/lyric", mapOf("mid" to "m1"), exemptUiRequestTimeout = false)
        assertEquals("/qq/lyric", path)
        assertEquals(setOf("mid", "_t"), paramNames)
        assertEquals(20_000L, requestTimeout)
        assertEquals(30_000L, socketTimeout)   // socket 空位回填客户端级默认 30s
    }

    @Test
    fun `qq lyric exemptUiRequestTimeout 豁免 20s requestTimeout 档且 wire 形态不变`() = runTest {
        var requestTimeout: Long? = -1L
        var socketTimeout: Long? = -1L
        var path = ""
        var paramNames = emptySet<String>()
        val api = KtorMeowSyncApi(
            clientWith { request ->
                val cfg = request.getCapabilityOrNull(HttpTimeoutCapability)
                requestTimeout = cfg?.requestTimeoutMillis
                socketTimeout = cfg?.socketTimeoutMillis
                path = request.url.encodedPath
                paramNames = request.url.parameters.names()
                respond(
                    """{"code":200}""",
                    HttpStatusCode.OK,
                    headersOf(HttpHeaders.ContentType, "application/json"),
                )
            },
        )
        api.neteaseApi("qq/lyric", mapOf("mid" to "m1"), exemptUiRequestTimeout = true)
        assertEquals("/qq/lyric", path)
        // 豁免标记不上 wire——参数面与常规调用逐位一致（mid + 反缓存 _t）
        assertEquals(setOf("mid", "_t"), paramNames)
        // 无 requestTimeout 覆写——HttpTimeout 插件回填后 requestTimeoutMillis
        // 仍 null（无总时限 killer，裸 OkHttp 基线口径）；socket 档回退 30s
        assertNull(requestTimeout)
        assertEquals(30_000L, socketTimeout)
    }

    // ── wire 形态辅证（MockEngine 收到的 HttpRequestData 即最终请求）──

    @Test
    fun `渲染后请求不带 Accept 头`() = runTest {
        var seen: HttpRequestData? = null
        val api = KtorMeowSyncApi(
            clientWith { request ->
                seen = request
                respond(
                    """{"code":200,"data":{"authEnabled":false}}""",
                    HttpStatusCode.OK,
                    headersOf(HttpHeaders.ContentType, "application/json"),
                )
            },
        )
        api.authStatus()
        assertNull(seen!!.headers["Accept"])
    }
}
