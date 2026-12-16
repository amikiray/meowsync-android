package io.github.aimkiray.meowsync.core.network

import io.github.aimkiray.meowsync.core.util.JsonUtil
import io.github.aimkiray.meowsync.di.buildOkHttpClient
import java.io.IOException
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
        assertNull(urlStore.absoluteUrl("//m701.music.126.net/a.mp3"))
    }

    @Test
    fun `resolveAbsoluteMediaUrl - 网易音频 CDN 明文自动升级 HTTPS 且保签名查询串`() {
        assertEquals(
            "https://m701.music.126.net/2026/a%20b.mp3?auth=1&sig=x%2Fy",
            resolveAbsoluteMediaUrl(
                "http://192.168.1.5:3101/",
                "http://m701.music.126.net/2026/a%20b.mp3?auth=1&sig=x%2Fy",
            ),
        )
        assertEquals(
            "https://m801.music.126.net/song.flac",
            resolveAbsoluteMediaUrl(null, "http://m801.music.126.net:80/song.flac"),
        )
        assertEquals(
            "https://music.126.net/song.mp3",
            resolveAbsoluteMediaUrl(null, "HTTP://MUSIC.126.NET/song.mp3"),
        )
        // 非默认端口或伪后缀域不误升级
        assertEquals(
            "http://m701.music.126.net:8080/song.mp3",
            resolveAbsoluteMediaUrl(null, "http://m701.music.126.net:8080/song.mp3"),
        )
        assertEquals(
            "http://evilmusic.126.net/song.mp3",
            resolveAbsoluteMediaUrl(null, "http://evilmusic.126.net/song.mp3"),
        )
    }

    @Test
    fun `resolveAbsoluteMediaUrl - HTTPS 反代同 host 明文回链升级为 baseUrl 同 origin`() {
        assertEquals(
            "https://music.example.com/audio-proxy/t/tok?r=1",
            resolveAbsoluteMediaUrl(
                "https://music.example.com/meowsync/",
                "http://music.example.com/audio-proxy/t/tok?r=1",
            ),
        )
        assertEquals(
            "https://music.example.com:8443/audio-proxy/t/tok",
            resolveAbsoluteMediaUrl(
                "https://music.example.com:8443/",
                "http://music.example.com/audio-proxy/t/tok",
            ),
        )
        assertEquals(
            "https://music.example.com:8443/audio-proxy/t/tok",
            resolveAbsoluteMediaUrl(
                "https://music.example.com:8443/",
                "http://music.example.com:8443/audio-proxy/t/tok",
            ),
        )
        // 异端口同 host 不误升级
        assertEquals(
            "http://music.example.com:9000/audio-proxy/t/tok",
            resolveAbsoluteMediaUrl(
                "https://music.example.com:8443/",
                "http://music.example.com:9000/audio-proxy/t/tok",
            ),
        )
        // 局域网 http base 保持 http
        assertEquals(
            "http://192.168.1.5:3101/audio-proxy/t/tok",
            resolveAbsoluteMediaUrl(
                "http://192.168.1.5:3101/",
                "http://192.168.1.5:3101/audio-proxy/t/tok",
            ),
        )
    }
}
