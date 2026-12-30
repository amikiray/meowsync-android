package io.github.aimkiray.meowsync.feature.login

import androidx.lifecycle.SavedStateHandle
import app.cash.turbine.test
import io.github.aimkiray.meowsync.core.data.SettingsRepository
import io.github.aimkiray.meowsync.core.model.AuthStatus
import io.github.aimkiray.meowsync.core.model.AuthStatusResponse
import io.github.aimkiray.meowsync.core.model.AuthUser
import io.github.aimkiray.meowsync.core.model.AuthUserResponse
import io.github.aimkiray.meowsync.core.network.ApiException
import io.github.aimkiray.meowsync.core.network.SessionCookieJar
import io.github.aimkiray.meowsync.core.network.SessionManager
import io.github.aimkiray.meowsync.core.util.JsonUtil
import io.github.aimkiray.meowsync.feature.FakeCookieStore
import io.github.aimkiray.meowsync.feature.FakeMeowSyncApi
import io.github.aimkiray.meowsync.feature.fakeSettingsRepository
import io.github.aimkiray.meowsync.feature.onboarding.NavTarget
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** §4.2 错误文案归一（loginErrorMessage 纯函数） */
class LoginErrorMessageTest {

    @Test
    fun `401 login is credential error`() {
        assertEquals(
            "用户名或密码错误",
            loginErrorMessage(ApiException(401, "bad credentials", 401), isSetup = false),
        )
    }

    @Test
    fun `429 is rate limit copy`() {
        assertEquals(
            "请求太频繁，请稍后再试",
            loginErrorMessage(ApiException(429, "rate limited", 429), isSetup = false),
        )
    }

    @Test
    fun `409 setup means admin exists`() {
        assertEquals(
            "管理员已存在，请直接登录",
            loginErrorMessage(ApiException(409, "conflict", 409), isSetup = true),
        )
    }

    @Test
    fun `other api exception passes message through`() {
        assertEquals(
            "服务炸了",
            loginErrorMessage(ApiException(500, "服务炸了", 500), isSetup = false),
        )
    }

    @Test
    fun `io exception maps to network error`() {
        assertEquals(
            "网络错误：无法连接服务器",
            loginErrorMessage(IOException("timeout"), isSetup = false),
        )
    }
}

/**
 * §13.1 login 屏：setup/login 双模、401/429/409 差异化文案、
 * 成功 → home 清栈；authEnabled=false 防护性直达 home。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class LoginViewModelTest {

    private lateinit var api: FakeMeowSyncApi
    private lateinit var sessionManager: SessionManager

    @Before
    fun setUp() {
        Dispatchers.setMain(StandardTestDispatcher())
        api = FakeMeowSyncApi()
        sessionManager = SessionManager(SessionCookieJar(FakeCookieStore()))
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun status(
        authEnabled: Boolean = true,
        setupRequired: Boolean = false,
        authenticated: Boolean = false,
        username: String? = null,
    ) = AuthStatusResponse(200, AuthStatus(authEnabled, setupRequired, authenticated, username))

    private fun newViewModel(
        setupArg: Any? = null,
        settings: SettingsRepository = fakeSettingsRepository(),
    ): LoginViewModel =
        LoginViewModel(
            api = api,
            sessionManager = sessionManager,
            json = JsonUtil.json,
            settings = settings,
            savedStateHandle = SavedStateHandle(
                if (setupArg == null) emptyMap() else mapOf("setup" to setupArg),
            ),
        )

    @Test
    fun `open deploy defensively routes to home on init`() = runTest {
        // 已初始化开放部署（setupRequired=!authEnabled 实域）：authEnabled=false → home
        api.statusProvider = {
            status(authEnabled = false, setupRequired = false, authenticated = true)
        }
        val vm = newViewModel()
        vm.navEvents.test {
            advanceUntilIdle()
            assertEquals(NavTarget("home", clearBackStack = true), awaitItem())
        }
    }

    @Test
    fun `probe failure leaves form without navigation`() = runTest {
        api.statusProvider = { throw IOException("unreachable") }
        val vm = newViewModel()
        vm.navEvents.test {
            advanceUntilIdle()
            expectNoEvents()
            cancelAndIgnoreRemainingEvents()
        }
        assertFalse(vm.uiState.value.submitting)
    }

    @Test
    fun `setup pending deploy corrects login mode to setup`() = runTest {
        // 落 login 模式但服务端待初始化（F&&T 实组合）→ 纠正到 setup 页
        api.statusProvider = { status(authEnabled = false, setupRequired = true) }
        val vm = newViewModel()
        vm.navEvents.test {
            advanceUntilIdle()
            assertEquals(NavTarget("login?setup=true", clearBackStack = true), awaitItem())
        }
    }

    @Test
    fun `setup done deploy corrects setup mode to login`() = runTest {
        // 手输 login?setup=true 但初始化已完成（T&&F 实组合）→ 纠回普通登录
        api.statusProvider = {
            status(authEnabled = true, setupRequired = false, authenticated = false)
        }
        val vm = newViewModel(setupArg = true)
        vm.navEvents.test {
            advanceUntilIdle()
            assertEquals(NavTarget("login", clearBackStack = true), awaitItem())
        }
    }

    @Test
    fun `already authenticated deploy routes to home`() = runTest {
        api.statusProvider = { status(authEnabled = true, authenticated = true) }
        val vm = newViewModel()
        vm.navEvents.test {
            advanceUntilIdle()
            assertEquals(NavTarget("home", clearBackStack = true), awaitItem())
        }
    }

    @Test
    fun `login success navigates home and marks session`() = runTest {
        var loggedIn = false
        api.statusProvider = { status(authenticated = loggedIn, username = "meow") }
        api.loginResponder = {
            loggedIn = true
            AuthUserResponse(200, AuthUser(it.username))
        }
        val vm = newViewModel()
        vm.navEvents.test {
            advanceUntilIdle()            // 防护性检查不触发（authEnabled 且未登录）
            vm.onUsernameChange("meow")
            vm.onPasswordChange("secret")
            vm.submit()
            advanceUntilIdle()
            assertEquals(NavTarget("home", clearBackStack = true), awaitItem())
        }
        assertEquals(SessionManager.SessionState.LOGGED_IN, sessionManager.state.value)
        assertEquals("meow", sessionManager.username.value)
    }

    @Test
    fun `login 401 shows credential error`() = runTest {
        api.statusProvider = { status() }
        api.loginResponder = { throw ApiException(401, "用户名或密码错误", 401) }
        val vm = newViewModel()
        vm.navEvents.test {
            advanceUntilIdle()
            vm.onUsernameChange("meow")
            vm.onPasswordChange("wrong")
            vm.submit()
            advanceUntilIdle()
            expectNoEvents()
            assertEquals("用户名或密码错误", vm.uiState.value.error)
            assertFalse(vm.uiState.value.submitting)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `login 429 shows rate limit error`() = runTest {
        api.statusProvider = { status() }
        api.loginResponder = { throw ApiException(429, "too many", 429) }
        val vm = newViewModel()
        vm.navEvents.test {
            advanceUntilIdle()
            vm.onUsernameChange("meow")
            vm.onPasswordChange("x")
            vm.submit()
            advanceUntilIdle()
            expectNoEvents()
            assertTrue(vm.uiState.value.error!!.contains("太频繁"))
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `setup mode calls authSetup and navigates home`() = runTest {
        var created = false
        // 服务端实域 setupRequired=!authEnabled：建号前 F&&T，建号后 T&&F+authenticated
        api.statusProvider = {
            status(
                authEnabled = created,
                setupRequired = !created,
                authenticated = created,
                username = "root",
            )
        }
        api.setupResponder = {
            created = true
            AuthUserResponse(200, AuthUser(it.username))
        }
        val vm = newViewModel(setupArg = "true")
        assertTrue(vm.isSetup)
        vm.navEvents.test {
            advanceUntilIdle()
            vm.onUsernameChange("root")
            vm.onPasswordChange("pw123456")
            vm.onConfirmChange("pw123456")
            vm.submit()
            advanceUntilIdle()
            assertEquals(NavTarget("home", clearBackStack = true), awaitItem())
        }
        assertEquals(1, api.setupBodies.size)
        assertEquals(0, api.loginBodies.size)
    }

    @Test
    fun `setup 409 shows admin-exists error`() = runTest {
        api.statusProvider = { status(authEnabled = false, setupRequired = true) }
        api.setupResponder = { throw ApiException(409, "admin exists", 409) }
        val vm = newViewModel(setupArg = true)
        assertTrue(vm.isSetup)
        vm.navEvents.test {
            advanceUntilIdle()
            vm.onUsernameChange("x")
            vm.onPasswordChange("pw")
            vm.onConfirmChange("pw")
            vm.submit()
            advanceUntilIdle()
            expectNoEvents()
            assertEquals("管理员已存在，请直接登录", vm.uiState.value.error)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `setup confirm mismatch blocks submit without api call`() = runTest {
        api.statusProvider = { status(authEnabled = false, setupRequired = true) }
        val vm = newViewModel(setupArg = "true")
        vm.navEvents.test {
            advanceUntilIdle()
            vm.onUsernameChange("x")
            vm.onPasswordChange("a")
            vm.onConfirmChange("b")
            vm.submit()
            advanceUntilIdle()
            expectNoEvents()
            assertNotNull(vm.uiState.value.error)
            assertEquals(0, api.setupBodies.size)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `changeServer emits onboarding nav target`() = runTest {
        // §14 改址出口：onboarding 入栈在 login 之上，不清栈（返回键回本页）
        val vm = newViewModel()
        vm.navEvents.test {
            vm.changeServer()
            assertEquals(NavTarget("onboarding"), awaitItem())
        }
    }

    @Test
    fun `serverUrl flows into uiState`() = runTest {
        val settings = fakeSettingsRepository(StandardTestDispatcher(testScheduler))
        settings.setServerUrl("http://a:3101/")
        val vm = newViewModel(settings = settings)
        advanceUntilIdle()
        assertEquals("http://a:3101/", vm.uiState.value.serverUrl)
    }
}
