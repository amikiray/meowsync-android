package io.github.aimkiray.meowsync.feature.downloads

import android.app.Application
import androidx.media3.session.MediaController
import io.github.aimkiray.meowsync.core.data.DownloadDao
import io.github.aimkiray.meowsync.core.data.DownloadEntity
import io.github.aimkiray.meowsync.core.data.DownloadState
import io.github.aimkiray.meowsync.core.data.FakeConnectivityObserver
import io.github.aimkiray.meowsync.core.data.FakeDownloadDao
import io.github.aimkiray.meowsync.core.data.SettingsRepository
import io.github.aimkiray.meowsync.core.download.DownloadLayout
import io.github.aimkiray.meowsync.core.download.testTrackDownloadManager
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
import io.github.aimkiray.meowsync.ui.components.AppNotices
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
 * §11.5 `DownloadsViewModel` 回归（Robolectric——`PlaybackController` 惰性
 * MediaController 需真 Context，service 绑定失败由 init runCatching 吞掉）：
 * - S9：COMPLETED 行音频工件外删 → `playDownloaded` 不静默走网络流，
 *   经 `AppNotices` 报「下载文件已被删除」；
 * - S1：`retryFailed` 挂起段真异常 → runCatching 收口报「操作失败」；
 * - S13：`uiState` 首帧 loaded=false，combine 首发后 true（空态不闪）；
 * - S6：COMPLETED + `cover:*` 副工件备注落 noteText，不占红字 errorText。
 *
 * `PlaybackController.playQueue` 会挂 `awaitController`（Robolectric 无真
 * service），故 playDownloaded 只测早退分支；入队/source 归口由
 * `QueueViewModelTest`/`DownloadNoticesTest` 覆盖。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26])
@OptIn(ExperimentalCoroutinesApi::class)
class DownloadsViewModelTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val base = "http://test.local/".toHttpUrl()
    private lateinit var scheduler: TestCoroutineScheduler
    private lateinit var dao: FakeDownloadDao
    private lateinit var scope: CoroutineScope
    private lateinit var vm: DownloadsViewModel

    private fun entity(
        trackId: String,
        state: DownloadState,
        filePath: String? = null,
        coverPath: String? = null,
        error: String? = null,
        title: String = "",
        artist: String = "",
    ) = DownloadEntity(
        trackId = trackId,
        playlistId = null,
        state = state,
        progress = 0f,
        filePath = filePath,
        bytes = 0,
        totalBytes = null,
        coverPath = coverPath,
        lyricsPath = null,
        downloadedAt = null,
        error = error,
        updatedAt = 0,
        title = title,
        artist = artist,
        durationMs = 0,
    )

    private fun newViewModel(downloadDao: DownloadDao = dao): DownloadsViewModel {
        val settings: SettingsRepository = fakeSettingsRepository()
        val registry = TrackRegistry()
        val connectivity = FakeConnectivityObserver()
        val queueManager =
            QueueManager(FakeQueueSnapshotDao(), JsonUtil.json, registry, settings, scope)
        val manager = testTrackDownloadManager(
            dao = downloadDao,
            // 随机唯一目录——setUp 与 retryFailed 用例各调一次本工厂，同名目录会撞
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
                    music = MusicRepository(FakeMeowSyncApi(), JsonUtil.json),
                    downloads = FakeLocalFileLocator(),
                    settings = settings,
                    connectivity = connectivity,
                    registry = registry,
                    baseUrlStore = FakeServerUrlStore(base),
                    prober = testArtifactProber(FakeMeowSyncApi(), FakeServerUrlStore(base)),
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
        return DownloadsViewModel(
            downloadsManager = manager,
            settings = settings,
            trackRegistry = registry,
            playbackController = controller,
        )
    }

    @Before
    fun setUp() {
        // 单 scheduler 三向共享（Main/runTest/manager scope）；裸 TestScope()
        // 的 never-entered job 会在 pump 后提前终结——普通 CoroutineScope 规避
        scheduler = TestCoroutineScheduler()
        Dispatchers.setMain(StandardTestDispatcher(scheduler))
        dao = FakeDownloadDao()
        scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(scheduler))
        vm = newViewModel()
    }

    @After
    fun tearDown() {
        scope.cancel()
        Dispatchers.resetMain()
    }

    private fun completedRow(trackId: String = "t1") = DownloadRowUi(
        trackId = trackId,
        title = "歌-$trackId",
        subtitle = "",
        artist = "",
        durationMs = 0,
        state = DownloadState.COMPLETED,
        stateLabel = "已完成",
        progress = 1f,
        bytes = 0,
        totalBytes = null,
        sizeText = "0 B",
        errorText = null,
        noteText = null,
    )

    @Test
    fun `playDownloaded on externally deleted audio posts readable notice`() = runTest(scheduler) {
        // S9：COMPLETED 行在案但音频工件被外删——不许静默网络回退
        dao.upsert(entity("t1", DownloadState.COMPLETED, filePath = "downloads/t1.mp3"))
        val notices = mutableListOf<String>()
        // 前景 launch（backgroundScope 任务不被 advanceUntilIdle 驱动——只有旁挂
        // 前台任务时才顺带跑）——收集须注册先行；断言后 job.cancel() 收口
        val job = launch { AppNotices.events.collect { notices += it } }

        vm.playDownloaded(completedRow("t1"))
        advanceUntilIdle()
        scheduler.advanceUntilIdle()

        assertEquals(listOf("下载文件已被删除，请重新下载"), notices)
        job.cancel()
    }

    @Test
    fun `playDownloaded without completed row posts same notice`() = runTest(scheduler) {
        // 行非 COMPLETED / 行缺席——`audioFile` 命中口径（COMPLETED+存在）同样 null
        dao.upsert(entity("t1", DownloadState.RUNNING, filePath = "downloads/t1.mp3"))
        val notices = mutableListOf<String>()
        // 前景 launch（backgroundScope 任务不被 advanceUntilIdle 驱动——只有旁挂
        // 前台任务时才顺带跑）——收集须注册先行；断言后 job.cancel() 收口
        val job = launch { AppNotices.events.collect { notices += it } }

        vm.playDownloaded(completedRow("t1"))
        advanceUntilIdle()

        assertEquals(listOf("下载文件已被删除，请重新下载"), notices)
        job.cancel()
    }

    @Test
    fun `retryFailed failure is caught and posted to AppNotices`() = runTest(scheduler) {
        // S1：挂起段异常（DAO 抛错）——runCatching 收口 → 可读提示，不裸奔 uncaught
        val throwingDao = object : DownloadDao by dao {
            override suspend fun byState(states: List<DownloadState>): List<DownloadEntity> {
                if (states == listOf(DownloadState.FAILED)) error("dao boom")
                return dao.byState(states)
            }
        }
        val vm = newViewModel(throwingDao)
        val notices = mutableListOf<String>()
        // 前景 launch（backgroundScope 任务不被 advanceUntilIdle 驱动——只有旁挂
        // 前台任务时才顺带跑）——收集须注册先行；断言后 job.cancel() 收口
        val job = launch { AppNotices.events.collect { notices += it } }

        vm.retryFailed()
        advanceUntilIdle()

        assertEquals(listOf("操作失败，请重试"), notices)
        job.cancel()
    }

    @Test
    fun `uiState marks loaded after first emission and maps sidecar note`() = runTest(scheduler) {
        dao.upsert(
            entity(
                "t1",
                DownloadState.COMPLETED,
                error = "cover:rename",
                title = "晴天",
                artist = "周杰伦",
            ),
        )
        val states = mutableListOf<DownloadsViewModel.DownloadsUiState>()
        // 前景 launch（backgroundScope 任务不被 advanceUntilIdle 驱动——只有旁挂
        // 前台任务时才顺带跑）——收集须注册先行；断言后 job.cancel() 收口
        val job = launch { vm.uiState.collect { states += it } }
        advanceUntilIdle()

        // S13：首帧 loaded=false（Loading 态），combine 首发后 true
        assertFalse(states.first().loaded)
        val latest = states.last()
        assertTrue(latest.loaded)
        val row = latest.rows.single()
        assertEquals("晴天", row.title)
        // S6：COMPLETED 的 cover:* 备注走低度 noteText——errorText 保持 null
        assertNull(row.errorText)
        assertEquals("封面未保存", row.noteText)
        job.cancel()
    }

    @Test
    fun `uiState surfaces mapped failure error on failed rows`() = runTest(scheduler) {
        dao.upsert(entity("t1", DownloadState.FAILED, error = "UNPLAYABLE:UNLOCK_FAILED"))
        val states = mutableListOf<DownloadsViewModel.DownloadsUiState>()
        // 前景 launch（backgroundScope 任务不被 advanceUntilIdle 驱动——只有旁挂
        // 前台任务时才顺带跑）——收集须注册先行；断言后 job.cancel() 收口
        val job = launch { vm.uiState.collect { states += it } }
        advanceUntilIdle()

        val row = states.last().rows.single()
        assertEquals("曲目不可播放（无可用音源）", row.errorText)
        assertNull(row.noteText)
        assertTrue(states.last().hasFailed)
        job.cancel()
    }
}

