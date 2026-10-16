package io.github.aimkiray.meowsync.core.network

import app.cash.turbine.test
import io.github.aimkiray.meowsync.core.model.AuthStatus
import java.io.IOException
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.test.runTest
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** §6.8 会话状态机：applyStatus 三态 + notifySessionExpired 同步入口 */
class SessionManagerTest {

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
    fun `applyStatus - 新部署 authEnabled=false+setupRequired=true 判 SETUP_REQUIRED 而非 OPEN`() {
        val m = manager()
        // 服务端 setupRequired = !authEnabled 严格互反：先判 setupRequired
        m.applyStatus(AuthStatus(authEnabled = false, setupRequired = true))
        assertEquals(SessionManager.SessionState.SETUP_REQUIRED, m.state.value)
    }

    @Test
    fun `applyStatus - OPEN 与 SETUP_REQUIRED 清 username`() {
        val m = manager()
        m.applyStatus(AuthStatus(authEnabled = true, authenticated = true, username = "meow"))
        assertEquals("meow", m.username.value)
        m.applyStatus(AuthStatus(authEnabled = false))
        assertEquals(SessionManager.SessionState.OPEN, m.state.value)
        assertNull(m.username.value)
        m.applyStatus(AuthStatus(authEnabled = true, authenticated = true, username = "meow"))
        m.applyStatus(AuthStatus(authEnabled = true, setupRequired = true))
        assertNull(m.username.value)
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

    @Test
    fun `notifySessionExpired - 已 LOGGED_OUT 幂等不发第二事件`() = runTest {
        val m = manager()
        m.events.test {
            m.notifySessionExpired()
            assertEquals(SessionManager.SessionEvent.SessionExpired, awaitItem())
            m.notifySessionExpired()   // 幂等闸：重复调用不再发事件
            expectNoEvents()
            cancelAndIgnoreRemainingEvents()
        }
        assertEquals(SessionManager.SessionState.LOGGED_OUT, m.state.value)
    }

    @Test
    fun `logout - CancellationException 向上传播且不落本地登出态`() = runTest {
        val m = manager()
        m.applyStatus(AuthStatus(authEnabled = true, authenticated = true, username = "meow"))
        val api = StubMeowSyncApi().apply {
            logoutResponder = { throw CancellationException("cancelled") }
        }
        try {
            m.logout(api)
            fail("expected CancellationException")
        } catch (e: CancellationException) {
            // 预期：取消不被吞
        }
        assertEquals(SessionManager.SessionState.LOGGED_IN, m.state.value)
        assertEquals("meow", m.username.value)
    }

    @Test
    fun `logout - 服务端 IO 失败仍完成本地登出`() = runTest {
        val m = manager()
        m.applyStatus(AuthStatus(authEnabled = true, authenticated = true, username = "meow"))
        val api = StubMeowSyncApi().apply {
            logoutResponder = { throw IOException("offline") }
        }
        m.logout(api)
        assertEquals(SessionManager.SessionState.LOGGED_OUT, m.state.value)
        assertNull(m.username.value)
    }

    @Test
    fun `logout - 置主动登出沿标记 consume 一次性`() = runTest {
        val m = manager()
        m.applyStatus(AuthStatus(authEnabled = true, authenticated = true, username = "meow"))
        assertFalse(m.consumeVoluntaryLogoutEdge())   // 未登出前无标记
        m.logout(StubMeowSyncApi())
        assertEquals(SessionManager.SessionState.LOGGED_OUT, m.state.value)
        assertTrue(m.consumeVoluntaryLogoutEdge())    // logout 入口置位
        assertFalse(m.consumeVoluntaryLogoutEdge())   // getAndSet 消费——至多吞一次沿
    }
}
