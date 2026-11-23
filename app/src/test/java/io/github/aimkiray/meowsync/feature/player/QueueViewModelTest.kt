package io.github.aimkiray.meowsync.feature.player

import io.github.aimkiray.meowsync.core.data.DownloadEntity
import io.github.aimkiray.meowsync.core.data.DownloadState
import io.github.aimkiray.meowsync.core.data.FakeConnectivityObserver
import io.github.aimkiray.meowsync.core.data.FakeDownloadDao
import io.github.aimkiray.meowsync.core.data.FakeSyncApi
import io.github.aimkiray.meowsync.core.data.FakeSyncStore
import io.github.aimkiray.meowsync.core.data.FakeSyncedKvDao
import io.github.aimkiray.meowsync.core.data.FakeSyncedPlaylistDao
import io.github.aimkiray.meowsync.core.data.PlaylistCacheRepository
import io.github.aimkiray.meowsync.core.data.SettingsRepository
import io.github.aimkiray.meowsync.core.data.SyncApplier
import io.github.aimkiray.meowsync.core.data.SyncRepository
import io.github.aimkiray.meowsync.core.data.SyncedPlaylistEntity
import io.github.aimkiray.meowsync.core.download.DownloadedCoverIndex
import io.github.aimkiray.meowsync.core.download.DownloadLayout
import io.github.aimkiray.meowsync.core.download.testTrackDownloadManager
import io.github.aimkiray.meowsync.core.model.Track
import io.github.aimkiray.meowsync.core.playback.FakeLocalFileLocator
import io.github.aimkiray.meowsync.core.playback.FakeQueuePlayer
import io.github.aimkiray.meowsync.core.playback.FakeQueueSnapshotDao
import io.github.aimkiray.meowsync.core.playback.FakeServerUrlStore
import io.github.aimkiray.meowsync.core.playback.LoopMode
import io.github.aimkiray.meowsync.core.playback.QueueItemSourceType
import io.github.aimkiray.meowsync.core.playback.QueueManager
import io.github.aimkiray.meowsync.core.playback.QueueSource
import io.github.aimkiray.meowsync.core.playback.TrackRegistry
import io.github.aimkiray.meowsync.core.util.JsonUtil
import io.github.aimkiray.meowsync.feature.fakeSettingsRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import java.io.File
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * §13.4 queue 屏 `QueueViewModel` 回归（纯 JVM——无 Context 依赖）：
 * - S18：`download()` 只把列表形队列来源（PLAYLIST/ALBUM/ARTIST）的 id
 *   登记进 `DownloadEntity.playlistId`；SINGLE（id=trackId）/SEARCH/
 *   HISTORY/QUEUE 源一律 null——防污染 archives「已下载 x」徽标 join 键；
 * - S5/F2：`download()` 提示文案以 `enqueue` 同事务回传的分级为准
 *   （完好 COMPLETED→「已下载」、在飞→「已在下载队列中」、幽灵行→重排「已加入」）；
 * - S8：`coverUrl` 本地 `.cover` 工件（file://）居首，远端兜底。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class QueueViewModelTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val base = "http://test.local/".toHttpUrl()
    private lateinit var scheduler: TestCoroutineScheduler
    private lateinit var dao: FakeDownloadDao
    private lateinit var scope: CoroutineScope
    private lateinit var settings: SettingsRepository
    private lateinit var qm: QueueManager
    private lateinit var registry: TrackRegistry
    private lateinit var coverLocator: FakeLocalFileLocator
    private lateinit var covers: DownloadedCoverIndex
    private lateinit var syncStore: FakeSyncStore
    private lateinit var syncApi: FakeSyncApi
    private lateinit var vm: QueueViewModel
    private lateinit var dlDir: File

    private fun entity(
        trackId: String,
        state: DownloadState,
        coverPath: String? = null,
        filePath: String? = null,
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
        // （DownloadStateMachineTest 的 storeScope 同款 SupervisorJob 装配）
        scheduler = TestCoroutineScheduler()
        Dispatchers.setMain(StandardTestDispatcher(scheduler))
        dao = FakeDownloadDao()
        scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(scheduler))
        registry = TrackRegistry()
        settings = fakeSettingsRepository()
        qm = QueueManager(FakeQueueSnapshotDao(), JsonUtil.json, registry, settings, scope)
        qm.attachPlayer(FakeQueuePlayer())
        dlDir = tmp.newFolder("dl")
        val downloads = testTrackDownloadManager(
            dao = dao,
            layout = DownloadLayout(dlDir) { Long.MAX_VALUE },
            settings = settings,
            connectivity = FakeConnectivityObserver(),
            scope = scope,
        )
        coverLocator = FakeLocalFileLocator()
        covers = DownloadedCoverIndex(
            locator = coverLocator,
            rows = downloads.downloads,
            appScope = scope,
        )
        covers.start()
        // 候选规格 B §E 一致性扩展：picker 数据源 + 「添加到歌单」写口；
        // appScope 共享 scheduler——防抖推送随 advanceUntilIdle 驱动
        syncStore = FakeSyncStore()
        syncApi = FakeSyncApi()
        vm = QueueViewModel(
            queueManager = qm,
            downloads = downloads,
            serverUrlStore = FakeServerUrlStore(base),
            localCovers = covers,
            playlistCache = PlaylistCacheRepository(
                FakeSyncedPlaylistDao(), FakeSyncedKvDao(), JsonUtil.json,
            ),
            sync = SyncRepository(
                api = syncApi,
                store = syncStore,
                applier = SyncApplier(),
                json = JsonUtil.json,
                connectivity = FakeConnectivityObserver(),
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

    private fun track(id: String) = Track(id = id, name = "歌-$id")

    private suspend fun playAs(type: QueueItemSourceType, sourceId: String?) {
        qm.playQueue(
            tracks = listOf(track("t1")),
            startIndex = 0,
            source = QueueSource(type, sourceId, "来源"),
        )
        scheduler.advanceUntilIdle()
    }

    @Test
    fun `download under single source does not stamp playlistId`() = runTest(scheduler) {
        // S18：playDownloaded 建的 SINGLE 源 id=trackId——登记会污染 join 键
        playAs(QueueItemSourceType.SINGLE, "t1")
        vm.download(track("t1"))
        scheduler.advanceUntilIdle()

        assertNull(dao.rows["t1"]?.playlistId)
        assertEquals("已加入下载队列", vm.notice.first())
    }

    @Test
    fun `download under playlist source stamps its id`() = runTest(scheduler) {
        playAs(QueueItemSourceType.PLAYLIST, "srv_9")
        vm.download(track("t1"))
        scheduler.advanceUntilIdle()

        assertEquals("srv_9", dao.rows["t1"]?.playlistId)
        assertEquals("已加入下载队列", vm.notice.first())
    }

    @Test
    fun `download under album or artist source stamps its id`() = runTest(scheduler) {
        for ((type, id) in listOf(
            QueueItemSourceType.ALBUM to "alb_1",
            QueueItemSourceType.ARTIST to "art_1",
        )) {
            dao.clear()
            advanceUntilIdle()   // downloadStates 同步清空（陈旧行态会走「已在下载队列中」早退）
            playAs(type, id)
            vm.download(track("t1"))
            advanceUntilIdle()   // 单 scheduler 共享——manager enqueue 内部 launch 一并驱动
            assertEquals(id, dao.rows["t1"]?.playlistId)
            assertEquals("已加入下载队列", vm.notice.first())
        }
    }

    @Test
    fun `download under search history queue sources does not stamp playlistId`() = runTest(scheduler) {
        for (type in listOf(
            QueueItemSourceType.SEARCH,
            QueueItemSourceType.HISTORY,
            QueueItemSourceType.QUEUE,
        )) {
            dao.clear()
            advanceUntilIdle()   // 同上——陈旧行态会走「已在下载队列中」早退
            playAs(type, "some_ctx")
            vm.download(track("t1"))
            advanceUntilIdle()
            assertNull("$type 不应登记 playlistId", dao.rows["t1"]?.playlistId)
            assertEquals("已加入下载队列", vm.notice.first())
        }
    }

    @Test
    fun `download on completed track reports 已下载 without re-enqueue`() = runTest(scheduler) {
        // F2：完好 COMPLETED（工件在案）→ ALREADY_DOWNLOADED——
        // D9 工件在案判据须有真文件，否则按幽灵行重排
        File(dlDir, "downloads/t1.mp3").apply {
            parentFile?.mkdirs()
            writeBytes(byteArrayOf(1))
        }
        dao.upsert(
            entity("t1", DownloadState.COMPLETED, filePath = "downloads/t1.mp3"),
        )
        scheduler.advanceUntilIdle()
        advanceUntilIdle()

        vm.download(track("t1"))
        scheduler.advanceUntilIdle()
        assertEquals("已下载", vm.notice.first())
        // 未被入队重写（仍 COMPLETED 单行）
        assertEquals(DownloadState.COMPLETED, dao.rows["t1"]?.state)
        assertEquals(1, dao.rows.size)
    }

    @Test
    fun `download on ghost completed row re-enqueues`() = runTest(scheduler) {
        // F2：filePath=null 的幽灵 COMPLETED——VM 以引擎判后回传为准，
        // 行变 QUEUED + 报「已加入下载队列」（旧快照早退会把自愈挡死）
        dao.upsert(entity("t1", DownloadState.COMPLETED))
        scheduler.advanceUntilIdle()
        advanceUntilIdle()

        vm.download(track("t1"))
        scheduler.advanceUntilIdle()
        assertEquals("已加入下载队列", vm.notice.first())
        assertEquals(DownloadState.QUEUED, dao.rows["t1"]?.state)
    }

    @Test
    fun `download on in-flight track reports 已在下载队列中`() = runTest(scheduler) {
        dao.upsert(entity("t1", DownloadState.RUNNING))
        scheduler.advanceUntilIdle()
        advanceUntilIdle()

        vm.download(track("t1"))
        scheduler.advanceUntilIdle()
        assertEquals("已在下载队列中", vm.notice.first())
        assertEquals(DownloadState.RUNNING, dao.rows["t1"]?.state)
    }

    @Test
    fun `toggleLoop cycles NONE-ALL-ONE and writes through to settings`() = runTest(scheduler) {
        // §9.3 Finamp 次序 NONE→ALL→ONE→NONE；F1：镜像落 queueState.loopMode 且
        // 写穿 SettingsRepository 真源（顶栏循环钮链路 = vm.toggleLoop → QueueManager）。
        // 空偏好 → 出厂默认 DEFAULT_LOOP_MODE（=ALL）经 init collect 先落镜像——切环自 ALL 起
        scheduler.advanceUntilIdle()
        assertEquals(LoopMode.ALL, vm.queueState.value.loopMode)

        vm.toggleLoop()
        scheduler.advanceUntilIdle()
        assertEquals(LoopMode.ONE, vm.queueState.value.loopMode)
        assertEquals("ONE", settings.loopMode.first())

        vm.toggleLoop()
        scheduler.advanceUntilIdle()
        assertEquals(LoopMode.NONE, vm.queueState.value.loopMode)
        assertEquals("NONE", settings.loopMode.first())

        vm.toggleLoop()
        scheduler.advanceUntilIdle()
        assertEquals(LoopMode.ALL, vm.queueState.value.loopMode)
        assertEquals("ALL", settings.loopMode.first())
    }

    @Test
    fun `coverUrl prefers local cover artifact`() = runTest(scheduler) {
        // S8：COMPLETED + coverPath 在案 + 文件存在 → file:// URI 居首
        val cover = File(tmp.root, "t1.cover").apply { writeText("x") }
        coverLocator.coverFiles["t1"] = cover
        dao.upsert(entity("t1", DownloadState.COMPLETED, coverPath = "t1.cover"))
        scheduler.advanceUntilIdle()

        assertEquals(cover.toURI().toString(), vm.coverUrl(track("t1")))
    }

    @Test
    fun `coverUrl falls back to remote chain without local artifact`() = runTest(scheduler) {
        // 无本地下载行 → 远端链兜底（picUrl 路径——CoverThumbs.coverUrl 口径；
        // host 须走白名单图床——proxiedCoverUrl 对非白名单 fail-closed 归 null）
        val url = vm.coverUrl(track("t1").copy(picUrl = "http://p1.music.126.net/x.jpg"))
        assertTrue(url != null && url.startsWith("http"))
    }

    // ── 候选规格 B §E：行 ⋮「添加到歌单」= SyncRepository.appendTrackToPlaylist 写口 ──

    @Test
    fun `addToPlaylist 新曲 - 标脏回推且 notice 已加入`() = runTest(scheduler) {
        syncStore.playlists["pl_1"] = SyncedPlaylistEntity(
            playlistId = "pl_1",
            name = "歌单A",
            coverImgUrl = null,
            trackCount = 1,
            updatedAt = 1L,
            deleted = false,
            rawJson = """{"id":"pl_1","name":"歌单A","tracks":[{"id":"t0"}],"trackCount":1}""",
        )

        vm.addToPlaylist(track("t9"), "pl_1")
        scheduler.advanceUntilIdle()   // VM launch + 锁内 RMW + 防抖推送一趟（同钟）

        assertEquals("已加入《歌单A》", vm.notice.first())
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
    }
}
