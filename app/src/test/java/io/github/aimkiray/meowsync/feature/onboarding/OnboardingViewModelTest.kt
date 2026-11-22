package io.github.aimkiray.meowsync.feature.onboarding

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import app.cash.turbine.test
import io.github.aimkiray.meowsync.core.data.FakeConnectivityObserver
import io.github.aimkiray.meowsync.core.data.FakeDownloadDao
import io.github.aimkiray.meowsync.core.data.FakePlaylistTombstoneDao
import io.github.aimkiray.meowsync.core.data.FakeSyncApi
import io.github.aimkiray.meowsync.core.data.FakeSyncMetaDao
import io.github.aimkiray.meowsync.core.data.FakeSyncStore
import io.github.aimkiray.meowsync.core.data.FakeSyncedKvDao
import io.github.aimkiray.meowsync.core.data.FakeSyncedPlaylistDao
import io.github.aimkiray.meowsync.core.data.PendingServerSwitchResumer
import io.github.aimkiray.meowsync.core.data.PlaylistTombstoneEntity
import io.github.aimkiray.meowsync.core.data.ServerSwitchJanitor
import io.github.aimkiray.meowsync.core.data.SettingsRepository
import io.github.aimkiray.meowsync.core.data.SyncApplier
import io.github.aimkiray.meowsync.core.data.SyncRepository
import io.github.aimkiray.meowsync.core.data.serverSwitchMigrationMutex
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
import io.github.aimkiray.meowsync.feature.MapDataStore
import io.github.aimkiray.meowsync.feature.MapSharedPreferences
import io.github.aimkiray.meowsync.feature.awaitRealCondition
import io.github.aimkiray.meowsync.feature.fakeSettingsRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.atomic.AtomicInteger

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
    private lateinit var mainScheduler: TestCoroutineScheduler
    // Janitor purge is called directly; download bootstrap and its retries must not drive Main's test clock.
    private val downloadScope = TestScope(StandardTestDispatcher(TestCoroutineScheduler()))
    private var dlCounter = 0

    @Before
    fun setUp() {
        mainScheduler = TestCoroutineScheduler()
        Dispatchers.setMain(StandardTestDispatcher(mainScheduler))
        server = MockWebServer()
        server.start()
        cookieStore = FakeCookieStore()
        api = FakeMeowSyncApi()
    }

    @After
    fun tearDown() {
        downloadScope.cancel()
        downloadScope.testScheduler.runCurrent()
        // S3 续做的标记读已落真实 IO（不阻塞主线程）：个别 test 结束时 init
        // 协程可能仍在 IO 上、随后要回主线程跑迁移。若直接 resetMain，该协程
        // 会永久卡在 Main 派发上并锁死进程级 serverSwitchMigrationMutex，
        // 污染后续测试；此处先泵虚拟主线程等临界区收场，再撤 Main。
        val deadline = System.nanoTime() + ORPHAN_DRAIN_TIMEOUT_NS
        while (serverSwitchMigrationMutex.isLocked && System.nanoTime() < deadline) {
            mainScheduler.advanceUntilIdle()
            Thread.sleep(2)
        }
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
                scope = downloadScope,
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
    fun `base path trailing slash is the same server`() = runTest {
        // S1：`/meowsync/` 与 `/meowsync` 拼出的 API URL 逐字相同
        //（MeowSyncTransport 的 base.encodedPath.removeSuffix("/")）——
        // 不得判为换服清域
        enqueuePing(ok = true)
        api.statusProvider = { status(authEnabled = true, authenticated = true, username = "meow") }
        val settings = fakeSettingsRepository()
        val (vm, _) = newViewModel(settings)
        val port = server.port
        settings.setServerUrl("http://127.0.0.1:$port/meowsync/")
        cookieStore.stored = "[]"
        cookieStore.saves.clear()

        vm.navEvents.test {
            vm.onInputChange("http://127.0.0.1:$port/meowsync")
            vm.submit()
            awaitItem()                                 // home
        }
        assertEquals("[]", cookieStore.stored)          // 未清凭据
        assertEquals(0, tombstoneDao.clearCalls)        // 未清域
    }

    @Test
    fun `scheme host case and root trailing slash are the same server`() = runTest {
        // S1/S2 判等幂等：`http://h:port`、`http://h:port/`、`HTTP://H:port`
        // 三种写法是同一服务端
        enqueuePing(ok = true)
        api.statusProvider = { status(authEnabled = true, authenticated = true, username = "meow") }
        val settings = fakeSettingsRepository()
        val (vm, _) = newViewModel(settings)
        val port = server.port
        settings.setServerUrl("http://127.0.0.1:$port")
        cookieStore.stored = "[]"
        cookieStore.saves.clear()

        vm.navEvents.test {
            vm.onInputChange("HTTP://127.0.0.1:$port/")
            vm.submit()
            awaitItem()
        }
        assertEquals("[]", cookieStore.stored)
        assertEquals(0, tombstoneDao.clearCalls)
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
        // S3 续做的标记读落真实 IO（不阻塞主线程）：等 init 协程（续做+回填）跑完
        awaitRealCondition { vm.uiState.value.input == "http://a:3101/" }
        assertEquals("http://a:3101/", vm.uiState.value.input)
    }

    @Test
    fun `does not prefill when store empty`() = runTest {
        // 首装无地址——input 留空，placeholder 提示保持原样
        val store = CountingDataStore()
        val settings = SettingsRepository(store, MapSharedPreferences())
        val (vm, _) = newViewModel(settings)
        // 续做「IO 读标记」+ 回填协程跑完的确定性信号：init 共两次 DataStore 读
        awaitRealCondition { store.readCount >= 2 }
        assertEquals("", vm.uiState.value.input)
    }

    @Test
    fun `prefill does not overwrite user input`() = runTest {
        // §14 回填守卫：用户先动手输入（不 advance，让回填协程排在输入
        // 之后跑）→ init 预填不得覆盖
        val store = CountingDataStore()
        val settings = SettingsRepository(store, MapSharedPreferences())
        settings.setServerUrl("http://a:3101/")
        val (vm, _) = newViewModel(settings)
        vm.onInputChange("http://x:9/")
        awaitRealCondition { store.readCount >= 2 }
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
        awaitRealCondition { vm.uiState.value.input == stored }   // init 回填 input
        assertEquals(stored, vm.uiState.value.input)
        cookieStore.stored = "[]"
        cookieStore.saves.clear()

        vm.navEvents.test {
            vm.submit()
            awaitItem()                                 // home——探活/保存/决策跑完
        }
        assertEquals("[]", cookieStore.stored)          // 未 clear
    }

    // ── S3 换服迁移原子性：未完成标记 + 下次构造续做 ─────────────

    @Test
    fun `failed marker write does not flip address clear credentials or navigate`() = runTest {
        enqueuePing(ok = true)
        val store = MapDataStore()
        val failing = object : DataStore<Preferences> by store {
            override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences =
                store.updateData { before ->
                    transform(before).also { after ->
                        if (after[SettingsRepository.KEY_PENDING_SERVER_SWITCH] != null) {
                            throw java.io.IOException("marker write failed")
                        }
                    }
                }
        }
        val settings = SettingsRepository(failing, MapSharedPreferences())
        val previous = "http://old.lan:3101/"
        settings.setServerUrl(previous)
        settings.setDownloadToken("old-token")
        var authCalls = 0
        api.statusProvider = { authCalls++; status(authEnabled = true, authenticated = true) }
        val (vm, _) = newViewModel(settings)
        awaitRealCondition { vm.uiState.value.input == previous }

        vm.navEvents.test {
            vm.onInputChange(server.url("/").toString())
            vm.submit()
            awaitRealCondition { vm.uiState.value.error != null && !vm.uiState.value.checking }
            expectNoEvents()
        }
        assertEquals(previous, settings.serverUrl.first())
        assertEquals("old-token", settings.downloadToken.first())
        assertNull(settings.pendingServerSwitch.first())
        assertEquals(0, authCalls)
        assertEquals(0, tombstoneDao.clearCalls)
    }

    @Test
    fun `interrupted migration is resumed on next view model construction`() = runTest {
        // 截断现场：flip 已写新址（标记也已在），清域未跑完 → 下次构造 VM 续做
        val settings = fakeSettingsRepository()
        val target = "http://new.lan:3101/"
        settings.setServerUrl(target)
        settings.setDownloadToken("tok-old")
        settings.setPendingServerSwitch(target)
        cookieStore.stored = "[]"
        cookieStore.saves.clear()

        val (vm, _) = newViewModel(settings)
        // 续做「IO 读标记 → 主线程迁移 → 清标记」跑完后再断言（读标记不再占
        // 主线程，故不能靠 advanceUntilIdle 等真实 IO）；回填即 resume 已返回
        awaitRealCondition { vm.uiState.value.input.isNotBlank() }

        assertNull(settings.pendingServerSwitch.first())     // 续做成功 → 清标记
        assertNull(settings.downloadToken.first())           // 旧部署写密钥已清
        assertEquals(1, tombstoneDao.clearCalls)             // 清域实跑（幂等重放）
        assertNull(cookieStore.stored)                       // 旧会话凭据已清
        assertEquals(target, settings.serverUrl.first())
    }

    @Test
    fun `stranded pending marker is consumed on same url submit`() = runTest {
        // S3 滞留标记消费：标记=T2/serverUrl=T_old（上次迁移在 [mark→flip]
        // 间截断 + 一次续做失败留痕）——用户原样重存 T_old 也必须走 migrate
        // 路径（清域 + 清标记）。缺消费时标记滞留，下次冷启续做会把
        // serverUrl 静默翻回 T2。
        enqueuePing(ok = true)
        api.statusProvider = { status(authEnabled = true, authenticated = true, username = "meow") }
        val settings = fakeSettingsRepository()
        val url = server.url("/").toString()
        settings.setServerUrl(url)
        val (vm, _) = newViewModel(settings)
        // 滞留现场须在 init 续做跑完后造——构造前置标记会被 init 续做先行
        // 消费（回填即 resume 已返回的确定性信号）
        awaitRealCondition { vm.uiState.value.input == url }
        settings.setDownloadToken("tok-old")
        settings.setPendingServerSwitch("http://new.lan:3101/")
        tombstoneDao.upsert(PlaylistTombstoneEntity("p1", deletedAt = 1, pushed = false))
        cookieStore.stored = "[]"
        cookieStore.saves.clear()

        vm.navEvents.test {
            vm.onInputChange(url)
            vm.submit()
            awaitItem()                                    // home
        }
        assertNull(settings.pendingServerSwitch.first())   // 滞留标记已消费
        assertEquals(1, tombstoneDao.clearCalls)           // 清域实跑（migrate 路径）
        assertNull(settings.downloadToken.first())         // 旧部署写密钥已清
        assertNull(cookieStore.stored)                     // flip 内会话凭据已清
        // 最终地址 = 用户本次提交值，不被标记里的旧目标翻走
        assertEquals(url, settings.serverUrl.first())
    }

    @Test
    fun `unreadable pending marker shows startup error without clearing old data`() = runTest {
        val store = MapDataStore()
        val settings = SettingsRepository(store, MapSharedPreferences())
        settings.setServerUrl("http://new.lan:3101/")
        settings.setDownloadToken("tok-old")
        val corruptKey = booleanPreferencesKey("pending_server_switch_url")
        store.updateData { it.toMutablePreferences().apply { this[corruptKey] = true } }

        val (vm, _) = newViewModel(settings)
        awaitRealCondition { vm.uiState.value.error != null }
        assertTrue(vm.uiState.value.input.isBlank())
        assertTrue(!vm.uiState.value.checking)

        assertTrue(store.data.first().contains(corruptKey))    // 标记未被误清
        assertEquals("tok-old", settings.downloadToken.first())  // 未触发清域
        assertEquals(0, tombstoneDao.clearCalls)
    }

    // ── S3 启动期续做：壳层启动钩子与 VM 共用同一实现 ─────────────

    @Test
    fun `startup resumer completes interrupted migration and clears marker`() = runTest {
        // 启动决策点（MainActivity/MainViewController）不构造 OnboardingViewModel：
        // 有标记 → 同一续做函数重放 flip+清域 → 清标记；否则标记永不被消费。
        val settings = fakeSettingsRepository()
        val target = "http://new.lan:3101/"
        settings.setServerUrl(target)
        settings.setDownloadToken("tok-old")
        settings.setPendingServerSwitch(target)
        cookieStore.stored = "[]"
        cookieStore.saves.clear()
        val sessionManager = SessionManager(SessionCookieJar(cookieStore))
        val resumer = PendingServerSwitchResumer(
            settings = settings,
            janitor = newJanitor(settings, sessionManager),
            cookieJar = SessionCookieJar(cookieStore),
        )

        val resumed = resumer.resumePendingServerSwitch()

        assertTrue(resumed)
        assertNull(settings.pendingServerSwitch.first())     // 续做成功 → 清标记
        assertNull(settings.downloadToken.first())           // 旧部署写密钥已清
        assertEquals(1, tombstoneDao.clearCalls)             // 清域实跑
        assertNull(cookieStore.stored)                       // 旧会话凭据已清
        assertEquals(target, settings.serverUrl.first())
    }

    @Test
    fun `startup resumer without marker changes nothing`() = runTest {
        // 无标记：启动钩子只做一次本地读，不清域、不动凭据、不改地址。
        val settings = fakeSettingsRepository()
        settings.setServerUrl("http://old.lan:3101/")
        settings.setDownloadToken("tok")
        cookieStore.stored = "[]"
        cookieStore.saves.clear()
        val sessionManager = SessionManager(SessionCookieJar(cookieStore))
        val resumer = PendingServerSwitchResumer(
            settings = settings,
            janitor = newJanitor(settings, sessionManager),
            cookieJar = SessionCookieJar(cookieStore),
        )
        tombstoneDao.upsert(PlaylistTombstoneEntity("p1", deletedAt = 1, pushed = false))

        val resumed = resumer.resumePendingServerSwitch()

        assertFalse(resumed)
        assertNull(settings.pendingServerSwitch.first())
        assertEquals("tok", settings.downloadToken.first())          // 未触发清域
        assertEquals(0, tombstoneDao.clearCalls)
        assertEquals(1, tombstoneDao.rows.size)
        assertEquals("[]", cookieStore.stored)                       // 未清凭据
        assertEquals("http://old.lan:3101/", settings.serverUrl.first())
    }

    private companion object {
        /** tearDown 里等「在途续做」收场的上限（真实时钟；正常 1 个 IO 往返） */
        const val ORPHAN_DRAIN_TIMEOUT_NS = 5_000_000_000L
    }
}

/**
 * `data` 发射计数包装——S3 启动期续做的标记读已改落真实 IO（不阻塞主线程），
 * 虚拟钟 `advanceUntilIdle` 不再能等到它；[readCount] 给测试一个确定性的
 * 「init 协程已读完标记并回填」信号（init 共两次 DataStore 读：pending 标记 +
 * legacy settings）。
 */
private class CountingDataStore(
    private val inner: MapDataStore = MapDataStore(),
) : DataStore<Preferences> {
    private val reads = AtomicInteger()

    override val data: Flow<Preferences> = inner.data.onEach { reads.incrementAndGet() }

    val readCount: Int get() = reads.get()

    override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences =
        inner.updateData(transform)
}
