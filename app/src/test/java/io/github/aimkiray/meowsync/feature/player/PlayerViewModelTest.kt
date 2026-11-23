package io.github.aimkiray.meowsync.feature.player

import android.app.Application
import androidx.media3.session.MediaController
import io.github.aimkiray.meowsync.core.data.FakeConnectivityObserver
import io.github.aimkiray.meowsync.core.data.FakeDownloadDao
import io.github.aimkiray.meowsync.core.data.FakeSyncApi
import io.github.aimkiray.meowsync.core.data.FakeSyncStore
import io.github.aimkiray.meowsync.core.data.FakeSyncedKvDao
import io.github.aimkiray.meowsync.core.data.FakeSyncedPlaylistDao
import io.github.aimkiray.meowsync.core.data.PlaylistCacheRepository
import io.github.aimkiray.meowsync.core.data.SyncApplier
import io.github.aimkiray.meowsync.core.data.SyncRepository
import io.github.aimkiray.meowsync.core.data.SyncedKvEntity
import io.github.aimkiray.meowsync.core.data.SyncedPlaylistEntity
import io.github.aimkiray.meowsync.core.download.DownloadLayout
import io.github.aimkiray.meowsync.core.download.DownloadedCoverIndex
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
 * 候选规格 B §E：player 屏「添加到歌单」回归（Robolectric——`PlaybackController`
 * 惰性 MediaController 需真 Context）：
 * - 写口：`addToPlaylist` = `SyncRepository.appendTrackToPlaylist` 锁内读改写
 *   + 行标脏 + lib:index 重建 + 防抖回推；notice 走 `playlistAppendNotice` 口径；
 * - picker 数据源：`addablePlaylists` 滤除 index-only 占位与 `single_song_`
 *   剪枝自动销毁通道（`saved_queue_` 合法本地单保留）。
 * 装配与 HistoryViewModelTest 同款（单 scheduler 三向共享——推送随泵驱动）。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26])
@OptIn(ExperimentalCoroutinesApi::class)
class PlayerViewModelTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val base = "http://test.local/".toHttpUrl()
    private lateinit var scheduler: TestCoroutineScheduler
    private lateinit var scope: CoroutineScope
    private lateinit var syncStore: FakeSyncStore
    private lateinit var syncApi: FakeSyncApi
    private lateinit var playlistDao: FakeSyncedPlaylistDao
    private lateinit var kvDao: FakeSyncedKvDao
    private lateinit var vm: PlayerViewModel

    private fun track(id: String) = Track(id = id, name = "歌-$id")

    private fun playlistRow(id: String, name: String = "歌单A") = SyncedPlaylistEntity(
        playlistId = id,
        name = name,
        coverImgUrl = null,
        trackCount = 1,
        updatedAt = 1L,
        deleted = false,
        rawJson = """{"id":"$id","name":"$name","tracks":[{"id":"t0"}],"trackCount":1}""",
    )

    @Before
    fun setUp() {
        // 单 scheduler 三向共享（Main/runTest/manager+repo scope）；裸 TestScope()
        // 的 never-entered job 会在 pump 后提前终结——普通 CoroutineScope 规避
        scheduler = TestCoroutineScheduler()
        Dispatchers.setMain(StandardTestDispatcher(scheduler))
        scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(scheduler))
        val settings = fakeSettingsRepository()
        val registry = TrackRegistry()
        val connectivity = FakeConnectivityObserver()
        val queueManager =
            QueueManager(FakeQueueSnapshotDao(), JsonUtil.json, registry, settings, scope)
        val api = FakeMeowSyncApi()
        val music = MusicRepository(api, JsonUtil.json)
        val downloads = testTrackDownloadManager(
            dao = FakeDownloadDao(),
            layout = DownloadLayout(tmp.newFolder("dl")) { Long.MAX_VALUE },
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
            // init 重连/轮询环是 Dispatchers.Main 上的常驻 delay 环——挂活
            // scope 时共享 scheduler 的 advanceUntilIdle/runTest 收尾排空永不
            // 收敛（OOM 实锤）。挂「已取消」独占 scope 让该环不起跑
            scope = CoroutineScope(
                SupervisorJob() + Dispatchers.Main.immediate,
            ).also { it.cancel() },
        )
        controller.futureFactory = {
            Futures.immediateFailedFuture<MediaController>(RuntimeException("test-no-service"))
        }
        syncStore = FakeSyncStore()
        syncApi = FakeSyncApi()
        playlistDao = FakeSyncedPlaylistDao()
        kvDao = FakeSyncedKvDao()
        vm = PlayerViewModel(
            controller = controller,
            queueManager = queueManager,
            settings = settings,
            downloads = downloads,
            serverUrlStore = FakeServerUrlStore(base),
            localCovers = DownloadedCoverIndex(
                locator = FakeLocalFileLocator(),
                rows = downloads.downloads,
                appScope = scope,
            ),
            playlistCache = PlaylistCacheRepository(playlistDao, kvDao, JsonUtil.json),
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
    fun `addToPlaylist 新曲 - 标脏回推且 notice 已加入`() = runTest(scheduler) {
        syncStore.playlists["pl_1"] = playlistRow("pl_1")
        val received = mutableListOf<String>()
        // Channel receiveAsFlow——收集须注册先行（BUFFERED 先 emit 亦可，订阅先行口径统一）
        val job = launch { vm.notice.collect { received += it } }
        advanceUntilIdle()

        vm.addToPlaylist(track("t9"), "pl_1")
        advanceUntilIdle()
        scheduler.advanceUntilIdle()   // 防抖推送一趟（appScope 同钟——1.5s 虚拟延迟跳过）

        assertEquals(listOf("已加入《歌单A》"), received)
        // pl_1 非本地单 → 曲挂 addedTracks、trackCount+1（PlaylistDocEdit 写分支簿记）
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

    @Test
    fun `addablePlaylists - index-only 占位与 single_song_ 壳滤除`() = runTest(scheduler) {
        playlistDao.aliveFlow.value = listOf(
            playlistRow("pl_a"),
            playlistRow("single_song_x", name = "分享壳"),
            playlistRow("saved_queue_1", name = "待播快照"),
        )
        // lib:index 登记 ghost_id 无行 → fromIndexOnly 占位（picker 排除项）
        kvDao.kvFlow.value = mapOf(
            "lib:index" to SyncedKvEntity(
                key = "lib:index",
                valueJson = """{"order":["pl_a","ghost_id","single_song_x","saved_queue_1"],"playlists":[{"id":"ghost_id","name":"幽灵","trackCount":3}]}""",
                updatedAt = 1L,
                deleted = false,
            ),
        )
        var latest: List<String>? = null
        // WhileSubscribed(5s)——订阅先行后 collect 落定；前景 launch 同钟泵
        val job = launch { vm.addablePlaylists.collect { v -> latest = v.map { it.playlistId } } }
        advanceUntilIdle()

        assertEquals(listOf("pl_a", "saved_queue_1"), latest)
        job.cancel()
    }
}
