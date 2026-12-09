package io.github.aimkiray.meowsync.feature.player

import android.app.Application
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.media3.session.MediaController
import app.cash.turbine.test
import io.github.aimkiray.meowsync.core.data.DownloadEntity
import io.github.aimkiray.meowsync.core.data.SettingsRepository
import io.github.aimkiray.meowsync.core.download.DownloadedCoverIndex
import io.github.aimkiray.meowsync.core.lyrics.LyricsRepository
import io.github.aimkiray.meowsync.core.model.ExternalLyricResponse
import io.github.aimkiray.meowsync.core.model.LyricCandidate
import io.github.aimkiray.meowsync.core.model.LyricCandidatesResponse
import io.github.aimkiray.meowsync.core.model.LyricManualHitResponse
import io.github.aimkiray.meowsync.core.model.ManualLyricHit
import io.github.aimkiray.meowsync.core.model.MatchedSong
import io.github.aimkiray.meowsync.core.model.OkResponse
import io.github.aimkiray.meowsync.core.model.RetryMatchResponse
import io.github.aimkiray.meowsync.core.model.SongMetaResponse
import io.github.aimkiray.meowsync.core.model.Track
import io.github.aimkiray.meowsync.core.model.YoutubeMeta
import io.github.aimkiray.meowsync.core.network.ApiException
import io.github.aimkiray.meowsync.core.network.MusicRepository
import io.github.aimkiray.meowsync.core.playback.FakeConnectivityObserver
import io.github.aimkiray.meowsync.core.playback.FakeLocalFileLocator
import io.github.aimkiray.meowsync.core.playback.FakeMeowSyncApi
import io.github.aimkiray.meowsync.core.playback.FakeQueuePlayer
import io.github.aimkiray.meowsync.core.playback.FakeQueueSnapshotDao
import io.github.aimkiray.meowsync.core.playback.FakeServerUrlStore
import io.github.aimkiray.meowsync.core.playback.PlaybackController
import io.github.aimkiray.meowsync.core.playback.QueueItemSourceType
import io.github.aimkiray.meowsync.core.playback.QueueManager
import io.github.aimkiray.meowsync.core.playback.QueueSource
import io.github.aimkiray.meowsync.core.playback.StreamPrefetcher
import io.github.aimkiray.meowsync.core.playback.StreamUrlResolver
import io.github.aimkiray.meowsync.core.playback.TrackRegistry
import io.github.aimkiray.meowsync.core.playback.testArtifactProber
import io.github.aimkiray.meowsync.core.util.JsonUtil
import io.github.aimkiray.meowsync.feature.MapDataStore
import io.github.aimkiray.meowsync.feature.MapSharedPreferences
import com.google.common.util.concurrent.Futures
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.TestScope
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
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * 手选词源 `LyricsViewModel` 回归（lyric-manual.js UI 层——Robolectric：
 * `PlaybackController` 惰性 MediaController 需真 Context，装配法对齐
 * `DownloadsViewModelTest`；controller 常驻轮询环挂已取消 scope 不起跑）。
 *
 * **时序坑（实测钉死）**：`viewModelScope` 的 120ms 高亮 tick 常驻环挂共享
 * scheduler——`runTest` 收尾排空时 tick 每趟重排 delay(120)，drain 永不收敛
 *（CPU 烧死在 SDK 26 Main Thread 的 coroutine 里）。每个用例必须走
 * [runVmTest]——try/finally 在 runTest **收尾排空之前**经公开
 * `getCloseable(JOB_KEY)` 取回 `CloseableCoroutineScope` 杀掉 viewModelScope；
 * `@After` 收口太晚（runTest 自己就不返回）。
 * 泵一律 `runCurrent()`（同理禁 `advanceUntilIdle`）。
 * `queueState.current` 经 `qm.playQueue` 直驱（已挂 `FakeQueuePlayer`，
 * 不触 controller 拉起链）。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26])
@OptIn(ExperimentalCoroutinesApi::class)
class LyricsViewModelPickerTest {

    private val base = "http://test.local/".toHttpUrl()
    private val src = QueueSource(QueueItemSourceType.PLAYLIST, "pl1", "测试单")

    private lateinit var scheduler: TestCoroutineScheduler
    private lateinit var scope: CoroutineScope
    private lateinit var api: FakeMeowSyncApi
    private lateinit var qm: QueueManager
    private lateinit var repo: LyricsRepository
    private lateinit var vm: LyricsViewModel
    private var settingWriteFailure: Exception? = null

    private val candA = LyricCandidate(
        extId = "lrclib_1", source = "lrclib", title = "晴天",
        artist = "周杰伦", album = "叶惠美", durationSec = 181.0, synced = true,
    )
    private val candB = LyricCandidate(
        extId = "kugou_2", source = "kugou", title = "晴天",
        durationSec = 175.5, synced = false, token = "tok",
    )

    private fun track(id: String) = Track(id = id, name = "歌$id", dt = 240_000)

    @Before
    fun setUp() {
        // 单 scheduler 三向共享（Main/runTest/manager scope）——QueueViewModelTest 同款
        scheduler = TestCoroutineScheduler()
        Dispatchers.setMain(StandardTestDispatcher(scheduler))
        scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(scheduler))
        api = FakeMeowSyncApi()
        api.externalLyricHandler = { _, _, _, _ -> ExternalLyricResponse(404) }
        api.manualLyricHandler = { throw ApiException(404, "no bind", 404) }
        val backing = MapDataStore()
        val failing = object : DataStore<Preferences> by backing {
            override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences {
                settingWriteFailure?.let { throw it }
                return backing.updateData(transform)
            }
        }
        val settings = SettingsRepository(failing, MapSharedPreferences())
        val registry = TrackRegistry()
        val connectivity = FakeConnectivityObserver()
        qm = QueueManager(FakeQueueSnapshotDao(), JsonUtil.json, registry, settings, scope)
        qm.attachPlayer(FakeQueuePlayer())
        repo = LyricsRepository(
            api, MusicRepository(api, JsonUtil.json), FakeLocalFileLocator(), JsonUtil.json,
        )
        val app: Application = RuntimeEnvironment.getApplication()
        val controller = PlaybackController(
            context = app,
            queueManager = qm,
            settings = settings,
            prefetcher = StreamPrefetcher(
                qm,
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
            // init 重连/轮询环是 Dispatchers.Main 常驻 delay 环——挂「已取消」
            // 独占 scope 让该环不起跑（DownloadsViewModelTest 原注照搬）
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
                .also { it.cancel() },
        )
        // 防未来用例触 playQueue 撞真 buildAsync（HomeViewModelTest 缝注）
        controller.futureFactory = {
            Futures.immediateFailedFuture<MediaController>(RuntimeException("test-no-service"))
        }
        val covers = DownloadedCoverIndex(
            locator = FakeLocalFileLocator(),
            rows = flowOf(emptyList<DownloadEntity>()),
            appScope = scope,
        )
        vm = LyricsViewModel(
            controller = controller,
            lyrics = repo,
            serverUrlStore = FakeServerUrlStore(base),
            settings = settings,
            appScope = scope,
            localCovers = covers,
        )
    }

    @After
    fun tearDown() {
        // runVmTest 的 finally 已杀 viewModelScope——此处幂等兜底
        //（断言路径未触 runVmTest 的角落不留活环）
        closeViewModelScope()
        scope.cancel()
        Dispatchers.resetMain()
    }

    private fun closeViewModelScope() {
        // 公开 getCloseable 取回 CloseableCoroutineScope 关闭（ViewModel 无
        // 公开 close()/clear()——onCleared 是 protected；key 值即
        // ViewModelKt.viewModelScope 落账用的 JOB_KEY 字面量）
        vm.getCloseable<AutoCloseable>(
            "androidx.lifecycle.viewmodel.internal.ViewModelCoroutineScope.JOB_KEY",
        )?.close()
    }

    /** runTest 包装：finally 在收尾排空**之前**杀 viewModelScope tick 环 */
    private fun runVmTest(testBody: suspend TestScope.() -> Unit) = runTest(scheduler) {
        try {
            testBody()
        } finally {
            closeViewModelScope()
        }
    }

    /** 建队驱动 queueState.current + collectLatest→load 落屏 */
    private suspend fun playTrack(t: Track) {
        qm.playQueue(tracks = listOf(t), startIndex = 0, source = src)
        scheduler.runCurrent()
    }

    private suspend fun playTrack(id: String) = playTrack(track(id))

    // ── openPicker 装载流 ──

    @Test
    fun `lyrics mode and size remain unchanged on write failure and retry normally`() = runVmTest {
        settingWriteFailure = java.io.IOException("settings write failed")
        vm.notice.test {
            vm.cycleDisplayMode()
            vm.adjustFontScale(0.1f)
            assertEquals("保存歌词设置失败，请重试", awaitItem())
            assertEquals("保存歌词设置失败，请重试", awaitItem())
            assertEquals("dual", vm.ui.value.displayMode)
            assertEquals(1.0f, vm.ui.value.fontScale)

            settingWriteFailure = kotlinx.coroutines.CancellationException("cancel setting write")
            vm.cycleDisplayMode()
            vm.adjustFontScale(0.1f)
            scheduler.runCurrent()
            expectNoEvents()
            assertEquals("dual", vm.ui.value.displayMode)
            assertEquals(1.0f, vm.ui.value.fontScale)

            settingWriteFailure = null
            vm.cycleDisplayMode()
            vm.adjustFontScale(0.1f)
            scheduler.runCurrent()
            assertEquals("original", vm.ui.value.displayMode)
            assertEquals(1.1f, vm.ui.value.fontScale)
        }
    }

    @Test
    fun `openPicker loads candidates and current binding`() = runVmTest {
        api.lyricCandidatesHandler = { id, _, _, _ ->
            assertEquals("100", id)
            LyricCandidatesResponse(200, listOf(candA, candB))
        }
        api.manualLyricHandler = {
            LyricManualHitResponse(
                200,
                hit = ManualLyricHit(lrc = "[00:01.00]词", source = "lrclib", extId = "lrclib_1"),
            )
        }
        playTrack("100")

        vm.openPicker()
        // Loading 同步可观测（launch 前已置位）
        assertEquals(LyricsViewModel.LyricPickerState.Loading, vm.candidateState.value)
        scheduler.runCurrent()

        val st = vm.candidateState.value as LyricsViewModel.LyricPickerState.Ready
        assertEquals(listOf("lrclib_1", "kugou_2"), st.candidates.map { it.extId })
        assertEquals("lrclib_1", st.bound?.extId)
        assertFalse(st.busy)
    }

    @Test
    fun `openPicker without binding reports bound null`() = runVmTest {
        api.lyricCandidatesHandler = { _, _, _, _ -> LyricCandidatesResponse(200, listOf(candA)) }
        // manualLyricHandler 默认即 404——「没挑过」常态结局归 null 不报错
        playTrack("100")

        vm.openPicker()
        scheduler.runCurrent()

        val st = vm.candidateState.value as LyricsViewModel.LyricPickerState.Ready
        assertNull(st.bound)
        assertEquals(1, st.candidates.size)
    }

    @Test
    fun `openPicker empty pool lands ready with empty list`() = runVmTest {
        api.lyricCandidatesHandler = { _, _, _, _ -> LyricCandidatesResponse(200, emptyList()) }
        playTrack("100")

        vm.openPicker()
        scheduler.runCurrent()

        val st = vm.candidateState.value as LyricsViewModel.LyricPickerState.Ready
        assertTrue(st.candidates.isEmpty())
    }

    @Test
    fun `openPicker without current track is a no-op`() = runVmTest {
        // 空队列（queue.current==null——入口钮此态本就不挂，方法再闸一层）
        vm.openPicker()
        scheduler.runCurrent()
        assertEquals(LyricsViewModel.LyricPickerState.Closed, vm.candidateState.value)
        assertTrue(api.calls.none { it.startsWith("lyricCandidates") })
    }

    @Test
    fun `openPicker re-entry while loading and ready is gated`() = runVmTest {
        var candidatesCalls = 0
        api.lyricCandidatesHandler = { _, _, _, _ ->
            candidatesCalls++
            LyricCandidatesResponse(200, listOf(candA))
        }
        playTrack("100")

        vm.openPicker()
        vm.openPicker()                              // Loading 重入——入口连点不双发
        scheduler.runCurrent()
        assertEquals(1, candidatesCalls)
        assertTrue(vm.candidateState.value is LyricsViewModel.LyricPickerState.Ready)

        vm.openPicker()                              // Ready 重入——面板已开不重拉
        scheduler.runCurrent()
        assertEquals(1, candidatesCalls)

        vm.dismissPicker()
        vm.openPicker()                              // 关后再开正常发
        scheduler.runCurrent()
        assertEquals(2, candidatesCalls)
    }

    @Test
    fun `dismiss during loading discards late result`() = runVmTest {
        api.lyricCandidatesHandler = { _, _, _, _ -> LyricCandidatesResponse(200, listOf(candA)) }
        playTrack("100")

        vm.openPicker()
        vm.dismissPicker()
        scheduler.runCurrent()   // 迟到的池落地被「态仍 Loading」闸丢弃

        assertEquals(LyricsViewModel.LyricPickerState.Closed, vm.candidateState.value)
    }

    // ── pick ──

    @Test
    fun `pick success closes sheet posts notice and hot-reloads via bindingEvents`() =
        runVmTest {
            var boundHit: ManualLyricHit? = null
            api.manualLyricHandler = {
                boundHit?.let { hit -> LyricManualHitResponse(200, hit = hit) }
                    ?: throw ApiException(404, "no bind", 404)
            }
            api.lyricCandidatesHandler = { _, _, _, _ ->
                LyricCandidatesResponse(200, listOf(candA, candB))
            }
            api.bindManualLyricHandler = { body ->
                assertEquals("100", body.id)
                assertEquals("lrclib_1", body.extId)
                boundHit = ManualLyricHit(
                    lrc = "[00:01.00]绑定词", source = "lrclib", extId = body.extId,
                )
                LyricManualHitResponse(200, hit = boundHit)
            }
            playTrack("100")
            vm.openPicker()
            scheduler.runCurrent()

            vm.pick(candA)
            scheduler.runCurrent()

            assertEquals(LyricsViewModel.LyricPickerState.Closed, vm.candidateState.value)
            assertEquals("已切换为 LRCLIB 词源", vm.notice.first())
            assertTrue(api.calls.any { it == "bindManualLyric(100,lrclib_1)" })
            // bindingEvents 联动：load() 热重载走手选覆盖层——词源/词面换绑上词
            assertEquals("lrclib", vm.ui.value.source)
            assertEquals(listOf("绑定词"), vm.ui.value.lines.map { it.text })
        }

    @Test
    fun `pick failure keeps sheet ready unbusies and toasts`() = runVmTest {
        api.lyricCandidatesHandler = { _, _, _, _ -> LyricCandidatesResponse(200, listOf(candA)) }
        api.bindManualLyricHandler = { LyricManualHitResponse(500) }   // code!=200 → false
        playTrack("100")
        vm.openPicker()
        scheduler.runCurrent()

        vm.pick(candA)
        scheduler.runCurrent()

        val st = vm.candidateState.value as LyricsViewModel.LyricPickerState.Ready
        assertFalse(st.busy)
        assertEquals(1, st.candidates.size)
        assertEquals("切换词源失败，请稍后再试", vm.notice.first())
    }

    @Test
    fun `pick double-tap is gated by busy flag`() = runVmTest {
        api.lyricCandidatesHandler = { _, _, _, _ -> LyricCandidatesResponse(200, listOf(candA)) }
        api.bindManualLyricHandler = { LyricManualHitResponse(200) }
        playTrack("100")
        vm.openPicker()
        scheduler.runCurrent()

        vm.pick(candA)
        vm.pick(candA)   // 同步连点——busy 闸已立，第二次直接拒
        scheduler.runCurrent()

        assertEquals(1, api.calls.count { it.startsWith("bindManualLyric") })
    }

    // ── unbind ──

    @Test
    fun `unbind success clears bound keeps sheet and toasts`() = runVmTest {
        var boundHit: ManualLyricHit? =
            ManualLyricHit(lrc = "[00:01.00]词", source = "ytm", extId = "ytm_x")
        api.manualLyricHandler = {
            boundHit?.let { hit -> LyricManualHitResponse(200, hit = hit) }
                ?: throw ApiException(404, "no bind", 404)
        }
        api.lyricCandidatesHandler = { _, _, _, _ -> LyricCandidatesResponse(200, listOf(candA)) }
        api.unbindManualLyricHandler = {
            boundHit = null
            OkResponse(200)
        }
        playTrack("100")
        vm.openPicker()
        scheduler.runCurrent()
        assertEquals("ytm_x", (vm.candidateState.value as LyricsViewModel.LyricPickerState.Ready).bound?.extId)

        vm.unbind()
        scheduler.runCurrent()

        val st = vm.candidateState.value as LyricsViewModel.LyricPickerState.Ready
        assertNull(st.bound)
        assertFalse(st.busy)
        assertEquals("已恢复自动匹配", vm.notice.first())
        assertTrue(api.calls.any { it == "unbindManualLyric(100)" })
    }

    @Test
    fun `unbind failure keeps bound and toasts`() = runVmTest {
        api.manualLyricHandler = {
            LyricManualHitResponse(
                200,
                hit = ManualLyricHit(lrc = "[00:01.00]词", source = "ytm", extId = "ytm_x"),
            )
        }
        api.lyricCandidatesHandler = { _, _, _, _ -> LyricCandidatesResponse(200, listOf(candA)) }
        api.unbindManualLyricHandler = { OkResponse(500) }
        playTrack("100")
        vm.openPicker()
        scheduler.runCurrent()

        vm.unbind()
        scheduler.runCurrent()

        val st = vm.candidateState.value as LyricsViewModel.LyricPickerState.Ready
        assertEquals("ytm_x", st.bound?.extId)   // 绑态原样保留
        assertFalse(st.busy)
        assertEquals("操作失败，请稍后再试", vm.notice.first())
    }

    // ── UGC 曲后台自动首配闸（load() → rematchUnbound）──

    @Test
    fun `ugc track with manual plain-text binding does not trigger rematch`() = runVmTest {
        // 手选纯文本绑定曲：lines 全 -1 哨兵——无 hasManualBinding 闸会被误判成
        // 「未绑外源全灭」误触 POST /match/retry（非自愿打写口+烧会话 rematch 槽）
        api.manualLyricHandler = {
            LyricManualHitResponse(
                200,
                hit = ManualLyricHit(
                    plain = "纯文甲\n纯文乙", source = "kugou", extId = "kugou_7", synced = false,
                ),
            )
        }
        api.retryMatchHandler = { RetryMatchResponse(200, matched = MatchedSong(id = "888")) }
        playTrack(
            Track(
                id = "yt_abcdefg", name = "ugc", dt = 200_000,
                youtube = YoutubeMeta(videoId = "abcdefg", title = "T", author = "A"),
            ),
        )
        scheduler.runCurrent()   // appScope.launch 的 rematch 若误发也在同 scheduler

        assertTrue(api.calls.none { it.startsWith("retryMatch") })
        assertEquals(listOf("纯文甲", "纯文乙"), vm.ui.value.lines.map { it.text })
    }

    @Test
    fun `ugc track unbound plain-text result still triggers rematch`() = runVmTest {
        // 对照组：无外源滚动行且未手选绑定 → 后台首配照常发（闸不误伤既有行为）
        var retried = 0
        api.retryMatchHandler = {
            retried++
            RetryMatchResponse(200)
        }
        api.externalLyricHandler = { _, _, _, _ ->
            ExternalLyricResponse(
                200, synced = false, plain = "纯文一\n纯文二", source = "lrclib", extId = "lrclib_1",
            )
        }
        playTrack(
            Track(
                id = "yt_abcdefg", name = "ugc", dt = 200_000,
                youtube = YoutubeMeta(videoId = "abcdefg", title = "T", author = "A"),
            ),
        )
        scheduler.runCurrent()

        assertEquals(1, retried)
    }

    // ── 换曲清态 ──

    @Test
    fun `track change clears picker back to closed`() = runVmTest {
        api.lyricCandidatesHandler = { _, _, _, _ -> LyricCandidatesResponse(200, listOf(candA)) }
        playTrack("100")
        vm.openPicker()
        scheduler.runCurrent()
        assertTrue(vm.candidateState.value is LyricsViewModel.LyricPickerState.Ready)

        playTrack("200")

        assertEquals(LyricsViewModel.LyricPickerState.Closed, vm.candidateState.value)
    }

    // ── offsetSaveMutex + offsetSaveGen 串行合并与并发保护 ──

    @Test
    fun `rapid synchronous adjustOffset burst coalesces to single latest PUT`() = runVmTest {
        val sent = mutableListOf<Int>()
        api.putSongMetaHandler = { id, body ->
            sent += body.offsetMs
            SongMetaResponse(200, id, body.offsetMs)
        }
        playTrack("100")

        vm.adjustOffset(LyricsViewModel.OFFSET_STEP_MS)   // gen 1 -> +500
        vm.adjustOffset(LyricsViewModel.OFFSET_STEP_MS)   // gen 2 -> +1000
        vm.adjustOffset(LyricsViewModel.OFFSET_STEP_MS)   // gen 3 -> +1500
        scheduler.runCurrent()

        assertEquals(listOf(1_500), sent)
        assertEquals(1_500, vm.ui.value.offsetMs)
        assertFalse(vm.ui.value.savingOffset)
        assertFalse(vm.ui.value.offsetSaveFailed)
    }

    @Test
    fun `rapid adjustOffset serializes in-flight PUT coalesces intermediates and ignores superseded failure`() = runVmTest {
        val firstGate = CompletableDeferred<SongMetaResponse>()
        val latestGate = CompletableDeferred<SongMetaResponse>()
        val sent = mutableListOf<Int>()
        api.putSongMetaHandler = { _, body ->
            sent += body.offsetMs
            when (sent.size) {
                1 -> firstGate.await()
                2 -> latestGate.await()
                else -> error("unexpected putSongMeta call #${sent.size} (${body.offsetMs})")
            }
        }
        playTrack("100")

        // First PUT starts in flight holding offsetSaveMutex
        vm.adjustOffset(LyricsViewModel.OFFSET_STEP_MS)   // gen 1 -> +500
        scheduler.runCurrent()
        assertEquals(listOf(500), sent)

        // Two more rapid ticks queue behind the mutex — neither hits the wire yet
        vm.adjustOffset(LyricsViewModel.OFFSET_STEP_MS)   // gen 2 -> +1000 (superseded)
        vm.adjustOffset(LyricsViewModel.OFFSET_STEP_MS)   // gen 3 -> +1500 (latest)
        scheduler.runCurrent()

        assertEquals(listOf(500), sent)
        assertEquals(1_500, vm.ui.value.offsetMs)
        assertTrue(vm.ui.value.savingOffset)
        assertFalse(vm.ui.value.offsetSaveFailed)

        // First PUT fails — superseded, so must not roll back or fail; intermediate +1000 is skipped and +1500 runs next
        firstGate.complete(SongMetaResponse(500, "100", 0))
        scheduler.runCurrent()

        assertEquals(listOf(500, 1_500), sent)
        assertEquals(1_500, vm.ui.value.offsetMs)
        assertTrue(vm.ui.value.savingOffset)
        assertFalse(vm.ui.value.offsetSaveFailed)

        // Latest PUT succeeds
        latestGate.complete(SongMetaResponse(200, "100", 1_500))
        scheduler.runCurrent()

        assertEquals(1_500, vm.ui.value.offsetMs)
        assertFalse(vm.ui.value.savingOffset)
        assertFalse(vm.ui.value.offsetSaveFailed)
    }

    @Test
    fun `rapid adjustOffset keeps savingOffset true when older succeeds first and rolls back to confirmed offset on newer failure`() = runVmTest {
        val firstGate = CompletableDeferred<SongMetaResponse>()
        val secondGate = CompletableDeferred<SongMetaResponse>()
        val sent = mutableListOf<Int>()
        api.putSongMetaHandler = { _, body ->
            sent += body.offsetMs
            when (sent.size) {
                1 -> firstGate.await()
                2 -> secondGate.await()
                else -> error("unexpected putSongMeta call #${sent.size}")
            }
        }
        playTrack("100")

        vm.adjustOffset(LyricsViewModel.OFFSET_STEP_MS)   // gen 1 -> +500
        scheduler.runCurrent()
        vm.adjustOffset(LyricsViewModel.OFFSET_STEP_MS)   // gen 2 -> +1000
        scheduler.runCurrent()
        assertEquals(listOf(500), sent)

        // Older succeeds while newer is queued — savingOffset stays true and +1000 runs next
        firstGate.complete(SongMetaResponse(200, "100", 500))
        scheduler.runCurrent()

        assertEquals(listOf(500, 1_000), sent)
        assertEquals(1_000, vm.ui.value.offsetMs)
        assertTrue(vm.ui.value.savingOffset)
        assertFalse(vm.ui.value.offsetSaveFailed)

        // Newer fails — rolls back to last confirmed (+500), not 0
        secondGate.complete(SongMetaResponse(500, "100", 500))
        scheduler.runCurrent()

        assertEquals(500, vm.ui.value.offsetMs)
        assertFalse(vm.ui.value.savingOffset)
        assertTrue(vm.ui.value.offsetSaveFailed)
    }
}
