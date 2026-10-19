package io.github.aimkiray.meowsync.feature.onboarding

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
import io.github.aimkiray.meowsync.feature.fakeSettingsRepository
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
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

    private companion object {
        /** 续做含一次真实 IO + 一次主线程迁移；超时即失败而非挂死 */
        const val RESUME_TIMEOUT_MS = 30_000L
    }
}
