package io.github.aimkiray.meowsync.feature.onboarding

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import io.github.aimkiray.meowsync.core.data.FakeConnectivityObserver
import io.github.aimkiray.meowsync.core.data.FakeDownloadDao
import io.github.aimkiray.meowsync.core.data.FakePlaylistTombstoneDao
import io.github.aimkiray.meowsync.core.data.FakeSyncApi
import io.github.aimkiray.meowsync.core.data.FakeSyncMetaDao
import io.github.aimkiray.meowsync.core.data.FakeSyncStore
import io.github.aimkiray.meowsync.core.data.FakeSyncedKvDao
import io.github.aimkiray.meowsync.core.data.FakeSyncedPlaylistDao
import io.github.aimkiray.meowsync.core.data.PendingServerSwitchResumer
import io.github.aimkiray.meowsync.core.data.ServerSwitchJanitor
import io.github.aimkiray.meowsync.core.data.SettingsRepository
import io.github.aimkiray.meowsync.core.data.SettingsRepository.Companion.KEY_PENDING_SERVER_SWITCH
import io.github.aimkiray.meowsync.core.data.SyncApplier
import io.github.aimkiray.meowsync.core.data.SyncRepository
import io.github.aimkiray.meowsync.core.data.serverSwitchMigrationMutex
import io.github.aimkiray.meowsync.core.download.DownloadLayout
import io.github.aimkiray.meowsync.core.download.testTrackDownloadManager
import io.github.aimkiray.meowsync.core.lyrics.LyricsRepository
import io.github.aimkiray.meowsync.core.network.MusicRepository
import io.github.aimkiray.meowsync.core.network.SessionCookieJar
import io.github.aimkiray.meowsync.core.network.SessionCookies
import io.github.aimkiray.meowsync.core.network.SessionManager
import io.github.aimkiray.meowsync.core.playback.FakeLocalFileLocator
import io.github.aimkiray.meowsync.core.playback.FakeQueuePlayer
import io.github.aimkiray.meowsync.core.playback.FakeQueueSnapshotDao
import io.github.aimkiray.meowsync.core.playback.QueueManager
import io.github.aimkiray.meowsync.core.playback.TrackRegistry
import io.github.aimkiray.meowsync.core.util.JsonUtil
import io.github.aimkiray.meowsync.feature.FakeCookieStore
import io.github.aimkiray.meowsync.feature.FakeMeowSyncApi
import io.github.aimkiray.meowsync.feature.MapDataStore
import io.github.aimkiray.meowsync.feature.MapSharedPreferences
import io.github.aimkiray.meowsync.feature.fakeSettingsRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.Cookie
import okhttp3.HttpUrl.Companion.toHttpUrl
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
import java.io.IOException
import java.util.concurrent.Callable
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.CoroutineContext

/**
 * S3 启动期续做的线程契约：`ServerSwitchJanitor.migrate` 的播放器步骤
 * （`QueueManager.clearAll → player.stop/clear`）**必须在主线程**执行
 *（`ServerSwitchJanitor` 类 KDoc / `QueuePlayer` 接口 KDoc 的约定——
 * ExoPlayer 校验应用 looper、AVPlayer 主线程约束）。
 *
 * 复现口径与 `PlaybackErrorHandlerTest` 的线程违归回归一致：`Dispatchers.Main`
 * 指向一台独占单线程 executor，`FakeQueuePlayer` 记录每次调用的 `Thread` 引用；
 * 续做从 **IO 上下文**发起（旧启动壳正是把整个续做包在 IO/Default 上），
 * 修复前迁移步骤落在 worker 线程 → 线程同一性断言红。
 *
 * 线程归属不能比线程名：全量跑时协程调试探针会把执行中线程名改写，
 * 故只比 `Thread` 引用同一性。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PendingServerSwitchResumerMainThreadTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var mainExecutor: ExecutorService
    private lateinit var mainThread: Thread

    /** `Dispatchers.Main` 落点计数——钉「无标记路径不产生主线程切换」 */
    private lateinit var mainRequests: AtomicInteger

    private lateinit var player: FakeQueuePlayer
    private lateinit var cookieStore: FakeCookieStore
    private lateinit var cookieJar: SessionCookieJar
    private lateinit var syncRepository: SyncRepository
    private val api = FakeMeowSyncApi()

    @Before
    fun setUp() {
        val ref = AtomicReference<Thread>()
        mainExecutor = Executors.newSingleThreadExecutor { r ->
            Thread(r, "pending-switch-main").also(ref::set)
        }
        mainThread = mainExecutor.submit(Callable { Thread.currentThread() }).get()
        mainRequests = AtomicInteger()
        val delegate = mainExecutor.asCoroutineDispatcher()
        // 计数代理：任何一次 `Dispatchers.Main` 派发都会被记账（含 withContext）
        Dispatchers.setMain(object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                mainRequests.incrementAndGet()
                delegate.dispatch(context, block)
            }
        })
        cookieStore = FakeCookieStore()
        cookieJar = SessionCookieJar(SessionCookies(cookieStore, System::currentTimeMillis, initiallyReady = false))
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        mainExecutor.shutdownNow()
    }

    /** 真 `ServerSwitchJanitor` + 全内存 fake；`QueueManager` 挂 `FakeQueuePlayer` 记录 stop/clear 线程 */
    private fun newResumer(settings: SettingsRepository): PendingServerSwitchResumer {
        player = FakeQueuePlayer()
        val snapshotDao = FakeQueueSnapshotDao()
        val queueManager = QueueManager(
            snapshotDao, JsonUtil.json, TrackRegistry(), settings, TestScope(),
        )
        queueManager.attachPlayer(player)
        syncRepository = SyncRepository(
            api = FakeSyncApi(),
            store = FakeSyncStore(),
            applier = SyncApplier(),
            json = JsonUtil.json,
            connectivity = FakeConnectivityObserver(),
            appScope = TestScope(),
        )
        val janitor = ServerSwitchJanitor(
            settings = settings,
            syncRepository = syncRepository,
            syncedPlaylistDao = FakeSyncedPlaylistDao(),
            syncedKvDao = FakeSyncedKvDao(),
            playlistTombstoneDao = FakePlaylistTombstoneDao(),
            syncMetaDao = FakeSyncMetaDao(),
            queueSnapshotDao = snapshotDao,
            queueManager = queueManager,
            downloadManager = testTrackDownloadManager(
                dao = FakeDownloadDao(),
                layout = DownloadLayout(tmp.newFolder("dl")) { Long.MAX_VALUE },
                settings = settings,
                connectivity = FakeConnectivityObserver(),
                scope = TestScope(),
            ),
            lyricsRepository = LyricsRepository(
                api, MusicRepository(api, JsonUtil.json), FakeLocalFileLocator(), JsonUtil.json,
            ),
            sessionManager = SessionManager(cookieJar),
        )
        return PendingServerSwitchResumer(
            settings = settings,
            janitor = janitor,
            cookieJar = cookieJar,
        )
    }

    /**
     * 修复前：续做从 IO 发起 → `janitor.migrate` 直接在 IO 线程跑 → `player.stop/clear`
     * 落 worker 线程（ExoPlayer 会拒绝），本断言红。
     * 修复后：resumer 内部分段「IO 读标记 → 主线程 migrate」，本断言绿。
     */
    @Test
    fun `迁移步骤 player stop clear 落在主线程——续做从 IO 上下文发起`() = runBlocking {
        val settings = fakeSettingsRepository()
        val target = "http://new.lan:3101/"
        settings.setServerUrl(target)
        settings.setDownloadToken("tok-old")
        settings.setPendingServerSwitch(target)
        val resumer = newResumer(settings)
        val baseline = player.opThreadRefs.size

        val resumed = withTimeout(RESUME_TIMEOUT_MS) {
            withContext(Dispatchers.IO) {
                resumer.resumePendingServerSwitch()
            }
        }

        assertTrue("有标记须续做成功", resumed)
        assertNotNull(cookieJar.generation())
        assertNotNull(syncRepository.localWriteDeployment)
        val ops = player.ops.drop(baseline)
        assertTrue("迁移须实跑播放器清理，实际：$ops", ops.contains("stop") && ops.contains("clear"))
        val refs = player.opThreadRefs.drop(baseline)
        assertTrue(
            "player 调用须全在主线程，实际：${player.opThreads.drop(baseline)}",
            refs.all { it === mainThread },
        )
        // 迁移语义不变：标记清、旧写密钥清
        assertNull(settings.pendingServerSwitch.first())
        assertNull(settings.downloadToken.first())
    }

    /**
     * 验收 4：无标记 = 只做一次本地读（IO）——不得为了统一写法多切一次主线程，
     * 也不得触碰播放器。
     */
    @Test
    fun `无标记路径不产生主线程切换也不触碰播放器`() = runBlocking {
        val settings = fakeSettingsRepository()
        settings.setServerUrl("http://old.lan:3101/")
        settings.setDownloadToken("tok")
        val resumer = newResumer(settings)
        val baseline = mainRequests.get()

        val resumed = withTimeout(RESUME_TIMEOUT_MS) {
            withContext(Dispatchers.IO) {
                resumer.resumePendingServerSwitch()
            }
        }

        assertFalse(resumed)
        assertNotNull(cookieJar.generation())
        assertEquals("无标记不得多一次主线程切换", baseline, mainRequests.get())
        assertTrue("无标记不得触碰播放器，实际：${player.ops}", player.ops.isEmpty())
        assertEquals("tok", settings.downloadToken.first())
    }

    // ── S3 续做失败/并发/取消路径（标记保留与串行化收口） ─────────────

    @Test
    fun `recovery write failure propagates and keeps the marker`() = runBlocking {
        val store = ThrowingUpdateDataStore()
        val settings = SettingsRepository(store, MapSharedPreferences())
        val target = "http://new.lan:3101/"
        settings.setPendingServerSwitch(target)
        val resumer = newResumer(settings)
        val opsBaseline = player.ops.size
        store.updateFailure = IOException("datastore write boom")

        try {
            withTimeout(RESUME_TIMEOUT_MS) { resumer.resumePendingServerSwitch() }
            org.junit.Assert.fail("recovery failure must reach the UI boundary")
        } catch (e: IOException) {
            assertEquals("datastore write boom", e.message)
        }
        assertEquals("标记须保留待下次重试", target, settings.pendingServerSwitch.first())
        assertTrue("flip 中途失败不得触达清域", player.ops.drop(opsBaseline).isEmpty())
        assertTrue("flip 第一步即抛——cookieJar.clear 未执行", cookieStore.saves.isEmpty())
        assertNull(cookieJar.generation())
        assertNull(syncRepository.localWriteDeployment)
    }

    /**
     * 并发双调续做：进程级 `serverSwitchMigrationMutex` 串行化——
     * 先占锁再放两个续做协程，释锁后到者只能读到胜者清过的空标记；
     * migrate 副作用（cookieJar.clear、player stop/clear）恰好各一次，
     * 播放器清理落在主线程。
     */
    @Test
    fun `并发双调续做被迁移锁串行化——migrate 只跑一次`() = runBlocking {
        val settings = fakeSettingsRepository()
        val target = "http://new.lan:3101/"
        settings.setServerUrl("http://old.lan:3101/")
        settings.setDownloadToken("tok-old")
        settings.setPendingServerSwitch(target)
        val resumer = newResumer(settings)
        val opsBaseline = player.ops.size
        val threadBaseline = player.opThreadRefs.size

        // 占住迁移锁再放两个续做——二者均排进 mutex 等待队列，释锁后串行
        // 放行：先到者读标记跑 migrate，后到者只见空标记按「无标记」直返
        withTimeout(RESUME_TIMEOUT_MS) { serverSwitchMigrationMutex.lock() }
        val first = async(Dispatchers.IO) { resumer.resumePendingServerSwitch() }
        val second = async(Dispatchers.IO) { resumer.resumePendingServerSwitch() }
        try {
            delay(200)   // 真实时钟：等两协程派发到 IO 并挂上锁队列再释锁
        } finally {
            // 进程级单例锁——取消/异常路径也必须释锁，否则泄漏态污染同 fork 后续测例
            serverSwitchMigrationMutex.unlock()
        }

        val results = withTimeout(RESUME_TIMEOUT_MS) {
            listOf(first.await(), second.await())
        }
        assertEquals("恰一个续做消费标记", 1, results.count { it })
        assertEquals("恰一个续做见空标记", 1, results.count { !it })
        assertEquals("cookieJar.clear 只跑一次", 1, cookieStore.saves.size)
        val ops = player.ops.drop(opsBaseline)
        assertEquals("player stop 只跑一次，实际：$ops", 1, ops.count { it == "stop" })
        assertEquals("player clear 只跑一次，实际：$ops", 1, ops.count { it == "clear" })
        assertTrue(
            "player 调用须全在主线程，实际：${player.opThreads.drop(threadBaseline)}",
            player.opThreadRefs.drop(threadBaseline).all { it === mainThread },
        )
        assertNull(settings.pendingServerSwitch.first())
        assertNull(settings.downloadToken.first())
    }

    /**
     * migrate 途中 CancellationException（注入 flip 的 DS 写）→ 取消
     * 原样外抛（不得吞成 false）、标记保留待下次启动幂等重放。
     * 续做跑在独立子协程里——取消只终结该子 job，不影响本测例协程。
     */
    @Test
    fun `migrate 途中 CancellationException 原样外抛——标记保留`() = runBlocking {
        val store = ThrowingUpdateDataStore()
        val settings = SettingsRepository(store, MapSharedPreferences())
        val target = "http://new.lan:3101/"
        settings.setPendingServerSwitch(target)
        val resumer = newResumer(settings)
        store.updateFailure = CancellationException("migrate cancelled mid-flip")

        val job = async(Dispatchers.IO) { resumer.resumePendingServerSwitch() }
        val thrown = withTimeout(RESUME_TIMEOUT_MS) {
            runCatching { job.await() }.exceptionOrNull()
        }

        assertTrue(
            "协程取消须原样外抛而非吞成 false，实际=${thrown?.javaClass}",
            thrown is CancellationException,
        )
        assertEquals("标记须保留待下次重试", target, settings.pendingServerSwitch.first())
    }

    @Test
    fun `startup marker read fails closed and retry reopens only after marker clear commits`() = runBlocking {
        val store = ThrowingUpdateDataStore()
        val settings = SettingsRepository(store, MapSharedPreferences())
        val next = "https://server.test/new/".toHttpUrl()
        settings.setServerUrl("https://server.test/old/")
        settings.setPendingServerSwitch(next.toString())
        val resumer = newResumer(settings)
        val readError = IOException("marker read failed")
        store.beforeRead = {
            assertNull("credentials must already be closed while reading the marker", cookieJar.generation())
            throw readError
        }
        assertEquals(readError.message, runCatching { resumer.resumePendingServerSwitch() }.exceptionOrNull()?.message)
        assertNull(cookieJar.generation())
        assertNull(syncRepository.localWriteDeployment)
        store.beforeRead = {}

        val clearError = IOException("marker clear failed")
        var failClear = true
        store.beforeWrite = { previous, candidate ->
            if (previous[KEY_PENDING_SERVER_SWITCH] != null && candidate[KEY_PENDING_SERVER_SWITCH] == null) {
                assertNull(cookieJar.generation())
                assertNull(syncRepository.localWriteDeployment)
                val stale = checkNotNull(Cookie.parse(next, "ms_session=stale; Secure; Path=/"))
                cookieJar.saveFromResponse(next, listOf(stale))
                assertNull(cookieStore.stored)
                if (failClear) throw clearError
            }
        }
        assertEquals(clearError.message, runCatching { resumer.resumePendingServerSwitch() }.exceptionOrNull()?.message)
        assertEquals(next.toString(), settings.pendingServerSwitch.first())
        assertNull(cookieJar.generation())
        assertNull(syncRepository.localWriteDeployment)

        failClear = false
        assertTrue(withTimeout(RESUME_TIMEOUT_MS) { resumer.resumePendingServerSwitch() })
        assertNull(settings.pendingServerSwitch.first())
        assertNotNull(cookieJar.generation())
        assertNotNull(syncRepository.localWriteDeployment)
        assertTrue(cookieJar.loadForRequest(next).isEmpty())
    }

    @Test
    fun `failed new marker restores old deployment only when no marker committed`() = runBlocking {
        val store = ThrowingUpdateDataStore()
        val settings = SettingsRepository(store, MapSharedPreferences())
        val old = "https://server.test/old/".toHttpUrl()
        val next = "https://server.test/new/"
        settings.setServerUrl(old.toString())
        settings.setDownloadToken("old-token")
        val resumer = newResumer(settings)
        resumer.resumePendingServerSwitch()
        val cookie = checkNotNull(Cookie.parse(old, "ms_session=old; Secure; Path=/"))
        cookieJar.saveFromResponse(old, listOf(cookie))
        val error = IOException("marker write failed")
        store.updateFailure = error

        assertEquals(error.message, runCatching { resumer.saveServer(next) }.exceptionOrNull()?.message)
        assertNull(settings.pendingServerSwitch.first())
        assertEquals(old.toString(), settings.serverUrl.first())
        assertEquals("old-token", settings.downloadToken.first())
        assertEquals("old", cookieJar.loadForRequest(old).single().value)
        assertNotNull(syncRepository.localWriteDeployment)

        store.updateFailure = null
        store.afterWrite = { if (it[KEY_PENDING_SERVER_SWITCH] != null) throw error }
        assertEquals(error.message, runCatching { resumer.saveServer(next) }.exceptionOrNull()?.message)
        assertEquals(next, settings.pendingServerSwitch.first())
        assertNull(cookieJar.generation())
        assertNull(syncRepository.localWriteDeployment)
    }

    @Test
    fun `saveServer 拒绝非法目标地址且不污染 pending marker`() = runBlocking {
        val settings = fakeSettingsRepository()
        settings.setServerUrl("http://old.lan:3101/")
        val resumer = newResumer(settings)
        val err = runCatching { resumer.saveServer("not-a-valid-url") }.exceptionOrNull()
        assertTrue(err is IllegalArgumentException)
        assertNull(settings.pendingServerSwitch.first())
        assertEquals("http://old.lan:3101/", settings.serverUrl.first())
    }

    private companion object {
        /** 续做含一次真实 IO + 一次主线程迁移；超时即失败而非挂死 */
        const val RESUME_TIMEOUT_MS = 30_000L
    }
}

/** Inject failures at the marker read and before/after the durable update. */
private class ThrowingUpdateDataStore(
    private val inner: MapDataStore = MapDataStore(),
) : DataStore<Preferences> {
    var updateFailure: Throwable? = null
    var beforeRead: () -> Unit = {}
    var beforeWrite: (Preferences, Preferences) -> Unit = { _, _ -> }
    var afterWrite: (Preferences) -> Unit = {}

    override val data: Flow<Preferences> = flow {
        beforeRead()
        emitAll(inner.data)
    }

    override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences {
        updateFailure?.let { throw it }
        return inner.updateData { previous ->
            transform(previous).also { beforeWrite(previous, it) }
        }.also(afterWrite)
    }
}
