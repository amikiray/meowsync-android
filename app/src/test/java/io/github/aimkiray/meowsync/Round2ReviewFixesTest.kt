package io.github.aimkiray.meowsync

import androidx.compose.ui.unit.dp
import io.github.aimkiray.meowsync.core.model.AuthStatus
import io.github.aimkiray.meowsync.core.model.OkResponse
import io.github.aimkiray.meowsync.core.network.CookieStore
import io.github.aimkiray.meowsync.core.network.MeowSyncApi
import io.github.aimkiray.meowsync.core.network.OkHttpSessionCookieJar
import io.github.aimkiray.meowsync.core.network.SessionCookie
import io.github.aimkiray.meowsync.core.network.SessionCookies
import io.github.aimkiray.meowsync.core.network.SessionManager
import io.github.aimkiray.meowsync.core.network.httpOrigin
import io.github.aimkiray.meowsync.ui.ipod.CoverFlowCaptionBottomMargin
import io.github.aimkiray.meowsync.ui.ipod.CoverFlowCaptionGap
import io.github.aimkiray.meowsync.ui.ipod.CoverFlowCaptionSubtitleLine
import io.github.aimkiray.meowsync.ui.ipod.CoverFlowCaptionTitleLine
import io.github.aimkiray.meowsync.ui.ipod.coverFlowCaptionReserve
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class Round2ReviewFixesTest {

    @Test
    fun `SessionManager logout sends authLogout while session cookies are still present and then clears`() = runTest {
        var saved: String? = null
        val store = object : CookieStore {
            override fun load(): String? = saved
            override fun save(serialized: String?) { saved = serialized }
        }
        val cookies = SessionCookies(store, { 1_000L })
        val jar = OkHttpSessionCookieJar(cookies)
        val manager = SessionManager(jar)
        val origin = "http://127.0.0.1:3101/".toHttpUrl().httpOrigin()!!
        cookies.saveResponseCookies(origin, listOf(SessionCookie("ms_session", "tok1", Long.MAX_VALUE)))
        manager.applyStatus(AuthStatus(authEnabled = true, authenticated = true, username = "alice"))

        var cookiesPresentDuringLogout = false
        val api = object : MeowSyncApi by stubApiForLogout() {
            override suspend fun authLogout(): OkResponse {
                cookiesPresentDuringLogout = cookies.cookiesForRequest(origin, "/").isNotEmpty()
                return OkResponse(code = 200)
            }
        }

        manager.logout(api, timeoutMs = 1_500L)

        assertTrue("Cookie must still be present when POST /auth/logout runs", cookiesPresentDuringLogout)
        assertTrue("Cookie must be cleared after logout completes", cookies.cookiesForRequest(origin, "/").isEmpty())
        assertEquals(SessionManager.SessionState.LOGGED_OUT, manager.state.value)
        assertTrue(manager.consumeVoluntaryLogoutEdge())
    }

    @Test
    fun `SessionManager logout with bounded timeout still clears cookies if server hangs`() = runTest {
        var saved: String? = null
        val store = object : CookieStore {
            override fun load(): String? = saved
            override fun save(serialized: String?) { saved = serialized }
        }
        val cookies = SessionCookies(store, { 1_000L })
        val jar = OkHttpSessionCookieJar(cookies)
        val manager = SessionManager(jar)
        val origin = "http://127.0.0.1:3101/".toHttpUrl().httpOrigin()!!
        cookies.saveResponseCookies(origin, listOf(SessionCookie("ms_session", "tok1", Long.MAX_VALUE)))
        manager.applyStatus(AuthStatus(authEnabled = true, authenticated = true, username = "alice"))

        val neverCompletes = CompletableDeferred<Unit>()
        val api = object : MeowSyncApi by stubApiForLogout() {
            override suspend fun authLogout(): OkResponse {
                neverCompletes.await()
                return OkResponse(code = 200)
            }
        }

        manager.logout(api, timeoutMs = 1_500L)

        assertTrue("Cookie must be cleared even when /auth/logout times out", cookies.cookiesForRequest(origin, "/").isEmpty())
        assertEquals(SessionManager.SessionState.LOGGED_OUT, manager.state.value)
        assertTrue(manager.consumeVoluntaryLogoutEdge())
    }

    @Test
    fun `coverFlowCaptionReserve includes bottom bezel clearance`() {
        val expected = CoverFlowCaptionGap + CoverFlowCaptionTitleLine +
            CoverFlowCaptionSubtitleLine + CoverFlowCaptionBottomMargin
        assertEquals(expected, coverFlowCaptionReserve())
        assertTrue(CoverFlowCaptionBottomMargin >= 6.dp)
    }

    private fun stubApiForLogout(): MeowSyncApi = java.lang.reflect.Proxy.newProxyInstance(
        MeowSyncApi::class.java.classLoader,
        arrayOf(MeowSyncApi::class.java),
        java.lang.reflect.InvocationHandler { _, m, _ ->
            error("Unexpected MeowSyncApi call: ${m.name}")
        },
    ) as MeowSyncApi
}
