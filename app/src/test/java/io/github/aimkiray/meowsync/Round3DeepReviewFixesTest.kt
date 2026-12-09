package io.github.aimkiray.meowsync

import io.github.aimkiray.meowsync.core.data.FakeConnectivityObserver
import io.github.aimkiray.meowsync.core.model.AuthStatus
import io.github.aimkiray.meowsync.core.model.AuthStatusResponse
import io.github.aimkiray.meowsync.core.model.OkResponse
import io.github.aimkiray.meowsync.core.network.CookieStore
import io.github.aimkiray.meowsync.core.network.FakeServerUrlStore
import io.github.aimkiray.meowsync.core.network.MeowSyncApi
import io.github.aimkiray.meowsync.core.network.OkHttpSessionCookieJar
import io.github.aimkiray.meowsync.core.network.PingRepository
import io.github.aimkiray.meowsync.core.network.ServerReachability
import io.github.aimkiray.meowsync.core.network.SessionCookie
import io.github.aimkiray.meowsync.core.network.SessionCookies
import io.github.aimkiray.meowsync.core.network.SessionManager
import io.github.aimkiray.meowsync.core.network.httpOrigin
import io.github.aimkiray.meowsync.core.util.JsonUtil
import io.github.aimkiray.meowsync.feature.FakeMeowSyncApi
import io.github.aimkiray.meowsync.feature.fakeSettingsRepository
import io.github.aimkiray.meowsync.feature.settings.SettingsViewModel
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class Round3DeepReviewFixesTest {

    @Test
    fun `SettingsViewModel logout cancels in-flight refreshAccount so late authStatus cannot abort logout`() = runTest {
        val scheduler = TestCoroutineScheduler()
        val main = StandardTestDispatcher(scheduler)
        Dispatchers.setMain(main)
        try {
            var saved: String? = null
            val store = object : CookieStore {
                override fun load(): String? = saved
                override fun save(serialized: String?) { saved = serialized }
            }
            val cookies = SessionCookies(store, { 1_000L })
            val jar = OkHttpSessionCookieJar(cookies)
            val sessionManager = SessionManager(jar)
            val origin = "http://127.0.0.1:3101/".toHttpUrl().httpOrigin()!!
            cookies.saveResponseCookies(origin, listOf(SessionCookie("ms_session", "tok1", Long.MAX_VALUE)))
            sessionManager.applyStatus(AuthStatus(authEnabled = true, authenticated = true, username = "alice"))

            val authStatusGate = CompletableDeferred<Unit>()
            val logoutGate = CompletableDeferred<Unit>()
            val api = object : MeowSyncApi by FakeMeowSyncApi() {
                override suspend fun authStatus(): AuthStatusResponse {
                    authStatusGate.await()
                    return AuthStatusResponse(
                        code = 200,
                        data = AuthStatus(authEnabled = true, authenticated = true, username = "alice"),
                    )
                }

                override suspend fun authLogout(): OkResponse {
                    logoutGate.await()
                    return OkResponse(code = 200)
                }
            }

            val settings = fakeSettingsRepository()
            val pingRepo = PingRepository(OkHttpClient(), JsonUtil.json)
            val vm = SettingsViewModel(
                settings = settings,
                api = api,
                sessionManager = sessionManager,
                pingRepository = pingRepo,
                json = JsonUtil.json,
                appScope = backgroundScope,
            )
            // init() launched refreshAccount() which is now suspended inside api.authStatus()
            scheduler.runCurrent()

            // User taps logout; logout() must cancel refreshAccount() BEFORE awaiting api.authLogout()
            vm.logout()
            scheduler.runCurrent()

            // Even if the old authStatus gate releases while authLogout is still in flight,
            // refreshAccount() was cancelled and cannot bump sessionGen.
            authStatusGate.complete(Unit)
            scheduler.runCurrent()

            logoutGate.complete(Unit)
            scheduler.advanceUntilIdle()

            val target = vm.navEvents.first()
            assertEquals("login", target.route)
            assertTrue(target.clearBackStack)
            assertEquals(SessionManager.SessionState.LOGGED_OUT, sessionManager.state.value)
            assertTrue(cookies.cookiesForRequest(origin, "/").isEmpty())
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun `ServerReachability stale ping failure from old server does not overwrite new server reachable state`() = runBlocking {
        val pingStarted = CountDownLatch(1)
        val allowPingReturn = CountDownLatch(1)
        val serverA = MockWebServer()
        serverA.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                pingStarted.countDown()
                allowPingReturn.await(5, TimeUnit.SECONDS)
                // Non-meowsync 200 body -> PingResult.Fail.BadResponse -> reachable = false
                return MockResponse().setResponseCode(200).setBody("not meowsync")
            }
        }
        val serverB = MockWebServer()
        serverB.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                MockResponse().setResponseCode(200).setBody("""{"ok":true}""")
        }
        serverA.start()
        serverB.start()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val urlStore = FakeServerUrlStore()
            urlStore.url = serverA.url("/")
            val repo = PingRepository(OkHttpClient(), JsonUtil.json)
            val reachability = ServerReachability({ repo }, urlStore, FakeConnectivityObserver(), scope)

            assertTrue("Initial ping to ServerA should start", pingStarted.await(5, TimeUnit.SECONDS))

            // Switch to ServerB while ServerA's ping is still in-flight, and record live traffic on ServerB
            val bUrl = serverB.url("/")
            urlStore.url = bUrl
            reachability.noteContact(bUrl.host, bUrl.port)
            assertTrue(reachability.reachable.value)

            // Let stale ServerA ping return BadResponse (false)
            allowPingReturn.countDown()
            delay(300)

            assertTrue(
                "Stale ping failure from old ServerA must not clobber ServerB reachable state",
                reachability.reachable.value,
            )
        } finally {
            allowPingReturn.countDown()
            scope.cancel()
            serverA.shutdown()
            serverB.shutdown()
        }
    }
}
