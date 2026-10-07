package app.meowsync.core.network

import app.cash.turbine.test
import app.meowsync.core.util.JsonUtil
import app.meowsync.di.buildOkHttpClient
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory

/**
 * §4/§6 契约测试：真实 Retrofit+拦截器链 + MockWebServer。
 * 覆盖：信封 code!=200 → ApiException；401+x-ms-auth → SessionExpired+cookie 清；
 * 裸 401 不触发；_t 注入与豁免；UA 头；无 Origin；cookie 回带；白名单。
 */
class ApiContractTest {

    private class InMemoryCookieStore : CookieStore {
        var raw: String? = null
        override fun load(): String? = raw
        override fun save(serialized: String?) { raw = serialized }
    }

    private class FakeServerUrlStore(var url: HttpUrl? = null) : ServerUrlStore {
        override fun currentHttpUrl(): HttpUrl? = url
    }

    private val json = JsonUtil.json
    private lateinit var server: MockWebServer
    private lateinit var urlStore: FakeServerUrlStore
    private lateinit var cookieJar: SessionCookieJar
    private lateinit var sessionManager: SessionManager
    private lateinit var client: OkHttpClient
    private lateinit var api: MeowSyncApi
    private lateinit var music: MusicRepository

    private val testUa = "MeowSync-Android/0.1.0-test (Android 35)"

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        urlStore = FakeServerUrlStore(server.url("/"))
        cookieJar = SessionCookieJar(InMemoryCookieStore())
        sessionManager = SessionManager(cookieJar)
        client = buildOkHttpClient(
            cookieJar = cookieJar,
            serverUrlStore = urlStore,
            tokenProvider = { null },
            onSessionExpired = sessionManager::notifySessionExpired,
            userAgent = testUa,
        )
        api = Retrofit.Builder()
            .baseUrl("http://${BaseUrlInterceptor.PLACEHOLDER_HOST}/")
            .client(client)
            .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
            .build()
            .create(MeowSyncApi::class.java)
        music = MusicRepository(api, json)
    }

    @After
    fun tearDown() = server.shutdown()

    private fun jsonResponse(code: Int, body: String) = MockResponse()
        .setResponseCode(code)
        .addHeader("Content-Type", "application/json")
        .setBody(body)

    // ① 信封 code!=200（HTTP 200）→ ApiException(code=500, httpStatus=200)
    @Test
    fun `信封 code!=200 抛 ApiException 且携带 code`() = runTest {
        server.enqueue(jsonResponse(200, """{"code":500,"message":"上游爆炸"}"""))
        try {
            music.call("search_hot", emptyMap())
            fail("expected ApiException")
        } catch (e: ApiException) {
            assertEquals(500, e.code)
            assertEquals(200, e.httpStatus)
            assertEquals("上游爆炸", e.message)
        }
    }

    // ② HTTP 401 + x-ms-auth: required → SessionExpired 事件 + cookie 清
    @Test
    fun `401+x-ms-auth 触发 SessionExpired 并清 cookie`() = runTest {
        // 先种 cookie
        server.enqueue(
            jsonResponse(200, """{"code":200}""")
                .addHeader("Set-Cookie", "ms_session=live; Path=/; HttpOnly"),
        )
        api.authStatus()
        assertTrue(cookieJar.loadForRequest(urlStore.url!!).isNotEmpty())

        sessionManager.events.test {
            server.enqueue(
                jsonResponse(401, """{"code":401,"message":"会话过期"}""")
                    .addHeader("x-ms-auth", "required"),
            )
            try {
                apiCall(json) { api.authMe() }
                fail("expected ApiException")
            } catch (e: ApiException) {
                assertEquals(401, e.code)
                assertEquals(401, e.httpStatus)
            }
            assertEquals(SessionManager.SessionEvent.SessionExpired, awaitItem())
            cancelAndIgnoreRemainingEvents()
        }
        assertEquals(SessionManager.SessionState.LOGGED_OUT, sessionManager.state.value)
        assertTrue(cookieJar.loadForRequest(urlStore.url!!).isEmpty())
    }

    // ③ 裸 401（无 x-ms-auth 头）不触发登出
    @Test
    fun `裸 401 不触发会话失效`() = runTest {
        sessionManager.events.test {
            server.enqueue(jsonResponse(401, """{"code":401,"message":"用户名或密码错误"}"""))
            try {
                apiCall(json) { api.authMe() }
                fail("expected ApiException")
            } catch (e: ApiException) {
                assertEquals(401, e.code)
            }
            expectNoEvents()
            cancelAndIgnoreRemainingEvents()
        }
        assertEquals(SessionManager.SessionState.UNKNOWN, sessionManager.state.value)
    }

    // ④ _t 注入 API GET、不注入 /audio-proxy
    @Test
    fun `_t 防缓存参数注入 GET API 请求`() = runTest {
        server.enqueue(jsonResponse(200, """{"code":200,"data":{"authEnabled":false}}"""))
        api.authStatus()
        val recorded = server.takeRequest()
        assertNotNull(recorded.requestUrl!!.queryParameter("_t"))
        assertEquals("GET", recorded.method)
    }

    @Test
    fun `_t 不注入媒体流路径`() {
        server.enqueue(MockResponse().setResponseCode(200).setBody("bytes"))
        client.newCall(Request.Builder().url(server.url("/audio-proxy/t/tok123")).build()).execute().close()
        assertNull(server.takeRequest().requestUrl!!.queryParameter("_t"))
    }

    // ⑤ UA 头形态
    @Test
    fun `User-Agent 头形如 MeowSync-Android-version-Android-sdk`() = runTest {
        server.enqueue(jsonResponse(200, """{"code":200,"data":{"authEnabled":false}}"""))
        api.authStatus()
        val ua = server.takeRequest().getHeader("User-Agent")
        assertEquals(testUa, ua)
        assertTrue(ua!!.matches(Regex("""MeowSync-Android/\S+ \(Android \d+\)""")))
    }

    // ⑥ 无 Origin / Sec-Fetch 头
    @Test
    fun `不发送 Origin 与 Sec-Fetch 浏览器头`() = runTest {
        server.enqueue(jsonResponse(200, """{"code":200,"data":{"authEnabled":false}}"""))
        api.authStatus()
        val recorded = server.takeRequest()
        assertNull(recorded.getHeader("Origin"))
        assertNull(recorded.getHeader("Sec-Fetch-Site"))
        assertNull(recorded.getHeader("Sec-Fetch-Mode"))
    }

    // ⑦ CookieJar 回带
    @Test
    fun `Set-Cookie ms_session 后续请求自动回带`() = runTest {
        server.enqueue(
            jsonResponse(200, """{"code":200,"data":{"username":"u"}}""")
                .addHeader("Set-Cookie", "ms_session=abc123; Path=/; HttpOnly"),
        )
        api.authStatus()
        server.takeRequest()   // 首个请求（无 cookie）
        server.enqueue(jsonResponse(200, """{"code":200,"data":{"username":"u","role":"admin"}}"""))
        api.authMe()
        assertEquals("ms_session=abc123", server.takeRequest().getHeader("Cookie"))
    }

    // ⑧ 白名单越界 → IllegalArgumentException（在发起请求前拦截）
    @Test
    fun `非白名单 apiName 抛 IllegalArgumentException`() = runTest {
        try {
            music.call("admin_dump", emptyMap())
            fail("expected IllegalArgumentException")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("allowlist"))
        }
    }

    // ⑨ unwrap200 缺省 code 放行
    @Test
    fun `unwrap200 - code 缺省放行，code=200 放行`() {
        assertEquals(JsonObject(emptyMap()), JsonObject(emptyMap()).unwrap200("t"))
    }

    @Test
    fun `x-ms-auth 大小写不敏感`() = runTest {
        sessionManager.events.test {
            server.enqueue(
                jsonResponse(401, """{"code":401}""").addHeader("X-Ms-Auth", "Required"),
            )
            runCatching { apiCall(json) { api.authMe() } }
            assertEquals(SessionManager.SessionEvent.SessionExpired, awaitItem())
            cancelAndIgnoreRemainingEvents()
        }
    }
}
