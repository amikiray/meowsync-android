package app.meowsync.core.network

import app.cash.turbine.test
import app.meowsync.core.model.AuthStatus
import kotlinx.coroutines.test.runTest
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** §6.8 会话状态机：applyStatus 三态 + notifySessionExpired 同步入口 */
class SessionManagerTest {

    private class InMemoryCookieStore : CookieStore {
        var raw: String? = null
        override fun load(): String? = raw
        override fun save(serialized: String?) { raw = serialized }
    }

    private fun manager(jar: SessionCookieJar = SessionCookieJar(InMemoryCookieStore())) =
        SessionManager(jar)

    @Test
    fun `applyStatus - 开放部署 OPEN`() {
        val m = manager()
        m.applyStatus(AuthStatus(authEnabled = false))
        assertEquals(SessionManager.SessionState.OPEN, m.state.value)
    }

    @Test
    fun `applyStatus - 需初始化 SETUP_REQUIRED`() {
        val m = manager()
        m.applyStatus(AuthStatus(authEnabled = true, setupRequired = true))
        assertEquals(SessionManager.SessionState.SETUP_REQUIRED, m.state.value)
    }

    @Test
    fun `applyStatus - 已登录与未登录`() {
        val m = manager()
        m.applyStatus(AuthStatus(authEnabled = true, authenticated = true, username = "meow"))
        assertEquals(SessionManager.SessionState.LOGGED_IN, m.state.value)
        assertEquals("meow", m.username.value)
        m.applyStatus(AuthStatus(authEnabled = true, authenticated = false))
        assertEquals(SessionManager.SessionState.LOGGED_OUT, m.state.value)
        assertNull(m.username.value)
    }

    @Test
    fun `notifySessionExpired - 清 cookie 置 LOGGED_OUT 并发事件`() = runTest {
        val jar = SessionCookieJar(InMemoryCookieStore())
        val m = manager(jar)
        m.events.test {
            m.notifySessionExpired()
            assertEquals(SessionManager.SessionEvent.SessionExpired, awaitItem())
            cancelAndIgnoreRemainingEvents()
        }
        assertEquals(SessionManager.SessionState.LOGGED_OUT, m.state.value)
        assertTrue(jar.loadForRequest("http://x".toHttpUrl()).isEmpty())
    }
}
