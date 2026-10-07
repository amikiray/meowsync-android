package app.meowsync.core.network

import okhttp3.Cookie
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** §6.2 SessionCookieJar：ms_session 持久化 roundtrip（纯 JVM，CookieStore 内存 fake） */
class SessionCookieJarTest {

    /** 内存 CookieStore —— 替代 SharedPreferences（loadForRequest 同步接口所限） */
    private class InMemoryCookieStore : CookieStore {
        var raw: String? = null
        override fun load(): String? = raw
        override fun save(serialized: String?) { raw = serialized }
    }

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
    fun `clear 清空内存与持久层`() {
        val store = InMemoryCookieStore()
        val jar = SessionCookieJar(store)
        jar.saveFromResponse(url, listOf(msSession("abc")))
        jar.clear()
        assertTrue(jar.loadForRequest(url).isEmpty())
        assertTrue(store.raw == null)
    }
}
