package io.github.aimkiray.meowsync.feature.history

import android.app.Application
import androidx.media3.session.MediaController
import io.github.aimkiray.meowsync.core.data.DownloadEntity
import io.github.aimkiray.meowsync.core.data.DownloadState
import io.github.aimkiray.meowsync.core.data.FakeConnectivityObserver
import io.github.aimkiray.meowsync.core.data.FakeDownloadDao
import io.github.aimkiray.meowsync.core.data.FakeSyncApi
import io.github.aimkiray.meowsync.core.data.FakeSyncStore
import io.github.aimkiray.meowsync.core.data.FakeSyncedKvDao
import io.github.aimkiray.meowsync.core.data.FakeSyncedPlaylistDao
import io.github.aimkiray.meowsync.core.data.PlaylistCacheRepository
import io.github.aimkiray.meowsync.core.data.SyncApplier
import io.github.aimkiray.meowsync.core.data.SyncRepository
import io.github.aimkiray.meowsync.core.data.SyncedPlaylistEntity
import io.github.aimkiray.meowsync.core.download.DownloadLayout
import io.github.aimkiray.meowsync.core.download.testTrackDownloadManager
import io.github.aimkiray.meowsync.core.model.Track
import io.github.aimkiray.meowsync.core.network.MusicRepository
import io.github.aimkiray.meowsync.core.playback.FakeLocalFileLocator
import io.github.aimkiray.meowsync.core.playback.FakeMeowSyncApi
import io.github.aimkiray.meowsync.core.playback.FakeQueueSnapshotDao
import io.github.aimkiray.meowsync.core.playback.FakeServerUrlStore
import io.github.aimkiray.meowsync.core.playback.PlaybackController
import io.github.aimkiray.meowsync.core.playback.QueueManager
import io.github.aimkiray.meowsync.core.playback.StreamPrefetcher
import io.github.aimkiray.meowsync.core.playback.StreamUrlResolver
import io.github.aimkiray.meowsync.core.playback.TrackRegistry
import io.github.aimkiray.meowsync.core.playback.testArtifactProber
import io.github.aimkiray.meowsync.core.util.JsonUtil
import io.github.aimkiray.meowsync.feature.fakeSettingsRepository
import com.google.common.util.concurrent.Futures
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * §13.4 history 屏 `HistoryViewModel.downloadTrack` 回归（Robolectric——
 * `PlaybackController` 惰性 MediaController 需真 Context）：
 * - S5/F2：下载动作提示以 `enqueue` 同事务回传的分级为准——完好
 *   COMPLETED 报「已下载」不重复入队；行在件亡的幽灵行重排报「已加入」；
 * - S18：history 屏无歌单上下文——入队行 `playlistId` 恒 null
 *   （`downloadSourcePlaylistId` 白名单外——HISTORY 源不传 id）。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26])
@OptIn(ExperimentalCoroutinesApi::class)
class HistoryViewModelTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val base = "http://test.local/".toHttpUrl()
    private lateinit var scheduler: TestCoroutineScheduler
    private lateinit var dao: FakeDownloadDao
    private lateinit var scope: CoroutineScope
    private lateinit var vm: HistoryViewModel
    private lateinit var dlDir: java.io.File
    private lateinit var syncStore: FakeSyncStore
    private lateinit var syncApi: FakeSyncApi

    private fun entity(
        trackId: String,
        state: DownloadState,
        filePath: String? = null,
    ) = DownloadEntity(
        trackId = trackId,
        playlistId = null,
        state = state,
        progress = 0f,
        filePath = filePath,
        bytes = 0,
        totalBytes = null,
        coverPath = null,
        lyricsPath = null,
        downloadedAt = null,
        error = null,
        updatedAt = 0,
        title = "",
        artist = "",
        durationMs = 0,
    )

    @Before
    fun setUp() {
        // 单 scheduler 三向共享（Main/runTest/manager scope）；裸 TestScope()
        // 的 never-entered job 会在 pump 后提前终结——普通 CoroutineScope 规避
        scheduler = TestCoroutineScheduler()
        Dispatchers.setMain(StandardTestDispatcher(scheduler))
        dao = FakeDownloadDao()
        scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(scheduler))
        val settings = fakeSettingsRepository()
        val registry = TrackRegistry()
        val connectivity = FakeConnectivityObserver()
        val queueManager =
            QueueManager(FakeQueueSnapshotDao(), JsonUtil.json, registry, settings, scope)
        val api = FakeMeowSyncApi()
        val music = MusicRepository(api, JsonUtil.json)
        dlDir = tmp.newFolder("dl")
        val downloads = testTrackDownloadManager(
            dao = dao,
            layout = DownloadLayout(dlDir) { Long.MAX_VALUE },
            settings = settings,
            connectivity = connectivity,
            scope = scope,
        )
        syncApi = FakeSyncApi()
        syncStore = FakeSyncStore()
        val app: Application = RuntimeEnvironment.getApplication()
        val controller = PlaybackController(
            context = app,
            queueManager = queueManager,
            settings = settings,
            prefetcher = StreamPrefetcher(
                queueManager,
                StreamUrlResolver(
                    music = music,
                    downloads = FakeLocalFileLocator(),
                    settings = settings,
                    connectivity = connectivity,
                    registry = registry,
                    baseUrlStore = FakeServerUrlStore(base),
                    prober = testArtifactProber(api, FakeServerUrlStore(base)),
                ),
                OkHttpClient(),
                FakeServerUrlStore(base),
                scope,
            ),
            // init 重连/轮询环是 Dispatchers.Main 上的常驻 delay 环——挂活
            // scope 时共享 scheduler 的 advanceUntilIdle/runTest 收尾排空永不
            // 收敛（OOM 实锤）。挂「已取消」独占 scope 让该环不起跑；playQueue
            // 走调用方协程上下文（awaitController suspend），断言面不受影响
            //（纪律对齐 PlaybackControllerTest 的 scope.cancel() 止血）
            scope = CoroutineScope(
                SupervisorJob() + Dispatchers.Main.immediate,
            ).also { it.cancel() },
        )
        // 防未来用例触 playQueue 撞真 buildAsync（同 HomeViewModelTest 缝注）：
        // 即败 future 让 awaitController 快败，不依赖 Robolectric service 绑定
        controller.futureFactory = {
            Futures.immediateFailedFuture<MediaController>(RuntimeException("test-no-service"))
        }
        vm = HistoryViewModel(
            playlistCache = PlaylistCacheRepository(
                FakeSyncedPlaylistDao(), FakeSyncedKvDao(), JsonUtil.json,
            ),
            controller = controller,
            queueManager = queueManager,
            downloads = downloads,
            settings = settings,
            json = JsonUtil.json,
            // 候选规格 B §E 一致性扩展：行 ⋮「添加到歌单」写口（appScope 共享
            // scheduler 让防抖推送随 advanceUntilIdle 驱动；断言面留引用：
            // playlists/pushedBodies——SearchViewModelTest addToPlaylist 钉同式）
            sync = SyncRepository(
                api = syncApi,
                store = syncStore,
                applier = SyncApplier(),
                json = JsonUtil.json,
                connectivity = connectivity,
                appScope = scope,
                initiallyReady = true,
            ),
        )
    }

    @After
    fun tearDown() {
        scope.cancel()
        Dispatchers.resetMain()
    }

    @Test
    fun `downloadTrack on completed row posts 已下载 without re-enqueue`() = runTest(scheduler) {
        // F2：完好 COMPLETED 判据须工件在案——真建 downloads/<id>.<ext>
        java.io.File(dlDir, "downloads/t1.mp3").apply {
            parentFile?.mkdirs()
            writeBytes(byteArrayOf(1))
        }
        dao.upsert(entity("t1", DownloadState.COMPLETED, filePath = "downloads/t1.mp3"))
        scheduler.advanceUntilIdle()
        advanceUntilIdle()
        val received = mutableListOf<String>()
        // 前景 launch（backgroundScope 任务不被 advanceUntilIdle 驱动——只有旁挂
        // 前台任务时才顺带跑）——收集须注册先行；断言后 job.cancel() 收口
        val job = launch { vm.notice.collect { received += it } }
        advanceUntilIdle()

        vm.downloadTrack(Track(id = "t1", name = "歌"))
        advanceUntilIdle()
        scheduler.advanceUntilIdle()

        assertEquals(listOf("已下载"), received)
        assertEquals(DownloadState.COMPLETED, dao.rows["t1"]?.state)
        assertEquals(1, dao.rows.size)
        job.cancel()
    }

    @Test
    fun `downloadTrack on ghost completed row re-enqueues`() = runTest(scheduler) {
        // F2：行在件亡的幽灵 COMPLETED——引擎同事务判后重排 QUEUED
        // 并报「已加入下载队列」（VM 不再凭下载前快照判态）
        dao.upsert(entity("t1", DownloadState.COMPLETED))   // filePath=null 幽灵
        scheduler.advanceUntilIdle()
        advanceUntilIdle()
        val received = mutableListOf<String>()
        val job = launch { vm.notice.collect { received += it } }
        advanceUntilIdle()

        vm.downloadTrack(Track(id = "t1", name = "歌"))
        advanceUntilIdle()
        scheduler.advanceUntilIdle()

        assertEquals(listOf("已加入下载队列"), received)
        assertEquals(DownloadState.QUEUED, dao.rows["t1"]?.state)
        job.cancel()
    }

    @Test
    fun `downloadTrack on in-flight row posts 已在下载队列中`() = runTest(scheduler) {
        dao.upsert(entity("t1", DownloadState.PAUSED))
        scheduler.advanceUntilIdle()
        advanceUntilIdle()
        val received = mutableListOf<String>()
        // 前景 launch（backgroundScope 任务不被 advanceUntilIdle 驱动——只有旁挂
        // 前台任务时才顺带跑）——收集须注册先行；断言后 job.cancel() 收口
        val job = launch { vm.notice.collect { received += it } }
        advanceUntilIdle()

        vm.downloadTrack(Track(id = "t1", name = "歌"))
        advanceUntilIdle()

        assertEquals(listOf("已在下载队列中"), received)
        assertEquals(DownloadState.PAUSED, dao.rows["t1"]?.state)
        job.cancel()
    }

    @Test
    fun `downloadTrack on fresh track enqueues without playlistId`() = runTest(scheduler) {
        val received = mutableListOf<String>()
        // 前景 launch（backgroundScope 任务不被 advanceUntilIdle 驱动——只有旁挂
        // 前台任务时才顺带跑）——收集须注册先行；断言后 job.cancel() 收口
        val job = launch { vm.notice.collect { received += it } }
        advanceUntilIdle()

        vm.downloadTrack(Track(id = "t9", name = "歌"))
        advanceUntilIdle()
        scheduler.advanceUntilIdle()

        assertEquals(listOf("已加入下载队列"), received)
        val row = dao.rows["t9"]
        assertEquals(DownloadState.QUEUED, row?.state)
        // S18：HISTORY 上下文不传任意 source id——playlistId 恒 null
        assertNull(row?.playlistId)
        job.cancel()
    }

    // ── 候选规格 B §E 一致性扩展：行 ⋮「添加到歌单」写口──
    //（装配与文案映射对齐 SearchViewModelTest `addToPlaylist 新曲` 钉——
    // 五宿主 VM 共用 `playlistAppendNotice` 同一份映射，本钉锁 history 侧口径）

    private fun seedPlaylistRow(id: String, rawJson: String) {
        syncStore.playlists[id] = SyncedPlaylistEntity(
            playlistId = id,
            name = "歌单A",
            coverImgUrl = null,
            trackCount = 1,
            updatedAt = 1L,
            deleted = false,
            rawJson = rawJson,
        )
    }

    @Test
    fun `addToPlaylist 新曲 - 标脏回推且 notice 已加入`() = runTest(scheduler) {
        seedPlaylistRow(
            "pl_1",
            """{"id":"pl_1","name":"歌单A","tracks":[{"id":"t0"}],"trackCount":1}""",
        )
        scheduler.advanceUntilIdle()
        advanceUntilIdle()
        val received = mutableListOf<String>()
        // 前景 launch（backgroundScope 任务不被 advanceUntilIdle 驱动——只有旁挂
        // 前台任务时才顺带跑）——收集须注册先行；断言后 job.cancel() 收口
        val job = launch { vm.notice.collect { received += it } }
        advanceUntilIdle()

        vm.addToPlaylist(Track(id = "t9", name = "新曲"), "pl_1")
        advanceUntilIdle()          // 锁内 RMW 落库 + 防抖推送一趟（共享 scheduler 跳 1.5s）
        scheduler.advanceUntilIdle()

        assertEquals(listOf("已加入《歌单A》"), received)
        // pl_1 非本地单 → 曲挂 addedTracks、trackCount+1（写分支簿记）
        val row = syncStore.playlists.getValue("pl_1")
        val doc = JsonUtil.json.parseToJsonElement(row.rawJson).jsonObject
        val addedIds = (doc["addedTracks"] as JsonArray)
            .map { it.jsonObject["id"]?.jsonPrimitive?.content }
        assertTrue("t9" in addedIds)
        assertEquals(2, doc["trackCount"]?.jsonPrimitive?.int)
        // 推送面：`playlist:pl_1` put + `lib:index` 重建同批回推；applied 收口清脏
        val pushedKeys = syncApi.pushedBodies.flatMap { it.changes }.map { it.key }
        assertTrue("playlist:pl_1" in pushedKeys)
        assertTrue("lib:index" in pushedKeys)
        assertFalse(row.localDirty)
        job.cancel()
    }
}
