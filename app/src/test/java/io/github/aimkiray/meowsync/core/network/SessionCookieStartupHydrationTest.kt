package io.github.aimkiray.meowsync.core.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class SessionCookieStartupHydrationTest {
    private val origin = checkNotNull(HttpOrigin.of("https", "server.test", 443))
    private val cookie = SessionCookie("ms_session", "session", Long.MAX_VALUE, secure = true, path = "/base")

    @Test
    fun `deferred store retries a failed read without opening or losing the scoped session`() {
        val store = StrictStore()
        store.seed()
        store.failRead = true
        val sessions = SessionCookies(store, { 0L }, initiallyReady = false)
        assertEquals(0, store.reads)
        assertThrows(IOException::class.java) { sessions.finishServerSwitch() }
        assertEquals(0, store.saves)
        assertNull(sessions.generation())
        assertTrue(sessions.cookiesForRequest(origin, "/base").isEmpty())

        store.failRead = false
        sessions.finishServerSwitch()
        assertNotNull(sessions.generation())
        assertEquals("session", sessions.cookiesForRequest(origin, "/base/track").single().value)
        assertTrue(sessions.cookiesForRequest(origin, "/base-other").isEmpty())
        sessions.beginServerSwitch()
        sessions.finishServerSwitch()
        assertEquals(3, store.reads)
    }

    @Test
    fun `failed early clear is durably retried instead of hydrating revoked cookies`() {
        val store = StrictStore()
        store.seed()
        val sessions = SessionCookies(store, { 0L }, initiallyReady = false)
        store.failSave = true
        assertThrows(IOException::class.java) { sessions.clear() }
        assertThrows(IOException::class.java) { sessions.finishServerSwitch() }
        assertNull(sessions.generation())
        assertEquals(0, store.reads)

        store.failSave = false
        sessions.finishServerSwitch()
        assertNotNull(sessions.generation())
        assertNull(store.value)
        assertEquals(0, store.reads)
        assertTrue(sessions.cookiesForRequest(origin, "/base").isEmpty())
    }

    @Test
    fun `only bad cookie payload triggers durable clear before opening and failed clear can retry`() {
        val store = StrictStore().apply { value = "bad-json"; failSave = true }
        val sessions = SessionCookies(store, { 0L }, initiallyReady = false)
        assertThrows(IOException::class.java) { sessions.finishServerSwitch() }
        assertEquals(1, store.saves)
        assertNull(sessions.generation())
        assertEquals("bad-json", store.value)

        store.failSave = false
        sessions.finishServerSwitch()
        assertNotNull(sessions.generation())
        assertEquals(2, store.saves)
        assertNull(store.value)
        assertTrue(sessions.cookiesForRequest(origin, "/base").isEmpty())
    }

    @Test
    fun `ordinary Android-style store does not clear bad cookie payload`() {
        val store = MemoryStore().apply { value = "bad-json" }
        val sessions = SessionCookies(store, { 0L }, initiallyReady = false)
        sessions.finishServerSwitch()
        assertNotNull(sessions.generation())
        assertEquals(0, store.saves)
        assertEquals("bad-json", store.value)
    }

    @Test
    fun `ordinary Android-style store keeps eager best effort hydration even when initially closed`() {
        val backing = MemoryStore()
        backing.seed()
        val sessions = SessionCookies(backing, { 0L }, initiallyReady = false)
        assertEquals(1, backing.reads)
        assertTrue(sessions.cookiesForRequest(origin, "/base").isEmpty())
        sessions.finishServerSwitch()
        assertEquals("session", sessions.cookiesForRequest(origin, "/base").single().value)

        backing.failRead = true
        val failed = SessionCookies(backing, { 0L }, initiallyReady = false)
        failed.finishServerSwitch()
        assertNotNull(failed.generation())
        assertTrue(failed.cookiesForRequest(origin, "/base").isEmpty())
        assertEquals(2, backing.reads)
    }

    private fun MemoryStore.seed() {
        SessionCookies(this) { 0L }.saveResponseCookies(origin, listOf(cookie))
        reads = 0
        saves = 0
    }

    private class StrictStore : MemoryStore(), StartupHydratingCookieStore

    private open class MemoryStore : CookieStore {
        var value: String? = null
        var reads = 0
        var saves = 0
        var failRead = false
        var failSave = false
        override fun load(): String? {
            reads++
            if (failRead) throw IOException("injected read failure")
            return value
        }
        override fun save(serialized: String?) {
            saves++
            if (failSave) throw IOException("injected save failure")
            value = serialized
        }
    }
}
