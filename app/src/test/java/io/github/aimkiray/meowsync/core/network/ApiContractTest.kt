package io.github.aimkiray.meowsync.core.network

import app.cash.turbine.test
import io.github.aimkiray.meowsync.core.model.LyricManualPickBody
import io.github.aimkiray.meowsync.core.model.UnlockManualPickBody
import io.github.aimkiray.meowsync.core.util.JsonUtil
import io.github.aimkiray.meowsync.di.buildMeowSyncHttpClient
import io.github.aimkiray.meowsync.di.buildOkHttpClient
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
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

    @Test
    fun `shared OkHttp reports status only and preserves marked 401 expiry`() {
        val statuses = mutableListOf<Int>()
        var expired = 0
        val sharedClient = buildOkHttpClient(
            cookieJar = cookieJar,
            serverUrlStore = urlStore,
            tokenProvider = { null },
            onSessionExpired = { expired++ },
            userAgent = testUa,
            onHttpError = { statuses += it },
        )
        val body = """{"code":73645,"message":"synthetic fixture detail"}"""
        val request = rawRequest("/downloads/songs/fixture/file")
        server.enqueue(jsonResponse(401, body))
        sharedClient.newCall(request).execute().use { assertEquals(body, it.body.string()) }
        assertEquals(0, expired)
        server.enqueue(jsonResponse(401, body).addHeader("X-Ms-Auth", "Required"))
        sharedClient.newCall(request).execute().use { assertEquals(body, it.body.string()) }
        assertEquals(1, expired)
        assertEquals(listOf(401, 401), statuses)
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
    fun `lyric manual POST-DELETE 注 token - GET 不注`() {
        // §4.9 受护段补 "lyric"（服务端 protected-write.js 表已含 /lyric）——
        // DOWNLOAD_TOKEN+无会话部署下裸写恒 401；GET 仅 stream owner 注 token
        token = "tok-secret"
        listOf("POST", "DELETE").forEach { method ->
            enqueueOk()
            client.newCall(rawRequest("/lyric/manual?id=123", method)).execute().close()
            val req = server.takeRequest()
            assertEquals(method, req.method)
            assertEquals("tok-secret", req.getHeader("x-download-token"))
        }
        enqueueOk()
        client.newCall(rawRequest("/lyric/manual?id=123", "GET")).execute().close()
        assertNull(server.takeRequest().getHeader("x-download-token"))
        enqueueOk()
        client.newCall(rawRequest("/lyric/candidates?id=123", "GET")).execute().close()
        assertNull(server.takeRequest().getHeader("x-download-token"))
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

    // ⑪ 手选词源绑定四端点（lyric-manual.js 契约）：路径/参数/体与 404 归一
    @Test
    fun `lyric candidates GET 参数与候选字段解析`() = runTest {
        server.enqueue(
            jsonResponse(
                200,
                """{"code":200,"candidates":[{"extId":"kugou_9","source":"kugou","title":"T","artist":"A","album":"AL","durationSec":200.5,"synced":false,"preview":"","token":"ak-1"}]}""",
            ),
        )
        val resp = api.lyricCandidates("yt_abc", "歌", "艺人", 200)
        val req = server.takeRequest()
        assertEquals("/lyric/candidates", req.requestUrl!!.encodedPath)
        assertEquals("yt_abc", req.requestUrl!!.queryParameter("id"))
        assertEquals("歌", req.requestUrl!!.queryParameter("title"))
        assertEquals("艺人", req.requestUrl!!.queryParameter("artist"))
        assertEquals("200", req.requestUrl!!.queryParameter("duration"))
        assertEquals(1, resp.candidates.size)
        val c = resp.candidates[0]
        assertEquals("kugou_9", c.extId)
        assertEquals("kugou", c.source)
        assertEquals("AL", c.album)
        assertEquals(200.5, c.durationSec!!, 0.001)
        assertEquals("ak-1", c.token)
        assertEquals(false, c.synced)
    }

    @Test
    fun `lyric candidates durationSec null 不捎 duration 参`() = runTest {
        server.enqueue(jsonResponse(200, """{"code":200,"candidates":[]}"""))
        api.lyricCandidates("1", "t", "", null)
        val req = server.takeRequest()
        assertNull(req.requestUrl!!.queryParameter("duration"))
        assertEquals("", req.requestUrl!!.queryParameter("artist"))
    }

    @Test
    fun `lyric manual GET 命中-404 归一 ApiException`() = runTest {
        server.enqueue(
            jsonResponse(
                200,
                """{"code":200,"hit":{"lrc":"[00:01.00]x","plain":"","source":"lrclib","extId":"lrclib_9","synced":true}}""",
            ),
        )
        val resp = api.manualLyric("123")
        val g = server.takeRequest()
        assertEquals("/lyric/manual", g.requestUrl!!.encodedPath)
        assertEquals("123", g.requestUrl!!.queryParameter("id"))
        assertEquals("lrclib_9", resp.resolvedHit?.extId)
        assertEquals("[00:01.00]x", resp.resolvedHit?.lrc)
        // 未绑 404 → 传输层归一 ApiException（repo 包装层归 null）
        server.enqueue(jsonResponse(404, """{"code":404,"message":"未绑定手选词源"}"""))
        try {
            api.manualLyric("123")
            fail("expected ApiException")
        } catch (e: ApiException) {
            assertEquals(404, e.code)
            assertEquals(404, e.httpStatus)
        }
        server.takeRequest()
    }

    @Test
    fun `lyric manual GET 平铺 hit 兜底解析 - web 第三级`() = runTest {
        // web getManualLyric `data.hit ?: data.data ?: data`——hit/data 键缺席时
        // 体顶层字段即 hit（契约漂移防御第三级）
        server.enqueue(
            jsonResponse(
                200,
                """{"code":200,"lrc":"[00:01.00]平铺","source":"lrclib","extId":"lrclib_7","synced":true}""",
            ),
        )
        val resp = api.manualLyric("123")
        server.takeRequest()
        assertEquals("lrclib_7", resp.resolvedHit?.extId)
        assertEquals("[00:01.00]平铺", resp.resolvedHit?.lrc)
        assertEquals(true, resp.resolvedHit?.synced)
        // data 嵌套形仍命中第二级
        server.enqueue(
            jsonResponse(
                200,
                """{"code":200,"data":{"plain":"嵌套词","extId":"ytm_2","synced":false}}""",
            ),
        )
        val resp2 = api.manualLyric("123")
        server.takeRequest()
        assertEquals("ytm_2", resp2.resolvedHit?.extId)
        assertEquals("嵌套词", resp2.resolvedHit?.plain)
        assertEquals(false, resp2.resolvedHit?.synced)
    }

    @Test
    fun `lyric manual POST 体含 token 原样与 null 不落键`() = runTest {
        server.enqueue(
            jsonResponse(200, """{"code":200,"hit":{"lrc":"x","extId":"kugou_9","synced":false}}"""),
        )
        api.bindManualLyric(LyricManualPickBody(id = "123", extId = "kugou_9", token = "ak-1"))
        val p = server.takeRequest()
        assertEquals("POST", p.method)
        assertEquals("/lyric/manual", p.requestUrl!!.encodedPath)
        val body = JsonUtil.json.parseToJsonElement(p.body.readUtf8()).jsonObject
        assertEquals(JsonPrimitive("123"), body["id"])
        assertEquals(JsonPrimitive("kugou_9"), body["extId"])
        assertEquals(JsonPrimitive("ak-1"), body["token"])
        // token=null 不落 body（explicitNulls=false——kugou 外源不携凭证字段）
        server.enqueue(
            jsonResponse(200, """{"code":200,"hit":{"lrc":"x","extId":"lrclib_1","synced":true}}"""),
        )
        api.bindManualLyric(LyricManualPickBody(id = "123", extId = "lrclib_1"))
        val body2 = JsonUtil.json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
        assertNull(body2["token"])
    }

    @Test
    fun `lyric manual DELETE 路径与幂等 200`() = runTest {
        server.enqueue(jsonResponse(200, """{"code":200}"""))
        val resp = api.unbindManualLyric("123")
        val d = server.takeRequest()
        assertEquals("DELETE", d.method)
        assertEquals("/lyric/manual", d.requestUrl!!.encodedPath)
        assertEquals("123", d.requestUrl!!.queryParameter("id"))
        assertEquals(200, resp.code)
    }

    // ⑫ 手选媒体源绑定四端点（unlock-manual.js 契约）：路径/参数/体与 404 归一
    @Test
    fun `unlock candidates GET 参数与候选-errors 字段解析`() = runTest {
        server.enqueue(
            jsonResponse(
                200,
                """{"code":200,"keyword":"kw回显","candidates":[{"source":"youtube","mediaId":"dQw4w9WgXcQ","title":"T","owner":"O","durationSec":201.5,"cover":"https://i.ytimg.com/vi/x/hq.jpg","publishedTimeText":"3年前","channelId":"UCx"}],"errors":[{"source":"bilibili","msg":"上游风控"}]}""",
            ),
        )
        val resp = api.unlockCandidates("123", "歌 艺人")
        val req = server.takeRequest()
        assertEquals("/unlock/candidates", req.requestUrl!!.encodedPath)
        assertEquals("123", req.requestUrl!!.queryParameter("id"))
        assertEquals("歌 艺人", req.requestUrl!!.queryParameter("keyword"))
        assertEquals("kw回显", resp.keyword)
        assertEquals(1, resp.candidates.size)
        val c = resp.candidates[0]
        assertEquals("youtube", c.source)
        assertEquals("dQw4w9WgXcQ", c.mediaId)
        assertEquals("O", c.owner)
        assertEquals(201.5, c.durationSec!!, 0.001)
        assertEquals("https://i.ytimg.com/vi/x/hq.jpg", c.cover)
        assertEquals("3年前", c.publishedTimeText)
        assertEquals("UCx", c.channelId)
        // errors[] 键名恒 msg（非 message/error——服务端 unlock-manual.js 契约）
        assertEquals(1, resp.errors.size)
        assertEquals("bilibili", resp.errors[0].source)
        assertEquals("上游风控", resp.errors[0].msg)
    }

    @Test
    fun `unlock candidates keyword 空白与 null 不捎参`() = runTest {
        // keyword 空白→takeIf{isNotBlank} 拦截（服务端走兜底派生）；null 同样不落参
        server.enqueue(jsonResponse(200, """{"code":200,"candidates":[]}"""))
        api.unlockCandidates("123", "  ")
        val blank = server.takeRequest()
        assertNull(blank.requestUrl!!.queryParameter("keyword"))
        assertEquals("123", blank.requestUrl!!.queryParameter("id"))
        server.enqueue(jsonResponse(200, """{"code":200,"candidates":[]}"""))
        api.unlockCandidates("123", null)
        assertNull(server.takeRequest().requestUrl!!.queryParameter("keyword"))
    }

    @Test
    fun `unlock manual GET 命中-404 归一 ApiException`() = runTest {
        server.enqueue(
            jsonResponse(
                200,
                """{"code":200,"hit":{"source":"bilibili","mediaId":"BV1xx411c7mD","title":"t","owner":"o","durationSec":210,"updatedAt":"2026-10-23 01:02:03"}}""",
            ),
        )
        val resp = api.manualUnlock("123")
        val g = server.takeRequest()
        assertEquals("/unlock/manual", g.requestUrl!!.encodedPath)
        assertEquals("123", g.requestUrl!!.queryParameter("id"))
        assertEquals("bilibili", resp.resolvedHit?.source)
        assertEquals("BV1xx411c7mD", resp.resolvedHit?.mediaId)
        assertEquals(210, resp.resolvedHit?.durationSec)
        // 未绑 404 → 传输层归一 ApiException（repo 包装层归 null）
        server.enqueue(jsonResponse(404, """{"code":404,"message":"未绑定手选媒体源"}"""))
        try {
            api.manualUnlock("123")
            fail("expected ApiException")
        } catch (e: ApiException) {
            assertEquals(404, e.code)
            assertEquals(404, e.httpStatus)
        }
        server.takeRequest()
    }

    @Test
    fun `unlock manual POST 体键位与 null 不落键-durationSec 落 Int`() = runTest {
        server.enqueue(
            jsonResponse(200, """{"code":200,"hit":{"source":"youtube","mediaId":"dQw4w9WgXcQ"}}"""),
        )
        api.bindManualUnlock(
            UnlockManualPickBody(
                id = "123",
                source = "youtube",
                mediaId = "dQw4w9WgXcQ",
                durationSec = 200,
            ),
        )
        val p = server.takeRequest()
        assertEquals("POST", p.method)
        assertEquals("/unlock/manual", p.requestUrl!!.encodedPath)
        val body = JsonUtil.json.parseToJsonElement(p.body.readUtf8()).jsonObject
        assertEquals(JsonPrimitive("123"), body["id"])
        assertEquals(JsonPrimitive("youtube"), body["source"])
        assertEquals(JsonPrimitive("dQw4w9WgXcQ"), body["mediaId"])
        // durationSec 落 Int（服务端 zod int>0≤7200——非小数）
        assertEquals(JsonPrimitive(200), body["durationSec"])
        // title/owner=null 不落 body（explicitNulls=false）
        assertNull(body["title"])
        assertNull(body["owner"])
    }

    @Test
    fun `unlock manual DELETE 路径与幂等 200`() = runTest {
        server.enqueue(jsonResponse(200, """{"code":200}"""))
        val resp = api.unbindManualUnlock("123")
        val d = server.takeRequest()
        assertEquals("DELETE", d.method)
        assertEquals("/unlock/manual", d.requestUrl!!.encodedPath)
        assertEquals("123", d.requestUrl!!.queryParameter("id"))
        assertEquals(200, resp.code)
    }

    // ⑬ 直绑远端解析读口（D7——unlock-manual.js /unlock/resolve-media 契约）
    @Test
    fun `unlock resolve-media GET 参数与字段解析-错误归一 ApiException`() = runTest {
        server.enqueue(
            jsonResponse(
                200,
                """{"code":200,"source":"bilibili","mediaId":"BV1xx411c7mD","title":"T","owner":"O","durationSec":241}""",
            ),
        )
        val resp = api.unlockResolveMedia("av170001")
        val req = server.takeRequest()
        assertEquals("GET", req.method)
        assertEquals("/unlock/resolve-media", req.requestUrl!!.encodedPath)
        assertEquals("av170001", req.requestUrl!!.queryParameter("input"))
        assertEquals(200, resp.code)
        assertEquals("bilibili", resp.source)
        assertEquals("BV1xx411c7mD", resp.mediaId)
        assertEquals("T", resp.title)
        assertEquals("O", resp.owner)
        assertEquals(241, resp.durationSec)

        // degraded 变体只携 mediaId——快照键缺席容忍（view 瞬态失败降级放行）
        server.enqueue(
            jsonResponse(
                200,
                """{"code":200,"source":"bilibili","mediaId":"BV1yy411c7nE","degraded":true}""",
            ),
        )
        val deg = api.unlockResolveMedia("https://b23.tv/abc")
        server.takeRequest()
        assertEquals("BV1yy411c7nE", deg.mediaId)
        assertNull(deg.title)
        assertEquals(true, deg.degraded)

        // kind 分诊错误体——HTTP 非 2xx 归一 ApiException（kind 不载异常面，
        // 服务端 message 即按 kind 定死的分诊文案透传给内联提示）
        server.enqueue(
            jsonResponse(
                404,
                """{"code":404,"kind":"unresolved","message":"无法解析该链接（短链失效或内容不可读）"}""",
            ),
        )
        try {
            api.unlockResolveMedia("b23.tv/abc")
            fail("expected ApiException")
        } catch (e: ApiException) {
            assertEquals(404, e.code)
            assertEquals(404, e.httpStatus)
            assertEquals("无法解析该链接（短链失效或内容不可读）", e.message)
        }
        server.takeRequest()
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
