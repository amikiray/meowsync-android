package io.github.aimkiray.meowsync.feature.playlist

import android.app.Application
import androidx.lifecycle.SavedStateHandle
import androidx.media3.session.MediaController
import io.github.aimkiray.meowsync.core.data.DownloadEntity
import io.github.aimkiray.meowsync.core.data.DownloadState
import io.github.aimkiray.meowsync.core.data.FakeConnectivityObserver
import io.github.aimkiray.meowsync.core.data.DownloadDao
import io.github.aimkiray.meowsync.core.data.FakeDownloadDao
import io.github.aimkiray.meowsync.core.data.FakeSyncStore
import io.github.aimkiray.meowsync.core.data.FakeSyncedKvDao
import io.github.aimkiray.meowsync.core.data.FakeSyncedPlaylistDao
import io.github.aimkiray.meowsync.core.data.PlaylistCacheRepository
import io.github.aimkiray.meowsync.core.data.SyncApplier
import io.github.aimkiray.meowsync.core.data.SyncRepository
import io.github.aimkiray.meowsync.core.download.DownloadLayout
import io.github.aimkiray.meowsync.core.download.DownloadRefreshScanner
import io.github.aimkiray.meowsync.core.download.testTrackDownloadManager
import io.github.aimkiray.meowsync.core.model.ServerPlaylist
import io.github.aimkiray.meowsync.core.model.ServerPlaylistResponse
import io.github.aimkiray.meowsync.core.model.Track
import io.github.aimkiray.meowsync.core.model.UnlockManualHit
import io.github.aimkiray.meowsync.core.network.MeowSyncApi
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
import io.github.aimkiray.meowsync.core.unlock.ManualBindingProbe
import io.github.aimkiray.meowsync.core.unlock.ManualProbe
import io.github.aimkiray.meowsync.core.util.JsonUtil
import io.github.aimkiray.meowsync.feature.fakeSettingsRepository
import com.google.common.util.concurrent.Futures
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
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
 * `PlaylistViewModel` 下载域回归（download-refresh §5.1/§5.2；Robolectric——
 * `PlaybackController` 惰性 MediaController 需真 Context）：
 * - ⋮ 菜单 gating 事实源 `downloadMenu`（成员行过滤 + COMPLETED/换源收单集双闸）；
 * - 「检查音源更新」：空候选报「没有可检查的已下载曲目」、在飞报「已有检查
 *   任务进行中」、Done 终态经 ownerKey 过滤发总结 notice（他屏轮不报）；
 * - 「删除已下载」批量 `removeDownloads` 实报计数 notice，成员域外行不动；
 *   单曲 `deleteTrackDownload` 全静默（对齐四宿主/DownloadsScreen 行删先例）；
 * - 扫描器为真 `DownloadRefreshScanner`（intervalMs=0）——probe lambda
 *   喂 Bound/NotBound 钉「过期→重下→Done notice」全链。
 *
 * 调度纪律与 HomeViewModelTest 同：`PlaybackController.init` 重连退避环挂
 * 「已取消」独占 scope；共享 scheduler 三向（Main/runTest/manager scope）；
 * 只用有界 pump，用例尾 `scope.cancel()` 止血。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26])
@OptIn(ExperimentalCoroutinesApi::class)
class PlaylistViewModelTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val base = "http://test.local/".toHttpUrl()
    private lateinit var scheduler: TestCoroutineScheduler
    private lateinit var scope: CoroutineScope
    private lateinit var api: FakePlaylistApi
    private lateinit var dao: FakeDownloadDao
    private var deleteFailure: Exception? = null
    private lateinit var playlistDao: FakeSyncedPlaylistDao
    private lateinit var scanner: DownloadRefreshScanner

    private var probeResult: suspend (String) -> ManualProbe = { ManualProbe.NotBound }

    private fun row(
        trackId: String,
        state: DownloadState,
        downloadedAt: Long? = 1_000L,
    ) = DownloadEntity(
        trackId = trackId, playlistId = null, state = state, progress = 1f,
        filePath = null, bytes = 0, totalBytes = null,
        coverPath = null, lyricsPath = null,
        downloadedAt = downloadedAt, error = null, updatedAt = 1,
    )

    private fun track(id: String) = Track(id = id, name = "t-$id")

    private fun newViewModel(
        routeId: String = "srv_42",
        tracks: List<Track> = listOf(track("111"), track("222")),
    ): PlaylistViewModel {
        api.detailResponder = {
            ServerPlaylistResponse(
                200,
                ServerPlaylist(id = 42, neteasePlaylistId = "777", name = "云单", tracks = tracks),
            )
        }
        val settings = fakeSettingsRepository()
        val connectivity = FakeConnectivityObserver(initial = true)
            // QUEUED 行滞留不泵 worker——行态纯检视（LoopTest 同护栏）
            .apply { unmetered = false }
        val registry = TrackRegistry()
        val queueManager =
            QueueManager(FakeQueueSnapshotDao(), JsonUtil.json, registry, settings, scope)
        val music = MusicRepository(api, JsonUtil.json)
        val manager = testTrackDownloadManager(
            dao = object : DownloadDao by dao {
                override suspend fun deleteById(trackId: String) {
                    deleteFailure?.let { throw it }
                    dao.deleteById(trackId)
                }
            },
            layout = DownloadLayout(tmp.newFolder()) { Long.MAX_VALUE },
            settings = settings,
            connectivity = connectivity,
            scope = scope,
        )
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
            scope = CoroutineScope(
                SupervisorJob() + Dispatchers.Main.immediate,
            ).also { it.cancel() },
        )
        controller.futureFactory = {
            Futures.immediateFailedFuture<MediaController>(RuntimeException("test-no-service"))
        }
        // 真扫描器挂共享 scheduler：probe lambda 供各例编程；intervalMs=0。
        // 引用留字段——ownerKey 过滤用例须直接驱动注入 VM 的同一实例
        scanner = DownloadRefreshScanner(
            probe = ManualBindingProbe { id -> probeResult(id) },
            downloads = manager,
            scope = scope,
            clock = { NOW_MS },
            intervalMs = 0,
        )
        return PlaylistViewModel(
            savedStateHandle = SavedStateHandle(mapOf("id" to routeId)),
            api = api,
            music = music,
            playlistCache = PlaylistCacheRepository(
                playlistDao, FakeSyncedKvDao(), JsonUtil.json,
            ),
            sync = SyncRepository(
                api = api,
                store = FakeSyncStore(),
                applier = SyncApplier(),
                json = JsonUtil.json,
                connectivity = connectivity,
                appScope = scope,
                initiallyReady = true,
            ),
            downloads = manager,
            refresher = scanner,
            controller = controller,
            queueManager = queueManager,
            settings = settings,
            json = JsonUtil.json,
            appScope = scope,
        )
    }

    @Before
    fun setUp() {
        scheduler = TestCoroutineScheduler()
        Dispatchers.setMain(StandardTestDispatcher(scheduler))
        scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(scheduler))
        api = FakePlaylistApi()
        dao = FakeDownloadDao()
        playlistDao = FakeSyncedPlaylistDao()
        probeResult = { ManualProbe.NotBound }
    }

    @After
    fun tearDown() {
        scope.cancel()
        Dispatchers.resetMain()
    }

    // ── downloadMenu gating ──

    @Test
    fun `downloadMenu facts - member rows filter + updatable downloaded 双计`() =
        runTest(scheduler) {
            val vm = newViewModel(
                tracks = listOf(track("111"), track("file_x"), track("qq_9")),
            )
            dao.upsert(row("111", DownloadState.COMPLETED))
            dao.upsert(row("file_x", DownloadState.COMPLETED))
            dao.upsert(row("qq_9", DownloadState.QUEUED))
            dao.upsert(row("333", DownloadState.COMPLETED))   // 非成员行不计
            advanceUntilIdle()
            scheduler.advanceUntilIdle()

            assertEquals(DownloadMenuFacts(updatable = 1, downloaded = 3), vm.downloadMenu.value)
            scope.cancel()
        }

    @Test
    fun `downloadMenu facts - qq_ bv_ yt_ 前缀曲计入 updatable`() =
        runTest(scheduler) {
            // T18：L752 闸换口 isUnlockManualTrackId——外源曲 COMPLETED 行同挂
            // 「检查音源更新」（可手动绑定，陈旧工件同该重下）；file_/形不达
            // 收单集的前缀串仍滤除
            val vm = newViewModel(
                tracks = listOf(
                    track("111"),
                    track("qq_004b3F0m0YgHhD"),
                    track("bv_BV1xx411c7mD"),
                    track("yt_dQw4w9WgXcQ"),
                    track("qq_0034abc"),          // songmid <10 位——收单集拒
                    track("file_x"),
                ),
            )
            dao.upsert(row("111", DownloadState.COMPLETED))
            dao.upsert(row("qq_004b3F0m0YgHhD", DownloadState.COMPLETED))
            dao.upsert(row("bv_BV1xx411c7mD", DownloadState.COMPLETED))
            dao.upsert(row("yt_dQw4w9WgXcQ", DownloadState.COMPLETED))
            dao.upsert(row("qq_0034abc", DownloadState.COMPLETED))
            dao.upsert(row("file_x", DownloadState.COMPLETED))
            advanceUntilIdle()
            scheduler.advanceUntilIdle()

            assertEquals(DownloadMenuFacts(updatable = 4, downloaded = 6), vm.downloadMenu.value)
            scope.cancel()
        }

    // ── checkDownloadUpdates ──

    @Test
    fun `checkDownloadUpdates empty candidates - 没有可检查的已下载曲目`() =
        runTest(scheduler) {
            val vm = newViewModel()
            advanceUntilIdle()
            val received = mutableListOf<String>()
            val job = launch { vm.notice.collect { received += it } }
            advanceUntilIdle()

            vm.checkDownloadUpdates()
            advanceUntilIdle()

            assertEquals(listOf("没有可检查的已下载曲目"), received)
            job.cancel()
            scope.cancel()
        }

    @Test
    fun `checkDownloadUpdates stale binding - requeues and posts summary notice`() =
        runTest(scheduler) {
            val vm = newViewModel(tracks = listOf(track("111")))
            dao.upsert(row("111", DownloadState.COMPLETED, downloadedAt = 1_000L))
            probeResult = {
                ManualProbe.Bound(
                    UnlockManualHit(
                        source = "youtube",
                        mediaId = "dQw4w9WgXcQ",
                        updatedAt = "2026-03-01 00:00:00",
                    ),
                )
            }
            advanceUntilIdle()
            scheduler.advanceUntilIdle()
            val received = mutableListOf<String>()
            val job = launch { vm.notice.collect { received += it } }
            advanceUntilIdle()

            vm.checkDownloadUpdates()
            advanceUntilIdle()
            scheduler.advanceUntilIdle()
            advanceUntilIdle()

            // 全链钉：过期绑定 → redownload 落 QUEUED（playlistId 带路由上下文）
            assertEquals(DownloadState.QUEUED, dao.byTrackId("111")?.state)
            assertEquals("srv_42", dao.byTrackId("111")?.playlistId)
            assertEquals(listOf("发现 1 首音源更新，已重新加入下载"), received)
            job.cancel()
            scope.cancel()
        }

    @Test
    fun `checkDownloadUpdates while running - 已有检查任务进行中 then cancel notice`() =
        runTest(scheduler) {
            val vm = newViewModel(tracks = listOf(track("111")))
            dao.upsert(row("111", DownloadState.COMPLETED))
            val gate = CompletableDeferred<Unit>()
            probeResult = { gate.await(); ManualProbe.NotBound }
            advanceUntilIdle()
            scheduler.advanceUntilIdle()
            val received = mutableListOf<String>()
            val job = launch { vm.notice.collect { received += it } }
            advanceUntilIdle()

            vm.checkDownloadUpdates()
            scheduler.runCurrent()          // 扫描起跑进 probe gate——Running 在飞
            assertTrue(
                vm.scanState.value is DownloadRefreshScanner.ScanState.Running,
            )

            vm.checkDownloadUpdates()       // 在飞快查臂
            advanceUntilIdle()
            vm.cancelScan()
            scheduler.advanceUntilIdle()
            advanceUntilIdle()

            assertEquals(listOf("已有检查任务进行中", "已取消检查"), received)
            job.cancel()
            scope.cancel()
        }

    @Test
    fun `Done with foreign ownerKey - no notice`() = runTest(scheduler) {
        val vm = newViewModel(tracks = listOf(track("111")))
        dao.upsert(row("111", DownloadState.COMPLETED))
        advanceUntilIdle()
        scheduler.advanceUntilIdle()
        val received = mutableListOf<String>()
        val job = launch { vm.notice.collect { received += it } }
        advanceUntilIdle()

        // 他屏/他单发起的扫描轮（ownerKey≠本屏路由）——Done 终态不吃 notice
        scanner.start("srv_999", listOf(track("111")), "srv_999")
        scheduler.advanceUntilIdle()
        advanceUntilIdle()

        assertEquals(emptyList<String>(), received)
        job.cancel()
        scope.cancel()
    }

    // ── deleteDownloaded / deleteTrackDownload ──

    @Test
    fun `deleteDownloaded removes member rows only - 已删除 N 首本地下载`() =
        runTest(scheduler) {
            val vm = newViewModel(tracks = listOf(track("111"), track("222")))
            dao.upsert(row("111", DownloadState.COMPLETED))
            dao.upsert(row("333", DownloadState.COMPLETED))   // 非成员行不动
            advanceUntilIdle()
            scheduler.advanceUntilIdle()
            val received = mutableListOf<String>()
            val job = launch { vm.notice.collect { received += it } }
            advanceUntilIdle()

            vm.deleteDownloaded()
            advanceUntilIdle()
            scheduler.advanceUntilIdle()
            advanceUntilIdle()

            assertNull(dao.byTrackId("111"))
            assertEquals(DownloadState.COMPLETED, dao.byTrackId("333")?.state)
            assertEquals(listOf("已删除 1 首本地下载"), received)
            job.cancel()
            scope.cancel()
        }

    @Test
    fun `download deletion failure posts no success and cancellation stays silent`() = runTest(scheduler) {
        val vm = newViewModel()
        dao.upsert(row("111", DownloadState.COMPLETED))
        val notices = mutableListOf<String>()
        val collector = launch { vm.notice.collect { notices += it } }
        advanceUntilIdle()

        deleteFailure = java.io.IOException("DAO delete failed")
        vm.deleteDownloaded()
        advanceUntilIdle()
        assertEquals(listOf("删除下载失败，请重试"), notices)
        assertEquals(DownloadState.COMPLETED, dao.byTrackId("111")?.state)

        deleteFailure = kotlinx.coroutines.CancellationException("cancel delete")
        vm.deleteTrackDownload(track("111"))
        advanceUntilIdle()
        assertEquals(listOf("删除下载失败，请重试"), notices)
        assertEquals(DownloadState.COMPLETED, dao.byTrackId("111")?.state)
        collector.cancel()
        scope.cancel()
    }

    @Test
    fun `deleteDownloaded empty - 没有已下载的曲目`() = runTest(scheduler) {
        val vm = newViewModel()
        advanceUntilIdle()
        scheduler.advanceUntilIdle()
        val received = mutableListOf<String>()
        val job = launch { vm.notice.collect { received += it } }
        advanceUntilIdle()

        vm.deleteDownloaded()
        advanceUntilIdle()

        assertEquals(listOf("没有已下载的曲目"), received)
        job.cancel()
        scope.cancel()
    }

    @Test
    fun `deleteTrackDownload removes row - 全静默无 notice`() = runTest(scheduler) {
        val vm = newViewModel(tracks = listOf(track("111")))
        dao.upsert(row("111", DownloadState.PAUSED))
        advanceUntilIdle()
        scheduler.advanceUntilIdle()
        val received = mutableListOf<String>()
        val job = launch { vm.notice.collect { received += it } }
        advanceUntilIdle()

        vm.deleteTrackDownload(track("111"))
        advanceUntilIdle()
        scheduler.advanceUntilIdle()
        advanceUntilIdle()

        assertNull(dao.byTrackId("111"))
        assertEquals(emptyList<String>(), received)    // 行删静默口径
        job.cancel()
        scope.cancel()
    }

    @Test
    fun `deleteTrackDownload no row - 静默无 notice`() = runTest(scheduler) {
        val vm = newViewModel(tracks = listOf(track("111")))
        advanceUntilIdle()
        scheduler.advanceUntilIdle()
        val received = mutableListOf<String>()
        val job = launch { vm.notice.collect { received += it } }
        advanceUntilIdle()

        vm.deleteTrackDownload(track("111"))
        advanceUntilIdle()
        scheduler.advanceUntilIdle()
        advanceUntilIdle()

        assertEquals(emptyList<String>(), received)
        job.cancel()
        scope.cancel()
    }

    private companion object {
        private const val NOW_MS = 1_775_001_600_000L     // 2026-04-01 00:00:00Z
    }
}

/** playlist VM 测试面 api：`serverPlaylistDetail` 可编程，其余委托 playback fake */
private class FakePlaylistApi : MeowSyncApi by FakeMeowSyncApi() {
    var detailResponder: suspend (Long) -> ServerPlaylistResponse = {
        ServerPlaylistResponse(200, ServerPlaylist(id = it, name = "云单"))
    }

    override suspend fun serverPlaylistDetail(id: Long): ServerPlaylistResponse =
        detailResponder(id)
}
