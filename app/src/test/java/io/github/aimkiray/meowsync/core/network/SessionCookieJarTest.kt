package io.github.aimkiray.meowsync.core.network

import okhttp3.Cookie
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** §6.2 SessionCookieJar：ms_session 持久化 roundtrip（纯 JVM，CookieStore 内存 fake） */
class SessionCookieJarTest {

    private val url = "http://192.168.1.5:3101/".toHttpUrl()
    private val otherUrl = "http://10.0.0.2:3101/".toHttpUrl()

    /** 与服务端 Set-Cookie 同形态：session cookie（无 Expires → expiresAt=MAX_VALUE） */
    private fun msSession(value: String): Cookie =
        Cookie.parse(url, "ms_session=$value; Path=/; HttpOnly")!!

    private val expiredCookie: Cookie =
        Cookie.parse(url, "ms_session=gone; Path=/; Expires=Thu, 01 Jan 1970 00:00:00 GMT")!!

    @Test
    fun `save 后同 host 回带，跨 host 隔离`() {
        val jar = SessionCookieJar(InMemoryCookieStore())
        jar.saveFromResponse(url, listOf(msSession("abc")))
        assertEquals("abc", jar.loadForRequest(url).single().value)
        assertTrue(jar.loadForRequest(otherUrl).isEmpty())
    }

    @Test
    fun `非 ms_session 不持久化`() {
        val store = InMemoryCookieStore()
        val jar = SessionCookieJar(store)
        val other = Cookie.parse(url, "other=x; Path=/")!!
        jar.saveFromResponse(url, listOf(other))
        assertTrue(jar.loadForRequest(url).isEmpty())
        assertTrue(store.raw == null)
    }

    @Test
    fun `持久化 roundtrip - 新实例从 store 回填`() {
        val store = InMemoryCookieStore()
        SessionCookieJar(store).saveFromResponse(url, listOf(msSession("persisted")))
        val jar2 = SessionCookieJar(store)   // 模拟冷启动重建
        assertEquals("persisted", jar2.loadForRequest(url).single().value)
    }

    @Test
    fun `过期 cookie 不回带且被剔除`() {
        val jar = SessionCookieJar(InMemoryCookieStore())
        jar.saveFromResponse(url, listOf(expiredCookie))
        assertTrue(jar.loadForRequest(url).isEmpty())
    }

    @Test
    fun `清空语义 - 服务端下发空值即移除`() {
        val jar = SessionCookieJar(InMemoryCookieStore())
        jar.saveFromResponse(url, listOf(msSession("abc")))
        jar.saveFromResponse(url, listOf(expiredCookie))
        assertTrue(jar.loadForRequest(url).isEmpty())
    }

    @Test
    fun `Secure cookie 不回带到同 host 的 http 请求`() {
        val httpsUrl = "https://192.168.1.5:3101/".toHttpUrl()
        val jar = SessionCookieJar(InMemoryCookieStore())
        val secure = Cookie.parse(httpsUrl, "ms_session=s; Path=/; Secure")!!
        jar.saveFromResponse(httpsUrl, listOf(secure))
        assertTrue(jar.loadForRequest(url).isEmpty())          // http 明文不外发
        assertEquals("s", jar.loadForRequest(httpsUrl).single().value)
    }

    @Test
    fun `Path 和完整 origin 在冷启动后仍生效`() {
        val apiUrl = "http://192.168.1.5:3101/api/x".toHttpUrl()
        val store = InMemoryCookieStore()
        SessionCookieJar(store).saveFromResponse(apiUrl, listOf(Cookie.parse(apiUrl, "ms_session=p; Path=/api")!!))
        val jar = SessionCookieJar(store)
        assertEquals("p", jar.loadForRequest(apiUrl).single().value)
        assertTrue(jar.loadForRequest(url).isEmpty())
        assertTrue(jar.loadForRequest(apiUrl.newBuilder().port(3102).build()).isEmpty())
        assertTrue(jar.loadForRequest(apiUrl.newBuilder().scheme("https").build()).isEmpty())
        assertTrue(jar.loadForRequest(apiUrl.newBuilder().encodedPath("/api-other/a").build()).isEmpty())
    }

    @Test
    fun `legacy host-only cookie is discarded and cleared`() {
        val store = InMemoryCookieStore()
        store.save("""[{"host":"192.168.1.5","name":"ms_session","value":"old-fixture","expiresAt":9223372036854775807}]""")
        assertTrue(SessionCookieJar(store).loadForRequest(url).isEmpty())
        assertTrue(store.raw == null)
    }

    @Test
    fun `Set-Cookie from a pre-clear call cannot restore the session`() {
        val store = InMemoryCookieStore()
        val jar = SessionCookieJar(store)
        val generation = jar.generation()
        jar.clear()
        jar.saveFromResponse(url, listOf(msSession("stale-fixture")), generation)
        assertTrue(jar.loadForRequest(url).isEmpty())
        assertTrue(store.raw == null)
    }

    @Test
    fun `clear 清空内存与持久层`() {
        val store = InMemoryCookieStore()
        val jar = SessionCookieJar(store)
        jar.saveFromResponse(url, listOf(msSession("abc")))
        jar.clear()
        assertTrue(jar.loadForRequest(url).isEmpty())
        assertTrue(store.raw == null)
    }
}
