package io.github.aimkiray.meowsync.feature.home

import android.app.Application
import androidx.media3.session.MediaController
import io.github.aimkiray.meowsync.core.data.FakeConnectivityObserver
import io.github.aimkiray.meowsync.core.data.FakeDownloadDao
import io.github.aimkiray.meowsync.core.data.FakePlaylistTombstoneDao
import io.github.aimkiray.meowsync.core.data.FakeSyncStore
import io.github.aimkiray.meowsync.core.data.FakeSyncedKvDao
import io.github.aimkiray.meowsync.core.data.FakeSyncedPlaylistDao
import io.github.aimkiray.meowsync.core.data.LibraryPlaylistBrief
import io.github.aimkiray.meowsync.core.data.PlaylistCacheRepository
import io.github.aimkiray.meowsync.core.data.SettingsRepository
import io.github.aimkiray.meowsync.core.data.SyncApplier
import io.github.aimkiray.meowsync.core.data.SyncRepository
import io.github.aimkiray.meowsync.core.data.SyncedKvDao
import io.github.aimkiray.meowsync.core.data.SyncedPlaylistDao
import io.github.aimkiray.meowsync.core.data.SyncedPlaylistEntity
import io.github.aimkiray.meowsync.core.download.DownloadLayout
import io.github.aimkiray.meowsync.core.download.testTrackDownloadManager
import io.github.aimkiray.meowsync.core.model.ImportPlaylistBody
import io.github.aimkiray.meowsync.core.model.ServerPlaylist
import io.github.aimkiray.meowsync.core.model.ServerPlaylistResponse
import io.github.aimkiray.meowsync.core.model.ServerPlaylistsResponse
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
import io.github.aimkiray.meowsync.core.util.JsonUtil
import io.github.aimkiray.meowsync.feature.fakeSettingsRepository
import io.github.aimkiray.meowsync.ui.components.ScreenState
import com.google.common.util.concurrent.Futures
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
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
 * `HomeViewModel` 首页/加载链回归（Robolectric——`PlaybackController` 惰性
 * MediaController 需真 Context，service 绑定失败由 init runCatching 吞掉）：
 * - archives 拉取楔死自愈：`refreshArchives` 重试作废在途 job 重发（对齐
 *   `PlaylistViewModel.reload`），挂起请求由 VM 层超时收口落 Error；
 * - `_busy` CAS 原子入场：连点 `importPlaylist` 只发一发，finally 复位后可再发；
 * - `library` stateIn 失败通道：上游 Room Flow 抛错落 `ScreenState.Error` 不崩。
 *
 * 调度纪律：`PlaybackController.init` 重连退避环是常驻 delay 环，
 * `advanceUntilIdle` 在其上永不收敛（OOM 实锤）——本类只用
 * `runCurrent`/`advanceTimeBy` 有界推进，用例尾部 `scope.cancel()` 止血
 *（runTest 收尾会排空共享 scheduler，不先杀环会被拖死）。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26])
@OptIn(ExperimentalCoroutinesApi::class)
class HomeViewModelTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val base = "http://test.local/".toHttpUrl()
    private lateinit var scheduler: TestCoroutineScheduler
    private lateinit var scope: CoroutineScope
    private lateinit var api: FakeHomeApi
    private lateinit var playlistDao: FakeSyncedPlaylistDao
    private lateinit var kvDao: FakeSyncedKvDao

    private fun newViewModel(
        api: MeowSyncApi = this.api,
        playlistDao: SyncedPlaylistDao = this.playlistDao,
        kvDao: SyncedKvDao = this.kvDao,
    ): HomeViewModel {
        val settings: SettingsRepository = fakeSettingsRepository()
        val connectivity = FakeConnectivityObserver()
        val registry = TrackRegistry()
        val queueManager =
            QueueManager(FakeQueueSnapshotDao(), JsonUtil.json, registry, settings, scope)
        val manager = testTrackDownloadManager(
            dao = FakeDownloadDao(),
            // 随机唯一目录——各用例各调一次本工厂，同名目录会撞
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
            scope = scope,
        )
        // PlaybackController.init 重连环止血（对齐 PlaybackControllerTest）：
        // 即败 future 让 awaitController 快败进退避 delay——不给假缝时真
        // buildAsync 同样挂死/超时续环，advanceUntilIdle 会被拖成死环 OOM
        controller.futureFactory = {
            Futures.immediateFailedFuture<MediaController>(RuntimeException("test-no-service"))
        }
        return HomeViewModel(
            api = api,
            playlistCache = PlaylistCacheRepository(playlistDao, kvDao, JsonUtil.json),
            tombstones = FakePlaylistTombstoneDao(),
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
            controller = controller,
            music = MusicRepository(api, JsonUtil.json),
            settings = settings,
            json = JsonUtil.json,
            appScope = scope,
        )
    }

    @Before
    fun setUp() {
        // 单 scheduler 三向共享（Main/runTest/appScope）；VM 用例各自
        // newViewModel()——init 即触发 refreshArchives，responder 须先于构造挂上
        scheduler = TestCoroutineScheduler()
        Dispatchers.setMain(StandardTestDispatcher(scheduler))
        scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(scheduler))
        api = FakeHomeApi()
        playlistDao = FakeSyncedPlaylistDao()
        kvDao = FakeSyncedKvDao()
    }

    @After
    fun tearDown() {
        scope.cancel()
        Dispatchers.resetMain()
    }

    @Test
    fun `refreshArchives wedged job timeout lands Error then retry recovers`() =
        runTest(scheduler) {
            // 请求永挂（楔死）：VM 层 20s 兜底收口 → 非 Ready 态落 Error（带重试钮）
            api.serverPlaylistsResponder = { awaitCancellation() }
            val vm = newViewModel()
            advanceTimeBy(HomeViewModel.ARCHIVES_FETCH_TIMEOUT_MS + 1)
            runCurrent()

            val err = vm.archives.value
            assertTrue(err is ScreenState.Error)
            assertEquals("请求超时，请重试", (err as ScreenState.Error).message)

            // 重试即重启 job——楔死批作废重发，恢复 Ready
            val playlist = ServerPlaylist(id = 7, name = "云端歌单", trackCount = 3)
            api.serverPlaylistsResponder = {
                ServerPlaylistsResponse(200, listOf(playlist))
            }
            vm.refreshArchives()
            runCurrent()

            val s = vm.archives.value
            assertTrue(s is ScreenState.Ready)
            assertEquals(listOf(playlist), (s as ScreenState.Ready).data)
            scope.cancel()      // 止血 controller 重连环——runTest 收尾排空不炸
        }

    @Test
    fun `refreshArchives cancels in-flight request on retry`() = runTest(scheduler) {
        // 在途挂起时调重试：isActive 早退会把 Loading 锁死——cancel+relaunch 重发
        var hanging = true
        api.serverPlaylistsResponder = {
            if (hanging) awaitCancellation() else ServerPlaylistsResponse(200)
        }
        val vm = newViewModel()
        scheduler.runCurrent()   // job1 起跑并楔死在 awaitCancellation（20s 未到）
        assertTrue(vm.archives.value is ScreenState.Loading)
        assertEquals(1, api.serverPlaylistsCalls)

        hanging = false
        vm.refreshArchives()
        runCurrent()

        assertEquals(2, api.serverPlaylistsCalls)
        assertTrue(vm.archives.value is ScreenState.Ready)
        scope.cancel()
    }

    @Test
    fun `importPlaylist double tap fires once and busy resets`() = runTest(scheduler) {
        val vm = newViewModel()
        runCurrent()

        // CAS 原子入场：协程未起跑的第二发同步被拒（旧 check-then-set 会双发）
        vm.importPlaylist("12345678")
        vm.importPlaylist("12345678")
        runCurrent()

        assertEquals(1, api.importCalls)
        assertFalse(vm.busy.value)

        // busy 已复位——后续调用可正常再发
        vm.importPlaylist("12345678")
        runCurrent()

        assertEquals(2, api.importCalls)
        assertFalse(vm.busy.value)
        scope.cancel()
    }

    @Test
    fun `library upstream failure lands Error state`() = runTest(scheduler) {
        // 上游 Room Flow 抛错 → catch 落 Error（不崩 collect、不留永久 Loading）
        val boomDao = object : SyncedPlaylistDao by FakeSyncedPlaylistDao() {
            override fun observeAlive(): Flow<List<SyncedPlaylistEntity>> =
                flow<List<SyncedPlaylistEntity>> { throw RuntimeException("db boom") }
        }
        val vm = newViewModel(playlistDao = boomDao)
        val states = mutableListOf<ScreenState<List<LibraryPlaylistBrief>>>()
        // 前景 launch 收集须注册先行（WhileSubscribed 无订阅不跑上游）
        val job = launch { vm.library.collect { states += it } }
        runCurrent()

        assertTrue(states.first() is ScreenState.Loading)
        assertTrue(states.last() is ScreenState.Error)
        job.cancel()
        scope.cancel()
    }

    @Test
    fun `library Error retry resubscribes upstream and recovers Ready`() =
        runTest(scheduler) {
            // F2 死流恢复链：catch 落 Error 后上游 Flow 已终结——Error 态重试钮
            // 与下拉刷新同走 syncNow，由其发 libraryRetry 触发 flatMapLatest 重收
            val delegate = FakeSyncedPlaylistDao()
            var boom = true
            val boomDao = object : SyncedPlaylistDao by delegate {
                // boom 须判在收集体内——observeAlive() 只在 PlaylistCacheRepository
                // 构建期调一次，判在调用处会把首查结果钉死
                override fun observeAlive(): Flow<List<SyncedPlaylistEntity>> = flow {
                    if (boom) throw RuntimeException("db boom")
                    emitAll(delegate.aliveFlow)
                }
            }
            val vm = newViewModel(playlistDao = boomDao)
            val states = mutableListOf<ScreenState<List<LibraryPlaylistBrief>>>()
            // 前景 launch 收集须注册先行（WhileSubscribed 无订阅不跑上游）
            val job = launch { vm.library.collect { states += it } }
            runCurrent()

            assertTrue(states.first() is ScreenState.Loading)
            assertTrue(states.last() is ScreenState.Error)

            // 上游恢复 + 触发重订阅 → Ready（syncNow 本体失败与否不影响本链）
            boom = false
            delegate.upsert(
                SyncedPlaylistEntity(
                    playlistId = "p1", name = "歌单", coverImgUrl = null,
                    trackCount = 2, updatedAt = 1, deleted = false, rawJson = "{}",
                ),
            )
            vm.syncNow()
            runCurrent()

            val s = states.last()
            assertTrue(s is ScreenState.Ready)
            assertEquals(listOf("p1"), (s as ScreenState.Ready).data.map { it.playlistId })
            job.cancel()
            scope.cancel()
        }
}

/**
 * home VM 测试面 api：`serverPlaylists`/`importPlaylist` 可编程（挂起
 * responder 模拟楔死请求），其余端点委托 playback fake（error("unused") 防误用）。
 */
private class FakeHomeApi : MeowSyncApi by FakeMeowSyncApi() {
    var serverPlaylistsCalls = 0
    var serverPlaylistsResponder: suspend () -> ServerPlaylistsResponse = {
        ServerPlaylistsResponse(200)
    }
    var importCalls = 0
    var importResponder: suspend (ImportPlaylistBody) -> ServerPlaylistResponse = {
        ServerPlaylistResponse(200)
    }

    override suspend fun serverPlaylists(): ServerPlaylistsResponse {
        serverPlaylistsCalls++
        return serverPlaylistsResponder()
    }

    override suspend fun importPlaylist(body: ImportPlaylistBody): ServerPlaylistResponse {
        importCalls++
        return importResponder(body)
    }
}
