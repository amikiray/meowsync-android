package app.meowsync.core.network

import app.meowsync.core.util.JsonUtil
import app.meowsync.di.buildOkHttpClient
import java.io.IOException
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

/** §6.7 动态 base URL：尾斜杠归一、路径前缀保留、直链放行、未配置报错、vault 绝对化 */
class BaseUrlInterceptorTest {

    private class InMemoryCookieStore : CookieStore {
        var raw: String? = null
        override fun load(): String? = raw
        override fun save(serialized: String?) { raw = serialized }
    }

    private class FakeServerUrlStore(var url: HttpUrl? = null) : ServerUrlStore {
        override fun currentHttpUrl(): HttpUrl? = url
    }

    private lateinit var server: MockWebServer
    private lateinit var urlStore: FakeServerUrlStore
    private lateinit var client: OkHttpClient

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        urlStore = FakeServerUrlStore()
    }

    private fun client(): OkHttpClient = buildOkHttpClient(
        cookieJar = SessionCookieJar(InMemoryCookieStore()),
        serverUrlStore = urlStore,
        tokenProvider = { null },
        onSessionExpired = {},
        userAgent = "MeowSync-Android/0.1.0-test (Android 35)",
    )

    @After
    fun tearDown() = server.shutdown()

    private fun placeholderGet(path: String) =
        Request.Builder().url("http://${BaseUrlInterceptor.PLACEHOLDER_HOST}$path").build()

    @Test
    fun `无前缀 base - 尾斜杠剥离`() {
        urlStore.url = server.url("/")                       // http://host:port/
        server.enqueue(MockResponse().setResponseCode(200).setBody("{}"))
        client().newCall(placeholderGet("/auth/status")).execute().close()
        assertEquals("/auth/status", server.takeRequest().path!!.substringBefore('?'))
    }

    @Test
    fun `带子路径前缀的 base - 前缀保留且双斜杠归一`() {
        urlStore.url = server.url("/meowsync/")              // 用户配置了尾斜杠
        server.enqueue(MockResponse().setResponseCode(200).setBody("{}"))
        client().newCall(placeholderGet("/auth/status")).execute().close()
        assertEquals("/meowsync/auth/status", server.takeRequest().path!!.substringBefore('?'))
    }

    @Test
    fun `前缀 base 无尾斜杠同样拼对`() {
        urlStore.url = server.url("/meowsync")               // 无尾斜杠
        server.enqueue(MockResponse().setResponseCode(200).setBody("{}"))
        client().newCall(placeholderGet("/playlists")).execute().close()
        assertEquals("/meowsync/playlists", server.takeRequest().path!!.substringBefore('?'))
    }

    @Test
    fun `查询参数透传到重写后的 URL`() {
        urlStore.url = server.url("/meowsync/")
        server.enqueue(MockResponse().setResponseCode(200).setBody("{}"))
        client().newCall(placeholderGet("/cloudsearch?keywords=abc&type=1")).execute().close()
        val recorded = server.takeRequest()
        assertEquals("/meowsync/cloudsearch", recorded.path!!.substringBefore('?'))
        assertEquals("abc", recorded.requestUrl!!.queryParameter("keywords"))
    }

    @Test
    fun `直链绝对 URL 不重写`() {
        urlStore.url = server.url("/meowsync")
        server.enqueue(MockResponse().setResponseCode(200).setBody("ok"))
        client().newCall(Request.Builder().url(server.url("/audio-proxy/t/tok")).build()).execute().close()
        assertEquals("/audio-proxy/t/tok", server.takeRequest().path)
    }

    @Test
    fun `未配置 serverUrl 抛 IOException`() {
        urlStore.url = null
        try {
            client().newCall(placeholderGet("/auth/status")).execute()
            fail("expected IOException")
        } catch (e: IOException) {
            assertTrue(e.message!!.contains("not configured"))
        }
    }

    @Test
    fun `相对 vault 路径拼成绝对 URL`() {
        urlStore.url = server.url("/")
        assertEquals(
            "${server.url("/").toString().removeSuffix("/")}/audio-proxy/t/x",
            urlStore.absoluteUrl("/audio-proxy/t/x"),
        )
        urlStore.url = server.url("/meowsync")
        assertEquals(
            "${server.url("/meowsync")}/audio-proxy/t/x",
            urlStore.absoluteUrl("/audio-proxy/t/x"),
        )
    }

    @Test
    fun `absoluteUrl - 绝对链原样，非法形态判 null`() {
        urlStore.url = server.url("/")
        assertEquals("https://m701.music.126.net/a.mp3", urlStore.absoluteUrl("https://m701.music.126.net/a.mp3"))
        assertEquals("http://x/y", urlStore.absoluteUrl("http://x/y"))
        assertNull(urlStore.absoluteUrl("ftp://x"))
        assertNull(urlStore.absoluteUrl("relative/path"))
    }
}
