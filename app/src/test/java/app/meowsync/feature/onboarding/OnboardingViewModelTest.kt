package app.meowsync.feature.onboarding

import app.cash.turbine.test
import app.meowsync.core.data.SettingsRepository
import app.meowsync.core.model.AuthStatus
import app.meowsync.core.model.AuthStatusResponse
import app.meowsync.core.network.PingRepository
import app.meowsync.core.network.SessionCookieJar
import app.meowsync.core.network.SessionManager
import app.meowsync.core.util.JsonUtil
import app.meowsync.feature.FakeCookieStore
import app.meowsync.feature.FakeMeowSyncApi
import app.meowsync.feature.awaitRealCondition
import app.meowsync.feature.fakeSettingsRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * §13.1 onboarding → §4.2 三态决策路由：
 * ping（MockWebServer 真链路）→ setServerUrl → authStatus →
 * home / login / login?setup=true；改地址清 CookieJar。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class OnboardingViewModelTest {

    private lateinit var server: MockWebServer
    private lateinit var cookieStore: FakeCookieStore
    private lateinit var api: FakeMeowSyncApi

    @Before
    fun setUp() {
        Dispatchers.setMain(StandardTestDispatcher())
        server = MockWebServer()
        server.start()
        cookieStore = FakeCookieStore()
        api = FakeMeowSyncApi()
    }

    @After
    fun tearDown() {
        server.shutdown()
        Dispatchers.resetMain()
    }

    private fun newViewModel(): Pair<OnboardingViewModel, SettingsRepository> {
        val settings = fakeSettingsRepository()
        val vm = OnboardingViewModel(
            pingRepository = PingRepository(OkHttpClient(), JsonUtil.json),
            settings = settings,
            api = api,
            sessionManager = SessionManager(SessionCookieJar(cookieStore)),
            cookieJar = SessionCookieJar(cookieStore),
            json = JsonUtil.json,
        )
        return vm to settings
    }

    private fun enqueuePing(ok: Boolean) {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"ok":$ok}"""),
        )
    }

    private fun status(
        authEnabled: Boolean,
        setupRequired: Boolean = false,
        authenticated: Boolean = false,
        username: String? = null,
    ) = AuthStatusResponse(200, AuthStatus(authEnabled, setupRequired, authenticated, username))

    @Test
    fun `status fetch failure routes to home and saves url`() = runTest {
        enqueuePing(ok = true)
        api.statusProvider = { throw java.io.IOException("status unreachable") }
        val (vm, settings) = newViewModel()
        val url = server.url("/").toString()

        vm.navEvents.test {
            vm.onInputChange(url)
            vm.submit()
            assertEquals(NavTarget("home", clearBackStack = true), awaitItem())
        }
        assertEquals(url, settings.serverUrl.first())
    }

    @Test
    fun `authEnabled unauthenticated routes to login`() = runTest {
        enqueuePing(ok = true)
        api.statusProvider = { status(authEnabled = true, authenticated = false) }
        val (vm, _) = newViewModel()

        vm.navEvents.test {
            vm.onInputChange(server.url("/").toString())
            vm.submit()
            assertEquals(NavTarget("login"), awaitItem())
        }
    }

    @Test
    fun `setupRequired routes to setup-mode login`() = runTest {
        enqueuePing(ok = true)
        // 服务端实线：setupRequired = !authEnabled——待初始化部署回 F&&T
        api.statusProvider = { status(authEnabled = false, setupRequired = true) }
        val (vm, _) = newViewModel()

        vm.navEvents.test {
            vm.onInputChange(server.url("/").toString())
            vm.submit()
            assertEquals(NavTarget("login?setup=true"), awaitItem())
        }
    }

    @Test
    fun `authenticated deploy routes to home`() = runTest {
        enqueuePing(ok = true)
        api.statusProvider = { status(authEnabled = true, authenticated = true, username = "meow") }
        val (vm, _) = newViewModel()

        vm.navEvents.test {
            vm.onInputChange(server.url("/").toString())
            vm.submit()
            assertEquals(NavTarget("home", clearBackStack = true), awaitItem())
        }
    }

    @Test
    fun `ping failure shows error and does not navigate`() = runTest {
        enqueuePing(ok = false)
        val (vm, settings) = newViewModel()

        vm.navEvents.test {
            vm.onInputChange(server.url("/").toString())
            vm.submit()
            // 等探活协程跑完（真实 IO）再断言错误态——{ok:false} 归因为 BadResponse
            awaitRealCondition { !vm.uiState.value.checking }
            expectNoEvents()
            assertNotNull(vm.uiState.value.error)
            assertTrue(vm.uiState.value.error!!.contains("响应异常"))
            assertEquals("", settings.serverUrl.first())
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `server url change clears cookie jar`() = runTest {
        enqueuePing(ok = true)
        api.statusProvider = { status(authEnabled = true, authenticated = true, username = "meow") }
        val (vm, settings) = newViewModel()
        settings.setServerUrl("http://old.lan:3101/")
        cookieStore.stored = "[]"          // 已有持久化会话
        cookieStore.saves.clear()

        vm.navEvents.test {
            vm.onInputChange(server.url("/").toString())
            vm.submit()
            awaitItem()                     // home
        }
        assertEquals(null, cookieStore.stored)
        assertTrue(cookieStore.saves.last() == null)
    }

    @Test
    fun `same url save keeps cookie jar`() = runTest {
        enqueuePing(ok = true)
        api.statusProvider = { status(authEnabled = true, authenticated = true, username = "meow") }
        val (vm, settings) = newViewModel()
        val url = server.url("/").toString()
        settings.setServerUrl(url)
        cookieStore.stored = "[]"
        cookieStore.saves.clear()

        vm.navEvents.test {
            vm.onInputChange(url)
            vm.submit()
            awaitItem()
        }
        assertEquals("[]", cookieStore.stored)   // 未 clear
    }

    @Test
    fun `invalid input blocks submit`() = runTest {
        val (vm, _) = newViewModel()
        vm.navEvents.test {
            vm.onInputChange("not a url at all ::::")
            vm.submit()
            expectNoEvents()
            assertNull(vm.uiState.value.normalized.url)
            assertNotNull(vm.uiState.value.error)
            cancelAndIgnoreRemainingEvents()
        }
    }
}
