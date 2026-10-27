package io.github.aimkiray.meowsync.feature.search

import android.app.Application
import androidx.media3.session.MediaController
import io.github.aimkiray.meowsync.core.data.DownloadEntity
import io.github.aimkiray.meowsync.core.data.DownloadState
import io.github.aimkiray.meowsync.core.data.FakeConnectivityObserver
import io.github.aimkiray.meowsync.core.data.FakeDownloadDao
import io.github.aimkiray.meowsync.core.data.SettingsRepository
import io.github.aimkiray.meowsync.core.download.DownloadLayout
import io.github.aimkiray.meowsync.core.download.testTrackDownloadManager
import io.github.aimkiray.meowsync.core.model.AiLyricTranslateBody
import io.github.aimkiray.meowsync.core.model.AiLyricTranslateResponse
import io.github.aimkiray.meowsync.core.model.AiStatusResponse
import io.github.aimkiray.meowsync.core.model.AuthMeResponse
import io.github.aimkiray.meowsync.core.model.AuthStatusResponse
import io.github.aimkiray.meowsync.core.model.AuthUserResponse
import io.github.aimkiray.meowsync.core.model.CredentialsBody
import io.github.aimkiray.meowsync.core.model.ExternalLyricResponse
import io.github.aimkiray.meowsync.core.model.ImportPlaylistBody
import io.github.aimkiray.meowsync.core.model.LyricCandidatesResponse
import io.github.aimkiray.meowsync.core.model.LyricManualHitResponse
import io.github.aimkiray.meowsync.core.model.LyricManualPickBody
import io.github.aimkiray.meowsync.core.model.MatchStateResponse
import io.github.aimkiray.meowsync.core.model.OkResponse
import io.github.aimkiray.meowsync.core.model.QqStatusResponse
import io.github.aimkiray.meowsync.core.model.RetryMatchBody
import io.github.aimkiray.meowsync.core.model.RetryMatchResponse
import io.github.aimkiray.meowsync.core.model.ServerPlaylistResponse
import io.github.aimkiray.meowsync.core.model.ServerPlaylistsResponse
import io.github.aimkiray.meowsync.core.model.SongDownloadStatusResponse
import io.github.aimkiray.meowsync.core.model.SongMetaBody
import io.github.aimkiray.meowsync.core.model.SongMetaResponse
import io.github.aimkiray.meowsync.core.model.SyncPullResponse
import io.github.aimkiray.meowsync.core.model.SyncPushRequest
import io.github.aimkiray.meowsync.core.model.SyncPushResponse
import io.github.aimkiray.meowsync.core.model.Track
import io.github.aimkiray.meowsync.core.model.UnlockCandidatesResponse
import io.github.aimkiray.meowsync.core.model.UnlockManualHitResponse
import io.github.aimkiray.meowsync.core.model.UnlockManualPickBody
import io.github.aimkiray.meowsync.core.network.MeowSyncApi
import io.github.aimkiray.meowsync.core.network.MusicRepository
import io.github.aimkiray.meowsync.core.playback.FakeLocalFileLocator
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
import io.github.aimkiray.meowsync.ui.components.ScreenState
import com.google.common.util.concurrent.Futures
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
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
 * §13.4 search 屏「清空后结果残留」回归：
 * `onQueryChange(blank)` 须 `_searched` 复位 + 作废在途 searchJob
 * （迟到回包不回填已清空的三态）；`_keyword` 保留供 `retry()` 重搜。
 *
 * `PlaybackController` 需真实 Context（media3 `MediaController` 惰性连接，
 * service 绑定失败由 init 的 runCatching 吞掉）——故跑 Robolectric；
 * 其余依赖全内存 fake / 未驱动 TestScope（仓库无 mock 框架）。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26])
@OptIn(ExperimentalCoroutinesApi::class)
class SearchViewModelTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val base = "http://test.local/".toHttpUrl()
    private lateinit var api: FakeNeteaseApi
    private lateinit var music: MusicRepository
    private lateinit var downloadDao: FakeDownloadDao
    private lateinit var dlDir: java.io.File

    /** 单 scheduler 共享 Main/runTest——dlScope 同钟驱动 manager 内部 launch */
    private lateinit var scheduler: TestCoroutineScheduler
    private lateinit var dlScope: CoroutineScope

    @Before
    fun setUp() {
        scheduler = TestCoroutineScheduler()
        Dispatchers.setMain(StandardTestDispatcher(scheduler))
        api = FakeNeteaseApi()
        api.responder = { name, _ ->
            when (name) {
                "search_hot" -> json("""{"code":200,"result":{"hots":[{"first":"热词A"}]}}""")
                "cloudsearch" -> json(
                    """{"code":200,"result":{"songs":[{"id":1,"name":"S1"}],"songCount":1}}""",
                )
                "search" -> json("""{"code":200,"result":{"playlists":[],"playlistCount":0}}""")
                "search_suggest" -> json(
                    """{"code":200,"result":{"allMatch":[{"keyword":"ab","type":1}]}}""",
                )
                else -> error("unexpected neteaseApi call: $name")
            }
        }
        music = MusicRepository(api, JsonUtil.json)
    }

    @After
    fun tearDown() {
        if (::dlScope.isInitialized) dlScope.cancel()
        Dispatchers.resetMain()
    }

    private fun json(raw: String): JsonObject = JsonUtil.json.parseToJsonElement(raw).jsonObject

    private fun newViewModel(
        settings: SettingsRepository = fakeSettingsRepository(),
    ): SearchViewModel {
        val registry = TrackRegistry()
        val queueManager =
            QueueManager(FakeQueueSnapshotDao(), JsonUtil.json, registry, settings, TestScope())
        val connectivity = FakeConnectivityObserver()
        val resolver = StreamUrlResolver(
            music = music,
            downloads = FakeLocalFileLocator(),
            settings = settings,
            connectivity = connectivity,
            registry = registry,
            baseUrlStore = FakeServerUrlStore(base),
            prober = testArtifactProber(api, FakeServerUrlStore(base)),
        )
        val app: Application = RuntimeEnvironment.getApplication()
        val controller = PlaybackController(
            context = app,
            queueManager = queueManager,
            settings = settings,
            prefetcher = StreamPrefetcher(
                queueManager, resolver, OkHttpClient(), FakeServerUrlStore(base), TestScope(),
            ),
            // init 重连/轮询环是 Dispatchers.Main 上的常驻 delay 环——挂活
            // scope（含裸 TestScope）时共享 scheduler 的 advanceUntilIdle/
            // runTest 收尾排空永不收敛（OOM 实锤）。挂「已取消」独占 scope
            // 让该环不起跑；playQueue 走调用方协程上下文，断言面不受影响
            scope = CoroutineScope(
                SupervisorJob() + Dispatchers.Main.immediate,
            ).also { it.cancel() },
        )
        // 防未来用例触 playQueue 撞真 buildAsync（同 HomeViewModelTest 缝注）：
        // 即败 future 让 awaitController 快败，不依赖 Robolectric service 绑定
        controller.futureFactory = {
            Futures.immediateFailedFuture<MediaController>(RuntimeException("test-no-service"))
        }
        downloadDao = FakeDownloadDao()
        dlScope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(scheduler))
        dlDir = tmp.newFolder("dl")
        val downloads = testTrackDownloadManager(
            dao = downloadDao,
            layout = DownloadLayout(dlDir) { Long.MAX_VALUE },
            settings = settings,
            connectivity = connectivity,
            scope = dlScope,
        )
        return SearchViewModel(
            music = music,
            controller = controller,
            queueManager = queueManager,
            downloads = downloads,
            settings = settings,
        )
    }

    @Test
    fun `submit 后清空 X 回引导态 - searched 复位且结果不再滞留`() = runTest(scheduler) {
        val vm = newViewModel()
        advanceUntilIdle()
        vm.onQueryChange("abc")
        vm.submit()
        advanceUntilIdle()
        assertTrue(vm.searched.value)
        assertEquals("abc", vm.keyword.value)
        val songs = vm.songs.value
        assertTrue(songs is ScreenState.Ready && songs.data.size == 1)

        // 结果页点「清空 X」——修前 searched 恒 true，结果区滞留旧列表
        vm.onQueryChange("")
        assertFalse(vm.searched.value)
        advanceUntilIdle()
        assertFalse(vm.searched.value)
        assertTrue(vm.suggestions.value.isEmpty())
    }

    @Test
    fun `空白输入同样回引导态 - 空格输入不算已搜`() = runTest(scheduler) {
        val vm = newViewModel()
        advanceUntilIdle()
        vm.submit("abc")
        advanceUntilIdle()
        assertTrue(vm.searched.value)

        vm.onQueryChange("   ")
        assertFalse(vm.searched.value)
    }

    @Test
    fun `清空作废在途搜索 - 迟到回包不回填三态`() = runTest(scheduler) {
        val gate = CompletableDeferred<JsonObject>()
        api.responder = { name, _ ->
            when (name) {
                "search_hot" -> json("""{"code":200,"result":{"hots":[]}}""")
                else -> gate.await()
            }
        }
        val vm = newViewModel()
        advanceUntilIdle()          // search_hot 落、suggest collector 就位
        vm.onQueryChange("abc")
        vm.submit()
        advanceUntilIdle()          // 双路 async 挂上 gate——三态停 Loading
        assertTrue(vm.searched.value)
        assertEquals(ScreenState.Loading, vm.songs.value)
        assertTrue(api.calls.containsAll(listOf("cloudsearch", "search")))

        vm.onQueryChange("")        // 清空：searched 复位 + 在途 job 作废
        gate.complete(
            json("""{"code":200,"result":{"songs":[{"id":9,"name":"晚到"}],"songCount":1}}"""),
        )
        advanceUntilIdle()

        assertFalse(vm.searched.value)
        assertEquals(ScreenState.Loading, vm.songs.value)      // Ready 未被迟包回填
        assertEquals(ScreenState.Loading, vm.playlists.value)
    }

    @Test
    fun `清空后 retry 仍按原关键词重搜 - keyword 保留`() = runTest(scheduler) {
        val vm = newViewModel()
        advanceUntilIdle()
        vm.submit("abc")
        advanceUntilIdle()
        vm.onQueryChange("")
        assertFalse(vm.searched.value)
        api.calls.clear()

        vm.retry()
        advanceUntilIdle()

        assertTrue(vm.searched.value)
        assertEquals("abc", vm.keyword.value)
        assertTrue(api.calls.containsAll(listOf("cloudsearch", "search")))
    }

    // ── S5/F2：下载提示以 enqueue 同事务回传的分级为准——与 History/Queue 同口径 ──

    @Test
    fun `downloadTrack on completed row posts 已下载 without re-enqueue`() = runTest(scheduler) {
        val vm = newViewModel()
        advanceUntilIdle()
        // F2：完好 COMPLETED 判据须工件在案——真建 downloads/<id>.<ext>
        java.io.File(dlDir, "downloads/1.mp3").apply {
            parentFile?.mkdirs()
            writeBytes(byteArrayOf(1))
        }
        downloadDao.upsert(
            DownloadEntity(
                trackId = "1", playlistId = null, state = DownloadState.COMPLETED,
                progress = 1f, filePath = "downloads/1.mp3", bytes = 0,
                totalBytes = null, coverPath = null, lyricsPath = null,
                downloadedAt = null, error = null, updatedAt = 0,
                title = "", artist = "", durationMs = 0,
            ),
        )
        advanceUntilIdle()

        val received = mutableListOf<String>()
        // 前景 launch（backgroundScope 任务不被 advanceUntilIdle 驱动——只有旁挂
        // 前台任务时才顺带跑）——收集须注册先行；断言后 job.cancel() 收口
        val job = launch { vm.notice.collect { received += it } }
        advanceUntilIdle()   // collector 就位（MutableSharedFlow 无 replay——须先订阅）

        vm.downloadTrack(Track(id = "1", name = "S1"))
        advanceUntilIdle()

        assertEquals(listOf("已下载"), received)
        // 行未被重复入队重写
        assertEquals(DownloadState.COMPLETED, downloadDao.rows["1"]?.state)
        assertEquals(1, downloadDao.rows.size)
        job.cancel()
    }

    @Test
    fun `downloadTrack on ghost completed row re-enqueues`() = runTest(scheduler) {
        // F2：行在件亡的幽灵 COMPLETED（filePath 指空）——引擎判后
        // 重排 QUEUED 报「已加入下载队列」，VM 不再凭下载前快照判态
        val vm = newViewModel()
        advanceUntilIdle()
        downloadDao.upsert(
            DownloadEntity(
                trackId = "1", playlistId = null, state = DownloadState.COMPLETED,
                progress = 1f, filePath = null, bytes = 0,
                totalBytes = null, coverPath = null, lyricsPath = null,
                downloadedAt = null, error = null, updatedAt = 0,
                title = "", artist = "", durationMs = 0,
            ),
        )
        advanceUntilIdle()

        val received = mutableListOf<String>()
        val job = launch { vm.notice.collect { received += it } }
        advanceUntilIdle()

        vm.downloadTrack(Track(id = "1", name = "S1"))
        advanceUntilIdle()
        scheduler.advanceUntilIdle()

        assertEquals(listOf("已加入下载队列"), received)
        assertEquals(DownloadState.QUEUED, downloadDao.rows["1"]?.state)
        job.cancel()
    }

    @Test
    fun `downloadTrack on fresh track enqueues and reports 已加入下载队列`() = runTest(scheduler) {
        val vm = newViewModel()
        advanceUntilIdle()
        val received = mutableListOf<String>()
        // 前景 launch（backgroundScope 任务不被 advanceUntilIdle 驱动——只有旁挂
        // 前台任务时才顺带跑）——收集须注册先行；断言后 job.cancel() 收口
        val job = launch { vm.notice.collect { received += it } }
        advanceUntilIdle()

        vm.downloadTrack(Track(id = "2", name = "S2"))
        advanceUntilIdle()
        scheduler.advanceUntilIdle()   // enqueue 内部 launch → QUEUED 落库

        assertEquals(listOf("已加入下载队列"), received)
        assertEquals(DownloadState.QUEUED, downloadDao.rows["2"]?.state)
        // S18：search 屏无歌单上下文——playlistId 恒 null
        assertNull(downloadDao.rows["2"]?.playlistId)
        job.cancel()
    }
}

/**
 * `neteaseApi` 可挂起编程 fake——`CompletableDeferred` gate 供「在途作废」
 * 用例挂住双路搜索；其余端点调用即错防误用（与既有 Stub/Fake 同形）。
 */
private class FakeNeteaseApi : MeowSyncApi {
    val calls = mutableListOf<String>()
    var responder: suspend (String, Map<String, String>) -> JsonObject = { name, _ ->
        error("unexpected neteaseApi call: $name")
    }

    override suspend fun neteaseApi(
        apiName: String,
        params: Map<String, String>,
        exemptUiRequestTimeout: Boolean,
    ): JsonObject {
        calls += apiName
        return responder(apiName, params)
    }

    override suspend fun authStatus(): AuthStatusResponse = error("unused")
    override suspend fun authMe(): AuthMeResponse = error("unused")
    override suspend fun authSetup(body: CredentialsBody): AuthUserResponse = error("unused")
    override suspend fun authLogin(body: CredentialsBody): AuthUserResponse = error("unused")
    override suspend fun authLogout(): OkResponse = error("unused")

    override suspend fun externalLyric(
        id: String,
        title: String,
        artist: String,
        durationSec: Long,
    ): ExternalLyricResponse = error("unused")

    override suspend fun lyricCandidates(
        id: String,
        title: String,
        artist: String,
        durationSec: Long?,
    ): LyricCandidatesResponse = error("unused")
    override suspend fun manualLyric(id: String): LyricManualHitResponse = error("unused")
    override suspend fun bindManualLyric(body: LyricManualPickBody): LyricManualHitResponse =
        error("unused")
    override suspend fun unbindManualLyric(id: String): OkResponse = error("unused")

    override suspend fun unlockCandidates(id: String, keyword: String?): UnlockCandidatesResponse =
        error("unused")
    override suspend fun manualUnlock(id: String): UnlockManualHitResponse = error("unused")
    override suspend fun bindManualUnlock(body: UnlockManualPickBody): UnlockManualHitResponse =
        error("unused")
    override suspend fun unbindManualUnlock(id: String): OkResponse = error("unused")

    override suspend fun aiStatus(): AiStatusResponse = error("unused")
    override suspend fun aiLyricTranslate(body: AiLyricTranslateBody): AiLyricTranslateResponse =
        error("unused")

    override suspend fun serverPlaylists(): ServerPlaylistsResponse = error("unused")
    override suspend fun serverPlaylistDetail(id: Long): ServerPlaylistResponse = error("unused")
    override suspend fun importPlaylist(body: ImportPlaylistBody): ServerPlaylistResponse =
        error("unused")
    override suspend fun refreshPlaylist(id: Long): ServerPlaylistResponse = error("unused")
    override suspend fun deletePlaylist(id: Long): OkResponse = error("unused")
    override suspend fun removeLocalMirror(localId: String): OkResponse = error("unused")

    override suspend fun fileSongArtifact(
        id: String,
        playlistId: String,
        kind: String,
    ): String = error("unused")

    override suspend fun songDownloadStatus(id: String): SongDownloadStatusResponse =
        error("unused")

    override suspend fun headSongArtifact(id: String, playlistId: String, kind: String): String? =
        error("unused")

    override suspend fun matchState(trackId: String): MatchStateResponse = error("unused")
    override suspend fun retryMatch(body: RetryMatchBody): RetryMatchResponse = error("unused")

    override suspend fun songMeta(songId: String): SongMetaResponse = error("unused")
    override suspend fun putSongMeta(songId: String, body: SongMetaBody): SongMetaResponse =
        error("unused")

    override suspend fun syncPull(since: Long): SyncPullResponse = error("unused")
    override suspend fun syncPush(body: SyncPushRequest): SyncPushResponse = error("unused")

    override suspend fun qqStatus(): QqStatusResponse = error("unused")
}
