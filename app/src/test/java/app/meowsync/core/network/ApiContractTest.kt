package app.meowsync.core.network

import app.cash.turbine.test
import app.meowsync.core.util.JsonUtil
import app.meowsync.di.buildMeowSyncHttpClient
import app.meowsync.di.buildOkHttpClient
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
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

/**
 * §4/§6 契约测试：真实 Ktor（OkHttp 引擎 + common 传输插件）+ okhttp 拦截器链 + MockWebServer。
 * 覆盖：信封 code!=200 → ApiException；401+x-ms-auth → SessionExpired+cookie 清；
 * 裸 401 不触发；_t 注入与豁免；UA 头；无 Origin；cookie 回带；白名单。
 * api 走 KtorMeowSyncApi（Ktor 插件行为），裸 newCall 走 okhttp 链（残留面依旧）。
 */
class ApiContractTest {

    private val json = JsonUtil.json
    private lateinit var server: MockWebServer
    private lateinit var urlStore: FakeServerUrlStore
    private lateinit var cookies: SessionCookies
    private lateinit var cookieJar: SessionCookieJar
    private lateinit var sessionManager: SessionManager
    private lateinit var client: OkHttpClient
    private lateinit var api: MeowSyncApi
    private lateinit var music: MusicRepository

    private val testUa = "MeowSync-Android/0.1.0-test (Android 35)"
    private var token: String? = null

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        urlStore = FakeServerUrlStore(server.url("/"))
        cookies = SessionCookies(InMemoryCookieStore(), System::currentTimeMillis)
        cookieJar = SessionCookieJar(cookies)
        sessionManager = SessionManager(cookieJar)
        client = buildOkHttpClient(
            cookieJar = cookieJar,
            serverUrlStore = urlStore,
            tokenProvider = { token },
            onSessionExpired = sessionManager::notifySessionExpired,
            userAgent = testUa,
        )
        api = KtorMeowSyncApi(
            buildMeowSyncHttpClient(
                cookies = cookies,
                serverUrlStore = urlStore,
                tokenProvider = { token },
                onSessionExpired = sessionManager::notifySessionExpired,
                userAgent = testUa,
            ),
        )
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

    // ⑥ 无 Origin / Sec-Fetch 头；Retrofit 亦不发 Accept——ContentNegotiation 在
    // Transform 阶段注入的 Accept 须被 Render 阶段剥除（onRequest 阶段移除是死代码）
    @Test
    fun `不发送 Origin 与 Sec-Fetch 浏览器头`() = runTest {
        server.enqueue(jsonResponse(200, """{"code":200,"data":{"authEnabled":false}}"""))
        api.authStatus()
        val recorded = server.takeRequest()
        assertNull(recorded.getHeader("Accept"))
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
    fun `unwrap200 - message 缺省时 msg 兜底`() {
        val body = JsonObject(
            mapOf("code" to JsonPrimitive(500), "msg" to JsonPrimitive("上游错误")),
        )
        try {
            body.unwrap200("t")
            fail("expected ApiException")
        } catch (e: ApiException) {
            assertEquals("上游错误", e.message)
        }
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

    // ⑩ x-download-token 注入矩阵与 host 约束（§4.9）
    private fun rawRequest(path: String, method: String = "GET"): Request =
        Request.Builder().url(server.url(path))
            .method(method, if (method in setOf("POST", "PUT", "PATCH")) "{}".toRequestBody() else null)
            .build()

    private fun enqueueOk() =
        server.enqueue(MockResponse().setResponseCode(200).setBody("{}"))

    @Test
    fun `写请求命中受护段注入 x-download-token - 含 song-meta`() {
        token = "tok-secret"
        listOf("/sync/push", "/playlists/9", "/downloads/queue", "/song-meta/42").forEach { path ->
            enqueueOk()
            client.newCall(rawRequest(path, "POST")).execute().close()
            assertEquals("tok-secret", server.takeRequest().getHeader("x-download-token"))
        }
    }

    @Test
    fun `GET qq-stream 与 bilibili-stream 注 token - prefer=best 档位要求`() {
        token = "tok-secret"
        enqueueOk()
        client.newCall(rawRequest("/qq/stream?mid=m1&prefer=best")).execute().close()
        assertEquals("tok-secret", server.takeRequest().getHeader("x-download-token"))
        enqueueOk()
        client.newCall(rawRequest("/bilibili/stream?bvid=BV1&p=1")).execute().close()
        assertEquals("tok-secret", server.takeRequest().getHeader("x-download-token"))
    }

    @Test
    fun `GET 白名单外路径与 HEAD 不注 token`() {
        token = "tok-secret"
        enqueueOk()
        client.newCall(rawRequest("/youtube/stream?vid=v")).execute().close()   // youtube 不在 GET 注 token 集
        assertNull(server.takeRequest().getHeader("x-download-token"))
        enqueueOk()
        client.newCall(rawRequest("/playlists")).execute().close()             // GET 受护段不注
        assertNull(server.takeRequest().getHeader("x-download-token"))
        enqueueOk()
        client.newCall(rawRequest("/qq/stream?mid=m", "HEAD")).execute().close()
        assertNull(server.takeRequest().getHeader("x-download-token"))
    }

    @Test
    fun `token 与 _t 只发给同 host - 直链到非服务端 host 均不注入`() {
        token = "tok-secret"
        urlStore.url = "http://192.0.0.9:3101/".toHttpUrl()   // 配置的服务端在别处
        enqueueOk()
        client.newCall(rawRequest("/sync/push", "POST")).execute().close()
        assertNull(server.takeRequest().getHeader("x-download-token"))
        enqueueOk()
        client.newCall(rawRequest("/auth/status")).execute().close()
        val recorded = server.takeRequest()
        assertNull(recorded.getHeader("x-download-token"))
        assertNull(recorded.requestUrl!!.queryParameter("_t"))
    }

    @Test
    fun `占位 host 经 BaseUrlInterceptor 重写后命中同 host 规则`() {
        token = "tok-secret"
        enqueueOk()
        client.newCall(
            Request.Builder()
                .url("http://${BaseUrlInterceptor.PLACEHOLDER_HOST}/qq/stream?mid=m&prefer=best")
                .build(),
        ).execute().close()
        assertEquals("tok-secret", server.takeRequest().getHeader("x-download-token"))
    }
}
