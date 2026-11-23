package io.github.aimkiray.meowsync.feature.player

import android.app.Application
import androidx.media3.session.MediaController
import io.github.aimkiray.meowsync.core.data.SettingsRepository
import io.github.aimkiray.meowsync.core.data.DownloadEntity
import io.github.aimkiray.meowsync.core.download.DownloadedCoverIndex
import io.github.aimkiray.meowsync.core.lyrics.LyricsRepository
import io.github.aimkiray.meowsync.core.model.ExternalLyricResponse
import io.github.aimkiray.meowsync.core.model.OkResponse
import io.github.aimkiray.meowsync.core.model.Track
import io.github.aimkiray.meowsync.core.network.ApiException
import io.github.aimkiray.meowsync.core.network.MusicRepository
import io.github.aimkiray.meowsync.core.playback.FakeConnectivityObserver
import io.github.aimkiray.meowsync.core.playback.FakeLocalFileLocator
import io.github.aimkiray.meowsync.core.playback.FakeMeowSyncApi
import io.github.aimkiray.meowsync.core.playback.FakeQueuePlayer
import io.github.aimkiray.meowsync.core.playback.FakeQueueSnapshotDao
import io.github.aimkiray.meowsync.core.playback.FakeServerUrlStore
import io.github.aimkiray.meowsync.core.playback.PlaybackController
import io.github.aimkiray.meowsync.core.playback.PlaybackControllerCore
import io.github.aimkiray.meowsync.core.playback.PlaybackUiState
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
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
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
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * 切歌位置锚定（`LyricsViewModel` 陈旧样本接收闸）回归——候选 B spec §(a) 钉测。
 *
 * 装配三处与 `LyricsViewModelPickerTest` 不同，均因「`playback.positionMs` 注值」：
 * 1. controller scope 用**活** `scope`（非 Picker 的已取消独占 scope）——
 *    `playback` 是 `combine(qm.playback, _poll).stateIn(scope)`，取消 scope
 *    会把它冻在 IDLE，`_poll` 注位永不传播；
 * 2. `_poll` 是 `PlaybackControllerCore` 的 private 字段（`emitPoll` 唯一
 *    写口）且 android actual 类 final——无法像 commonTest
 *    `TestControllerCore.pumpPoll` 那样以子类暴露，[pumpPoll] 用反射同语义
 *    直写（`playback` 合流的 positionMs 唯一事实源即 `_poll`；
 *    `qm.playback` 镜像的 positionMs 位被合流覆写）；
 * 3. VM 注入 [fakeMark] 假钟——闸窗 `POSITION_STALE_GUARD_MS` 走
 *    `TimeSource.Monotonic` **真实**单调钟，与虚拟 scheduler 无关；测试推
 *    `fakeMark` 即确定性钉「到期放行/窗内重武装」，免 Thread.sleep。
 *
 * 泵纪律同 Picker 注：`runVmTest`（finally 先杀 viewModelScope 的 120ms
 * tick 常驻环——`advanceUntilIdle`/runTest 收尾排空永不收敛）+ `runCurrent`。
 * 另：活 `scope` 上还有 controller 的退避重连 delay 环（同为常驻 delay 环），
 * finally 里一并 `scope.cancel()`，否则 runTest 收尾排空同坑（OOM 实证）。
 * `queueState.current` 经 `qm.playQueue` 直驱（已挂 `FakeQueuePlayer`）。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26])
@OptIn(ExperimentalCoroutinesApi::class)
class LyricsViewModelTrackSwitchTest {

    private val base = "http://test.local/".toHttpUrl()
    private val src = QueueSource(QueueItemSourceType.PLAYLIST, "pl1", "测试单")

    private lateinit var scheduler: TestCoroutineScheduler
    private lateinit var scope: CoroutineScope
    private lateinit var api: FakeMeowSyncApi
    private lateinit var qm: QueueManager
    private lateinit var player: FakeQueuePlayer
    private lateinit var repo: LyricsRepository
    private lateinit var controller: PlaybackController
    private lateinit var vm: LyricsViewModel

    /** VM 闸钟假源——`markNow()` 注入口回此 var，测试按值前移即推窗 */
    private var fakeMark = TimeSource.Monotonic.markNow()

    /** `_poll` 每次写换 bufferedMs 序号——同值 copy 被 StateFlow 去重吞掉，注位须保异 */
    private var pollSeq = 0L

    private fun track(id: String) = Track(id = id, name = "歌$id", dt = 240_000)

    @Before
    fun setUp() {
        scheduler = TestCoroutineScheduler()
        Dispatchers.setMain(StandardTestDispatcher(scheduler))
        scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(scheduler))
        api = FakeMeowSyncApi()
        api.externalLyricHandler = { _, _, _, _ -> ExternalLyricResponse(404) }
        api.manualLyricHandler = { throw ApiException(404, "no bind", 404) }
        val settings = SettingsRepository(MapDataStore(), MapSharedPreferences())
        val registry = TrackRegistry()
        val connectivity = FakeConnectivityObserver()
        qm = QueueManager(FakeQueueSnapshotDao(), JsonUtil.json, registry, settings, scope)
        player = FakeQueuePlayer()
        qm.attachPlayer(player)
        repo = LyricsRepository(
            api, MusicRepository(api, JsonUtil.json), FakeLocalFileLocator(), JsonUtil.json,
        )
        val app: Application = RuntimeEnvironment.getApplication()
        controller = PlaybackController(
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
            // 活 scope：playback 合流须真跑（combine→stateIn）；init 重连环
            // 每趟落 futureFactory 即败 future + 退避 delay——无害常驻，不起真 service
            scope = scope,
        )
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
            markNow = { fakeMark },
        )
    }

    @After
    fun tearDown() {
        closeViewModelScope()
        scope.cancel()
        Dispatchers.resetMain()
    }

    private fun closeViewModelScope() {
        vm.getCloseable<AutoCloseable>(
            "androidx.lifecycle.viewmodel.internal.ViewModelCoroutineScope.JOB_KEY",
        )?.close()
    }

    /**
     * runTest 包装：finally 在收尾排空**之前**杀两个常驻 delay 环宿主——
     * viewModelScope 的 120ms tick 环 + `scope` 上 controller 的退避重连环。
     * 任一存活 runTest 收尾排空（drain）都永不收敛，实测把 test worker 烧到 OOM。
     * `scope` 每测例 setUp 重建，finally 取消不外泄。
     */
    private fun runVmTest(testBody: suspend TestScope.() -> Unit) = runTest(scheduler) {
        try {
            testBody()
        } finally {
            closeViewModelScope()
            scope.cancel()
        }
    }

    /** 建队驱动 queueState.current + collectLatest→load 落屏 */
    private suspend fun playTrack(t: Track) {
        qm.playQueue(tracks = listOf(t), startIndex = 0, source = src)
        scheduler.runCurrent()
    }

    private suspend fun playTrack(id: String) = playTrack(track(id))

    /**
     * 经 `_poll` 心跳往 `playback` 合流注 `positionMs`（commonTest
     * `TestControllerCore.pumpPoll` 同语义——`_poll` private、android
     * actual final，反射是唯一注位缝）。bufferedMs 随序号变保证发射异值。
     */
    @Suppress("UNCHECKED_CAST")
    private fun pumpPoll(positionMs: Long) {
        val field = PlaybackControllerCore::class.java.getDeclaredField("_poll")
        field.isAccessible = true
        val poll = field.get(controller) as MutableStateFlow<PlaybackUiState>
        poll.value = poll.value.copy(positionMs = positionMs, bufferedMs = pollSeq++)
    }

    /** 把 `isPlaying=true` 顶进 `qm.playback` 事件镜像（tick 内插分支前置） */
    private fun simulatePlaying() {
        player.isPlaying = true
        player.listener?.onStateChanged()
    }

    // ── 闸内丢弃（陈旧样本/内插均不得推进）──

    @Test
    fun `track switch pins position zero and drops stale samples inside hold window`() =
        runVmTest {
            playTrack("100")
            pumpPoll(180_000)
            scheduler.runCurrent()
            assertEquals(180_000L, vm.lyricPositionMs.value)   // 闸外正常透传

            playTrack("200")                                    // prevId=100≠200 → 钉0+武装
            assertEquals("200", vm.ui.value.trackId)
            assertEquals(0L, vm.lyricPositionMs.value)

            // 窗内陈旧样本（collect 支）被丢弃——position 恒 0
            pumpPoll(180_000)
            scheduler.runCurrent()
            assertEquals(0L, vm.lyricPositionMs.value)

            // 窗内 tick 内插支同被闸（advanceTimeBy 泵 3 拍仍 0）
            scheduler.advanceTimeBy(LyricsViewModel.LYRIC_TICK_MS * 3)
            scheduler.runCurrent()
            assertEquals(0L, vm.lyricPositionMs.value)
        }

    @Test
    fun `tick interpolation does not advance inside hold window while playing`() =
        runVmTest {
            // isPlaying=true 时 tick 会把陈旧样本向更大外推——闸须连内插一起封
            playTrack("100")
            simulatePlaying()
            pumpPoll(180_000)
            scheduler.runCurrent()
            assertEquals(180_000L, vm.lyricPositionMs.value)

            playTrack("200")
            simulatePlaying()                                   // 换曲后镜像仍报在播
            scheduler.runCurrent()
            pumpPoll(180_000)
            scheduler.runCurrent()

            repeat(3) {
                scheduler.advanceTimeBy(LyricsViewModel.LYRIC_TICK_MS)
                scheduler.runCurrent()
                assertEquals(0L, vm.lyricPositionMs.value)      // 无内插推进，恒 0
            }
        }

    // ── 窗内「复位样本」不放行 / 到期兜底放行 ──

    @Test
    fun `in-window reset sample stays pinned and first post-expiry sample passes`() =
        runVmTest {
            // 实现语义 = 纯时间窗（spec 无「样本<floor 即新时间线」早放支）：
            // 窗内即便 ~0 复位样本也不写（落值同为 0），到期后首个样本透传
            playTrack("100")
            pumpPoll(180_000)
            scheduler.runCurrent()

            playTrack("200")
            pumpPoll(0)
            scheduler.runCurrent()
            assertEquals(0L, vm.lyricPositionMs.value)          // 窗内仍钉 0

            fakeMark += (LyricsViewModel.POSITION_STALE_GUARD_MS + 100).milliseconds
            pumpPoll(3_000)
            scheduler.runCurrent()
            assertEquals(3_000L, vm.lyricPositionMs.value)      // 到期兜底放行
        }

    @Test
    fun `gate expires via clock and stale samples pass again`() = runVmTest {
        playTrack("100")
        pumpPoll(180_000)
        scheduler.runCurrent()

        playTrack("200")
        pumpPoll(180_000)
        scheduler.runCurrent()
        assertEquals(0L, vm.lyricPositionMs.value)              // 窗内丢弃

        fakeMark += (LyricsViewModel.POSITION_STALE_GUARD_MS + 50).milliseconds
        pumpPoll(12_000)
        scheduler.runCurrent()
        assertEquals(12_000L, vm.lyricPositionMs.value)         // 到期透传
    }

    // ── 不武装面：prevId==null / 同曲热重载 ──

    @Test
    fun `cold start first track does not freeze position`() = runVmTest {
        playTrack("100")                                        // prevId==null 不武装
        pumpPoll(180_000)
        scheduler.runCurrent()
        assertEquals(180_000L, vm.lyricPositionMs.value)        // 中歌开页位置即透
    }

    @Test
    fun `same-track hot reload does not freeze position`() = runVmTest {
        api.unbindManualLyricHandler = { OkResponse(200) }
        playTrack("100")
        pumpPoll(180_000)
        scheduler.runCurrent()
        assertEquals(180_000L, vm.lyricPositionMs.value)

        // bindingEvents 同 id 热重载——load(同 id) 不武装不钉 0（续锚不退化）
        assertTrue(repo.unbindManualLyric(track("100")))
        scheduler.runCurrent()
        assertEquals(180_000L, vm.lyricPositionMs.value)

        pumpPoll(150_000)
        scheduler.runCurrent()
        assertEquals(150_000L, vm.lyricPositionMs.value)        // 闸未武装照常透传
    }

    // ── 窗内再切歌重武装 ──

    @Test
    fun `second switch inside window re-arms gate`() = runVmTest {
        playTrack("100")
        pumpPoll(180_000)
        scheduler.runCurrent()

        playTrack("200")                                        // 第一窗 armed@fake+700
        fakeMark += 400.milliseconds
        playTrack("300")                                        // 窗内再切 → 重武装至 fake+1100

        pumpPoll(180_000)
        scheduler.runCurrent()
        assertEquals(0L, vm.lyricPositionMs.value)

        fakeMark += 450.milliseconds                            // fake+850：过第一窗、未过重武装窗
        pumpPoll(180_000)
        scheduler.runCurrent()
        assertEquals(0L, vm.lyricPositionMs.value)              // 重武装窗仍封

        fakeMark += 300.milliseconds                            // fake+1150 > 1100 → 放行
        pumpPoll(42_000)
        scheduler.runCurrent()
        assertEquals(42_000L, vm.lyricPositionMs.value)
    }
}
