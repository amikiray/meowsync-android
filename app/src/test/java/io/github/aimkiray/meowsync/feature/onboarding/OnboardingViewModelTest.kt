package io.github.aimkiray.meowsync.feature.onboarding

import app.cash.turbine.test
import io.github.aimkiray.meowsync.core.data.FakeConnectivityObserver
import io.github.aimkiray.meowsync.core.data.FakeDownloadDao
import io.github.aimkiray.meowsync.core.data.FakePlaylistTombstoneDao
import io.github.aimkiray.meowsync.core.data.FakeSyncApi
import io.github.aimkiray.meowsync.core.data.FakeSyncMetaDao
import io.github.aimkiray.meowsync.core.data.FakeSyncStore
import io.github.aimkiray.meowsync.core.data.FakeSyncedKvDao
import io.github.aimkiray.meowsync.core.data.FakeSyncedPlaylistDao
import io.github.aimkiray.meowsync.core.data.PlaylistTombstoneEntity
import io.github.aimkiray.meowsync.core.data.ServerSwitchJanitor
import io.github.aimkiray.meowsync.core.data.SettingsRepository
import io.github.aimkiray.meowsync.core.data.SyncApplier
import io.github.aimkiray.meowsync.core.data.SyncRepository
import io.github.aimkiray.meowsync.core.download.DownloadLayout
import io.github.aimkiray.meowsync.core.download.testTrackDownloadManager
import io.github.aimkiray.meowsync.core.lyrics.LyricsRepository
import io.github.aimkiray.meowsync.core.model.AuthStatus
import io.github.aimkiray.meowsync.core.model.AuthStatusResponse
import io.github.aimkiray.meowsync.core.network.MusicRepository
import io.github.aimkiray.meowsync.core.network.PingRepository
import io.github.aimkiray.meowsync.core.network.SessionCookieJar
import io.github.aimkiray.meowsync.core.network.SessionManager
import io.github.aimkiray.meowsync.core.playback.FakeLocalFileLocator
import io.github.aimkiray.meowsync.core.playback.FakeQueueSnapshotDao
import io.github.aimkiray.meowsync.core.playback.QueueManager
import io.github.aimkiray.meowsync.core.playback.TrackRegistry
import io.github.aimkiray.meowsync.core.util.JsonUtil
import io.github.aimkiray.meowsync.feature.FakeCookieStore
import io.github.aimkiray.meowsync.feature.FakeMeowSyncApi
import io.github.aimkiray.meowsync.feature.awaitRealCondition
import io.github.aimkiray.meowsync.feature.fakeSettingsRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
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
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * §13.1 onboarding → §4.2 三态决策路由：
 * ping（MockWebServer 真链路）→ setServerUrl → authStatus →
 * home / login / login?setup=true；改地址清 CookieJar。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class OnboardingViewModelTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var server: MockWebServer
    private lateinit var cookieStore: FakeCookieStore
    private lateinit var api: FakeMeowSyncApi
    private lateinit var sessionManager: SessionManager
    private lateinit var tombstoneDao: FakePlaylistTombstoneDao
    private var dlCounter = 0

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

    /**
     * 真 `ServerSwitchJanitor` + 全内存 fake 依赖（仓库无 mock 框架）——
     * 「janitor 被调」以真实副作用断言：tombstoneDao.clearCalls /
     * settings.downloadToken 清除。
     */
    private fun newJanitor(
        settings: SettingsRepository,
        sessionManager: SessionManager,
    ): ServerSwitchJanitor {
        tombstoneDao = FakePlaylistTombstoneDao()
        val snapshotDao = FakeQueueSnapshotDao()
        val downloadDao = FakeDownloadDao()
        return ServerSwitchJanitor(
            settings = settings,
            syncRepository = SyncRepository(
                api = FakeSyncApi(),
                store = FakeSyncStore(),
                applier = SyncApplier(),
                json = JsonUtil.json,
                connectivity = FakeConnectivityObserver(),
                appScope = TestScope(),
            ),
            syncedPlaylistDao = FakeSyncedPlaylistDao(),
            syncedKvDao = FakeSyncedKvDao(),
            playlistTombstoneDao = tombstoneDao,
            syncMetaDao = FakeSyncMetaDao(),
            queueSnapshotDao = snapshotDao,
            queueManager = QueueManager(
                snapshotDao, JsonUtil.json, TrackRegistry(), settings, TestScope(),
            ),
            downloadManager = testTrackDownloadManager(
                dao = downloadDao,
                layout = DownloadLayout(tmp.newFolder("dl${dlCounter++}")) { Long.MAX_VALUE },
                settings = settings,
                connectivity = FakeConnectivityObserver(),
                scope = TestScope(),
            ),
            lyricsRepository = LyricsRepository(
                api, MusicRepository(api, JsonUtil.json), FakeLocalFileLocator(), JsonUtil.json,
            ),
            sessionManager = sessionManager,
        )
    }

    private fun newViewModel(
        settings: SettingsRepository = fakeSettingsRepository(),
    ): Pair<OnboardingViewModel, SettingsRepository> {
        sessionManager = SessionManager(SessionCookieJar(cookieStore))
        val vm = OnboardingViewModel(
            pingRepository = PingRepository(OkHttpClient(), JsonUtil.json),
            settings = settings,
            api = api,
            sessionManager = sessionManager,
            cookieJar = SessionCookieJar(cookieStore),
            janitor = newJanitor(settings, sessionManager),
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
    fun `server url change invokes janitor`() = runTest {
        enqueuePing(ok = true)
        api.statusProvider = { status(authEnabled = true, authenticated = true, username = "meow") }
        val (vm, settings) = newViewModel()
        settings.setServerUrl("http://old.lan:3101/")
        settings.setDownloadToken("tok-old")           // server-scope 凭据——待迁移清除
        tombstoneDao.upsert(PlaylistTombstoneEntity("p1", deletedAt = 1, pushed = false))

        vm.navEvents.test {
            vm.onInputChange(server.url("/").toString())
            vm.submit()
            awaitItem()                                // home
        }
        assertNull(settings.downloadToken.first())     // migrate() 实跑证据
        assertEquals(1, tombstoneDao.clearCalls)
        assertTrue(tombstoneDao.rows.isEmpty())
        // flip 在锁内实跑：新地址已由 migrate flip 写入（非锁外先行）
        assertEquals(server.url("/").toString(), settings.serverUrl.first())
    }

    @Test
    fun `same url does not invoke janitor`() = runTest {
        enqueuePing(ok = true)
        api.statusProvider = { status(authEnabled = true, authenticated = true, username = "meow") }
        val (vm, settings) = newViewModel()
        val url = server.url("/").toString()
        settings.setServerUrl(url)
        settings.setDownloadToken("tok")

        vm.navEvents.test {
            vm.onInputChange(url)
            vm.submit()
            awaitItem()
        }
        assertEquals("tok", settings.downloadToken.first())
        assertEquals(0, tombstoneDao.clearCalls)
    }

    @Test
    fun `status failure after mid-flight kick resets session to unknown and routes home`() = runTest {
        enqueuePing(ok = true)
        val (vm, settings) = newViewModel()
        settings.setServerUrl("http://old.lan:3101/")    // 触发换址分支（janitor 先 resetToUnknown）
        api.statusProvider = {
            // authStatus 在途窗被踢（另一链路 401 同步落 LOGGED_OUT）后 IO 失败——
            // status==null → resetToUnknown：踢出态不沿用（LOGGED_OUT 会被
            // AppScaffold 门槛误弹过期提示并踢回 login）；home 后的真实 401
            // 会走正常踢出路径
            sessionManager.notifySessionExpired()
            throw java.io.IOException("down")
        }

        vm.navEvents.test {
            vm.onInputChange(server.url("/").toString())
            vm.submit()
            assertEquals(NavTarget("home", clearBackStack = true), awaitItem())
        }
        // 竞态守卫只压 LOGGED_OUT 沿——resetToUnknown 后诚实态为 UNKNOWN
        assertEquals(SessionManager.SessionState.UNKNOWN, sessionManager.state.value)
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

    @Test
    fun `prefills stored server url into input`() = runTest {
        // §14 改地址再入回填：已配置地址 → 输入框预填（编辑而非重填）
        val settings = fakeSettingsRepository()
        settings.setServerUrl("http://a:3101/")
        val (vm, _) = newViewModel(settings)
        advanceUntilIdle()
        assertEquals("http://a:3101/", vm.uiState.value.input)
    }

    @Test
    fun `does not prefill when store empty`() = runTest {
        // 首装无地址——input 留空，placeholder 提示保持原样
        val (vm, _) = newViewModel()
        advanceUntilIdle()
        assertEquals("", vm.uiState.value.input)
    }

    @Test
    fun `prefill does not overwrite user input`() = runTest {
        // §14 回填守卫：用户先动手输入（不 advance，让回填协程排在输入
        // 之后跑）→ init 预填不得覆盖
        val settings = fakeSettingsRepository()
        settings.setServerUrl("http://a:3101/")
        val (vm, _) = newViewModel(settings)
        vm.onInputChange("http://x:9/")
        advanceUntilIdle()
        assertEquals("http://x:9/", vm.uiState.value.input)
    }

    @Test
    fun `prefilled url resubmitted keeps cookie jar`() = runTest {
        // §14 回填地址原样再提交：存量串为非归一形态（SP 存原文，缺尾斜杠）
        // 时判等须先归一——否则误清会话凭据强制重登
        enqueuePing(ok = true)
        api.statusProvider = { status(authEnabled = true, authenticated = true, username = "meow") }
        val settings = fakeSettingsRepository()
        val stored = server.url("/").toString().removeSuffix("/")
        settings.setServerUrl(stored)
        val (vm, _) = newViewModel(settings)
        advanceUntilIdle()                              // init 回填 input
        assertEquals(stored, vm.uiState.value.input)
        cookieStore.stored = "[]"
        cookieStore.saves.clear()

        vm.navEvents.test {
            vm.submit()
            awaitItem()                                 // home——探活/保存/决策跑完
        }
        assertEquals("[]", cookieStore.stored)          // 未 clear
    }
}
