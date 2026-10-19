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
import io.github.aimkiray.meowsync.core.data.SyncApplier
import io.github.aimkiray.meowsync.core.data.SyncRepository
import io.github.aimkiray.meowsync.core.data.serverSwitchMigrationMutex
import io.github.aimkiray.meowsync.core.download.DownloadLayout
import io.github.aimkiray.meowsync.core.download.testTrackDownloadManager
import io.github.aimkiray.meowsync.core.lyrics.LyricsRepository
import io.github.aimkiray.meowsync.core.network.MusicRepository
import io.github.aimkiray.meowsync.core.network.SessionCookieJar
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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        mainExecutor.shutdownNow()
    }

    /** 真 `ServerSwitchJanitor` + 全内存 fake；`QueueManager` 挂 `FakeQueuePlayer` 记录 stop/clear 线程 */
    private fun newResumer(
        settings: SettingsRepository,
        sessionManager: SessionManager,
    ): PendingServerSwitchResumer {
        player = FakeQueuePlayer()
        val snapshotDao = FakeQueueSnapshotDao()
        val queueManager = QueueManager(
            snapshotDao, JsonUtil.json, TrackRegistry(), settings, TestScope(),
        )
        queueManager.attachPlayer(player)
        val janitor = ServerSwitchJanitor(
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
            sessionManager = sessionManager,
        )
        return PendingServerSwitchResumer(
            settings = settings,
            janitor = janitor,
            cookieJar = SessionCookieJar(cookieStore),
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
        settings.setPendingServerSwitch(target)
        settings.setDownloadToken("tok-old")
        val sessionManager = SessionManager(SessionCookieJar(cookieStore))
        val resumer = newResumer(settings, sessionManager)
        val baseline = player.opThreadRefs.size

        val resumed = withTimeout(RESUME_TIMEOUT_MS) {
            withContext(Dispatchers.IO) {
                resumer.resumePendingServerSwitch()
            }
        }

        assertTrue("有标记须续做成功", resumed)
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
        val sessionManager = SessionManager(SessionCookieJar(cookieStore))
        val resumer = newResumer(settings, sessionManager)
        val baseline = mainRequests.get()

        val resumed = withTimeout(RESUME_TIMEOUT_MS) {
            withContext(Dispatchers.IO) {
                resumer.resumePendingServerSwitch()
            }
        }

        assertFalse(resumed)
        assertEquals("无标记不得多一次主线程切换", baseline, mainRequests.get())
        assertTrue("无标记不得触碰播放器，实际：${player.ops}", player.ops.isEmpty())
        assertEquals("tok", settings.downloadToken.first())
    }

    // ── S3 续做失败/并发/取消路径（标记保留与串行化收口） ─────────────

    /**
     * 续做失败路径：flip 抛异常（`setServerUrl` 的 DS 落盘写失败）→
     * 返回 false、标记保留待下次重试、不崩溃。异常打在 flip 第一步，
     * `cookieJar.clear` 与全部清域步（player stop/clear）一步未跑。
     */
    @Test
    fun `flip 抛异常——返回 false 标记保留不崩溃`() = runBlocking {
        val store = ThrowingUpdateDataStore()
        val settings = SettingsRepository(store, MapSharedPreferences())
        val target = "http://new.lan:3101/"
        settings.setPendingServerSwitch(target)
        val sessionManager = SessionManager(SessionCookieJar(cookieStore))
        val resumer = newResumer(settings, sessionManager)
        val opsBaseline = player.ops.size
        store.updateFailure = IOException("datastore write boom")

        val resumed = withTimeout(RESUME_TIMEOUT_MS) {
            resumer.resumePendingServerSwitch()
        }

        assertFalse("续做失败须返回 false 而非外抛", resumed)
        assertEquals("标记须保留待下次重试", target, settings.pendingServerSwitch.first())
        assertTrue("flip 中途失败不得触达清域", player.ops.drop(opsBaseline).isEmpty())
        assertTrue("flip 第一步即抛——cookieJar.clear 未执行", cookieStore.saves.isEmpty())
    }

    /**
     * 并发双调续做：进程级 `serverSwitchMigrationMutex` 串行化——
     * 先占锁再放两个续做协程，释锁后到者只能读到胜者清过的空标记；
     * migrate 副作用（cookieJar.clear、player stop/clear、主线程切换）
     * 恰好各一次。
     */
    @Test
    fun `并发双调续做被迁移锁串行化——migrate 只跑一次`() = runBlocking {
        val settings = fakeSettingsRepository()
        val target = "http://new.lan:3101/"
        settings.setServerUrl("http://old.lan:3101/")
        settings.setPendingServerSwitch(target)
        settings.setDownloadToken("tok-old")
        val sessionManager = SessionManager(SessionCookieJar(cookieStore))
        val resumer = newResumer(settings, sessionManager)
        val opsBaseline = player.ops.size
        val mainBaseline = mainRequests.get()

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
        assertEquals("migrate 主线程切换只发生一次", 1, mainRequests.get() - mainBaseline)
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
        val sessionManager = SessionManager(SessionCookieJar(cookieStore))
        val resumer = newResumer(settings, sessionManager)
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

    private companion object {
        /** 续做含一次真实 IO + 一次主线程迁移；超时即失败而非挂死 */
        const val RESUME_TIMEOUT_MS = 30_000L
    }
}

/**
 * 可编程「写失败」的 `DataStore<Preferences>`（S3 续做失败/取消注入）：
 * `updateData` 抛 [updateFailure]，读口照常透传——模拟「标记可读、
 * flip 写 server_url 时 DS 落盘失败/被取消」的现场。与
 * SettingsViewModelTest 的 ThrowingReadDataStore 同族（那只注读口）。
 */
private class ThrowingUpdateDataStore(
    private val inner: MapDataStore = MapDataStore(),
) : DataStore<Preferences> {
    var updateFailure: Throwable? = null

    override val data: Flow<Preferences> = inner.data

    override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences {
        updateFailure?.let { throw it }
        return inner.updateData(transform)
    }
}
