package io.github.aimkiray.meowsync.feature.player

import android.app.Application
import androidx.media3.session.MediaController
import io.github.aimkiray.meowsync.core.data.SettingsRepository
import io.github.aimkiray.meowsync.core.data.DownloadEntity
import io.github.aimkiray.meowsync.core.download.DownloadedCoverIndex
import io.github.aimkiray.meowsync.core.lyrics.LyricLine
import io.github.aimkiray.meowsync.core.lyrics.LyricsRepository
import io.github.aimkiray.meowsync.core.model.ExternalLyricResponse
import io.github.aimkiray.meowsync.core.model.LyricCandidate
import io.github.aimkiray.meowsync.core.model.LyricCandidatesResponse
import io.github.aimkiray.meowsync.core.model.LyricManualHitResponse
import io.github.aimkiray.meowsync.core.model.ManualLyricHit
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
import io.github.aimkiray.meowsync.core.playback.PollSample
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
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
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
 *    `playback` 是 `combine(qm.playback, qm.queueState, _poll).stateIn(scope)`，
 *    取消 scope 会把它冻在 IDLE，`_poll` 注位永不传播；
 * 2. `_poll` 是 `PlaybackControllerCore` 的 private 字段（`emitPoll` 唯一
 *    写口）且 android actual 类 final——无法像 commonTest
 *    `TestControllerCore.pumpPoll` 那样以子类暴露，[pumpPoll] 用反射同语义
 *    直写 [PollSample]（`playback` 合流的 positionMs 唯一事实源即 `_poll`
 *    的样本经 `queueState` 属主投影——注位带 `current.queueId` 即 owned
 *    透传；`qm.playback` 镜像的 positionMs 位被合流覆写）；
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
    private lateinit var settings: SettingsRepository
    private lateinit var covers: DownloadedCoverIndex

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
        settings = SettingsRepository(MapDataStore(), MapSharedPreferences())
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
        covers = DownloadedCoverIndex(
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
     * actual final，反射是唯一注位缝）。载体 = [PollSample]（internal 可见）：
     * `ownerQueueId` 带 `current.queueId` 使样本 owned 透传投影判据；
     * bufferedMs 随序号变保证发射异值（data class 等值被 StateFlow 去重）。
     */
    @Suppress("UNCHECKED_CAST")
    private fun pumpPoll(positionMs: Long, ownerQueueId: Long? = qm.queueState.value.current?.queueId) {
        val field = PlaybackControllerCore::class.java.getDeclaredField("_poll")
        field.isAccessible = true
        val poll = field.get(controller) as MutableStateFlow<PollSample>
        poll.value = PollSample(
            positionMs = positionMs,
            bufferedMs = pollSeq++,
            ownerQueueId = ownerQueueId,
        )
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
            assertEquals(180_000L, vm.lyricPositionMs.value.positionMs)   // 闸外正常透传

            playTrack("200")                                    // prevId=100≠200 → 钉0+武装
            assertEquals("200", vm.ui.value.trackId)
            assertEquals(0L, vm.lyricPositionMs.value.positionMs)

            // 窗内陈旧样本（collect 支）被丢弃——position 恒 0
            pumpPoll(180_000)
            scheduler.runCurrent()
            assertEquals(0L, vm.lyricPositionMs.value.positionMs)

            // 窗内 tick 内插支同被闸（advanceTimeBy 泵 3 拍仍 0）
            scheduler.advanceTimeBy(LyricsViewModel.LYRIC_TICK_MS * 3)
            scheduler.runCurrent()
            assertEquals(0L, vm.lyricPositionMs.value.positionMs)
        }

    @Test
    fun `tick interpolation does not advance inside hold window while playing`() =
        runVmTest {
            // isPlaying=true 时 tick 会把陈旧样本向更大外推——闸须连内插一起封
            playTrack("100")
            simulatePlaying()
            pumpPoll(180_000)
            scheduler.runCurrent()
            assertEquals(180_000L, vm.lyricPositionMs.value.positionMs)

            playTrack("200")
            simulatePlaying()                                   // 换曲后镜像仍报在播
            scheduler.runCurrent()
            pumpPoll(180_000)
            scheduler.runCurrent()

            repeat(3) {
                scheduler.advanceTimeBy(LyricsViewModel.LYRIC_TICK_MS)
                scheduler.runCurrent()
                assertEquals(0L, vm.lyricPositionMs.value.positionMs)      // 无内插推进，恒 0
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
            assertEquals(0L, vm.lyricPositionMs.value.positionMs)          // 窗内仍钉 0

            fakeMark += (LyricsViewModel.POSITION_STALE_GUARD_MS + 100).milliseconds
            pumpPoll(3_000)
            scheduler.runCurrent()
            assertEquals(3_000L, vm.lyricPositionMs.value.positionMs)      // 到期兜底放行
        }

    @Test
    fun `gate expires via clock and stale samples pass again`() = runVmTest {
        playTrack("100")
        pumpPoll(180_000)
        scheduler.runCurrent()

        playTrack("200")
        pumpPoll(180_000)
        scheduler.runCurrent()
        assertEquals(0L, vm.lyricPositionMs.value.positionMs)              // 窗内丢弃

        fakeMark += (LyricsViewModel.POSITION_STALE_GUARD_MS + 50).milliseconds
        pumpPoll(12_000)
        scheduler.runCurrent()
        assertEquals(12_000L, vm.lyricPositionMs.value.positionMs)         // 到期透传
    }

    // ── 不武装面：prevId==null / 同曲热重载 ──

    @Test
    fun `cold start first track does not freeze position`() = runVmTest {
        playTrack("100")                                        // prevId==null 不武装
        pumpPoll(180_000)
        scheduler.runCurrent()
        assertEquals(180_000L, vm.lyricPositionMs.value.positionMs)        // 中歌开页位置即透
    }

    @Test
    fun `same-track hot reload does not freeze position`() = runVmTest {
        api.unbindManualLyricHandler = { OkResponse(200) }
        playTrack("100")
        pumpPoll(180_000)
        scheduler.runCurrent()
        assertEquals(180_000L, vm.lyricPositionMs.value.positionMs)

        // bindingEvents 同 id 热重载——load(同 id) 不武装不钉 0（续锚不退化）
        assertTrue(repo.unbindManualLyric(track("100")))
        scheduler.runCurrent()
        assertEquals(180_000L, vm.lyricPositionMs.value.positionMs)

        pumpPoll(150_000)
        scheduler.runCurrent()
        assertEquals(150_000L, vm.lyricPositionMs.value.positionMs)        // 闸未武装照常透传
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
        assertEquals(0L, vm.lyricPositionMs.value.positionMs)

        fakeMark += 450.milliseconds                            // fake+850：过第一窗、未过重武装窗
        pumpPoll(180_000)
        scheduler.runCurrent()
        assertEquals(0L, vm.lyricPositionMs.value.positionMs)              // 重武装窗仍封

        fakeMark += 300.milliseconds                            // fake+1150 > 1100 → 放行
        pumpPoll(42_000)
        scheduler.runCurrent()
        assertEquals(42_000L, vm.lyricPositionMs.value.positionMs)
    }

    // ── R4-01/R4-03 属主戳配对钉：所呈条目身份 ui.queueId 与 lyricPosition 属主戳 ──

    @Test
    fun `same-track different queue entry moves queueId anchor without reload`() = runVmTest {
        // 同曲双份入队：track.id 去重不 load()（词表复用——R4-01 所呈内容不变），
        // queueId 轻量收集器跟进时钟锚到同曲新条目
        val t = track("100")
        qm.playQueue(tracks = listOf(t, t), startIndex = 0, source = src)
        scheduler.runCurrent()
        val qidA = qm.queueState.value.current!!.queueId
        assertEquals("100", vm.ui.value.trackId)
        assertEquals(qidA, vm.ui.value.queueId)

        pumpPoll(180_000)
        scheduler.runCurrent()
        assertEquals(180_000L, vm.lyricPositionMs.value.positionMs)

        // 前进到同曲第二条目（queueId 翻新、track.id 不变）→ 无 load() 不武装闸，
        // ui.trackId 不动、queueId 锚跟新条目；旧属主样本投影归 (0,0)
        player.listener?.onItemTransition(1)
        scheduler.runCurrent()
        val qidB = qm.queueState.value.current!!.queueId
        assertTrue(qidB != qidA)
        assertEquals("100", vm.ui.value.trackId)
        assertEquals(qidB, vm.ui.value.queueId)
        assertEquals(0L, vm.lyricPositionMs.value.positionMs)
        assertEquals(qidB, vm.lyricPositionMs.value.ownerQueueId)
    }

    @Test
    fun `stale A-stamped sample under current B publishes zero then B sample recovers`() =
        runVmTest {
            playTrack("100")
            val qidA = qm.queueState.value.current!!.queueId
            pumpPoll(180_000)
            scheduler.runCurrent()
            assertEquals(180_000L, vm.lyricPositionMs.value.positionMs)

            playTrack("200")
            val qidB = qm.queueState.value.current!!.queueId
            assertEquals(qidB, vm.ui.value.queueId)             // load() 携条目原子翻
            // 钉的是属主戳配对——先把 700ms 接收闸推过期，否则窗内两写口
            // 一律丢弃会遮蔽 0 的真实成因（闸不区分属主戳）
            fakeMark += (LyricsViewModel.POSITION_STALE_GUARD_MS + 100).milliseconds

            // 错序注入：current=B 而样本戳 A 且位置>0（R4-03 消费端回归钉）——
            // 投影判 misowned → playback (0,0) 帧；词位发布 0 且属主戳=B
            //（非 A/null——SyncedLyrics 配对 ui.queueId=B 放行该帧，显值 0）
            pumpPoll(180_000, ownerQueueId = qidA)
            scheduler.runCurrent()
            assertEquals(0L, vm.lyricPositionMs.value.positionMs)
            assertEquals(qidB, vm.lyricPositionMs.value.ownerQueueId)

            // B 属主非零样本 → 戳配对 owned → 透传恢复
            pumpPoll(42_000, ownerQueueId = qidB)
            scheduler.runCurrent()
            assertEquals(42_000L, vm.lyricPositionMs.value.positionMs)
            assertEquals(qidB, vm.lyricPositionMs.value.ownerQueueId)
        }

    // ── R5-03 消费端真决策钉（playbackSource 缝直驱错序帧）──

    @Test
    fun `misordered A-stamped playback frame under current B publishes zero then recovers`() =
        runVmTest {
            // 换一只经 playbackSource 缝注入的 VM——合流投影已被属主判据
            // 收编，「current=B 而帧戳 A」的错序形态生产不可达，只能经缝
            // 直驱 progressOwnerOk 末道比对真决策（纯投影注位已被判据
            // 改写为 (B,0)，钉不到消费端闸）
            closeViewModelScope()
            val playbackFlow = MutableStateFlow(PlaybackUiState.IDLE)
            vm = LyricsViewModel(
                controller = controller,
                lyrics = repo,
                serverUrlStore = FakeServerUrlStore(base),
                settings = settings,
                appScope = scope,
                localCovers = covers,
                markNow = { fakeMark },
                playbackSource = playbackFlow,
            )
            playTrack("A")
            val qidA = qm.queueState.value.current!!.queueId
            playTrack("B")
            val qidB = qm.queueState.value.current!!.queueId
            assertEquals(qidB, vm.ui.value.queueId)
            // 钉的是末道戳比对——先把 700ms 接收闸推过期，否则窗内
            // 两写口一律丢弃会遮蔽 0 的真实成因
            fakeMark += (LyricsViewModel.POSITION_STALE_GUARD_MS + 100).milliseconds

            // 错序帧：current=B 而 playback 帧戳 A 且 positionMs>0 →
            // progressOwnerOk 判 false → 词位发布 0，属主戳 A 原样透传
            //（SyncedLyrics 终配对与 ui.queueId=B 再比——本写口不判第二道）
            playbackFlow.value =
                PlaybackUiState(positionMs = 180_000, progressOwnerQueueId = qidA)
            scheduler.runCurrent()
            assertEquals(LyricPosition(0L, qidA), vm.lyricPositionMs.value)

            // R6-05：延一拍 LYRIC_TICK_MS——A 戳帧仍滞留时 tick 写口
            //（`!progressOwnerOk(p) -> 0L`）同拒；删该校验则 tick 会把
            // 滞留帧的 180000 原样外推发布 → 本断言即红
            scheduler.advanceTimeBy(LyricsViewModel.LYRIC_TICK_MS)
            scheduler.runCurrent()
            assertEquals(LyricPosition(0L, qidA), vm.lyricPositionMs.value)

            // B 戳非零帧 → 戳配对透传恢复
            playbackFlow.value =
                PlaybackUiState(positionMs = 42_000, progressOwnerQueueId = qidB)
            scheduler.runCurrent()
            assertEquals(LyricPosition(42_000L, qidB), vm.lyricPositionMs.value)
        }

    // ── R5-01 调度钉：捕 B 而 current 已 C，load 不得发 (B.trackId, C.queueId) ──

    @Test
    fun `load publishes captured item pair never mismatched trackId-queueId`() = runVmTest {
        // A/B/C 取词全挂起（manualLyric 是 fetch 链顶 suspend 读口——
        // awaitCancellation 令每曲 fetch 永悬，等 collectLatest 取消放行）
        api.manualLyricHandler = { awaitCancellation() }
        val frames = mutableListOf<Pair<String?, Long?>>()
        val collector = launch { vm.ui.collect { frames += it.trackId to it.queueId } }

        qm.playQueue(
            tracks = listOf(track("A"), track("B"), track("C")),
            startIndex = 0,
            source = src,
        )
        scheduler.runCurrent()
        val qids = qm.queueState.value.items.associate { it.track.id to it.queueId }
        assertEquals("A", vm.ui.value.trackId)

        // B 发射入队 → collector 处理 B 需先取消-join A 的 load；抢位 job
        // 在 join 排期间把 current 翻 C——「捕 B 时 current 已 C」的 R5-01
        // 竞态窗由此打开（FIFO：collector 先于抢位 job 入调度列，load(B)
        // 在 C 就位后发布——旧实现回读活 queue 即发 (B, C) 混配帧）
        player.listener?.onItemTransition(1)
        launch { player.listener?.onItemTransition(2) }
        scheduler.runCurrent()

        assertEquals("C", vm.ui.value.trackId)                       // 终态 C 已呈
        // 配对钉：所发布帧 trackId↔queueId 恒同源——「捕条目」实现下
        // load(B) 发 (B,qidB)；回读活 queue 的旧实现会发 (B,qidC)
        frames.filter { it.first != null }.forEach { (trackId, queueId) ->
            assertEquals(qids[trackId], queueId)
        }
        // B 帧确曾发布（loading 帧先行——断言非空转）
        assertTrue(frames.any { it.first == "B" })
        collector.cancel()
    }

    // ── R6-01 同曲 B(id2)→B(id3) 取消-join 序：发布锚须择优最新活条目 ──

    @Test
    fun `same-track entry flip during cancel-join publishes latest live entry anchor`() =
        runVmTest {
            // A/B 取词全挂起——collector 处理 (B,id2) 须先取消-join A 的 load，
            // R6-01 竞态窗开在 join 排期
            api.manualLyricHandler = { awaitCancellation() }
            playTrack("A")                                        // ui=A，A fetch 挂起
            val qidA = qm.queueState.value.current!!.queueId
            assertEquals("A", vm.ui.value.trackId)
            assertEquals(qidA, vm.ui.value.queueId)

            // (B,id2) 同步落 store——collector 入调度列；抢位 job 紧接其后
            //（异 source 绕 playQueue 同队重选守卫 → 整列重建 mint 新
            // queueId = (B,id3)）：collector resume 先跑——收 (B,id2)、
            // 取消 A 的 load 并 join；join 排期间抢位 job 把 current 翻
            // (B,id3)。轻量收集器消费 id3 时 `_ui.trackId` 尚为 A → 不写；
            // track.id 去重又让 (B,id3) 不再进 load——旧实现 load(B,id2)
            // 发布 (B,id2)，锚永滞 id2；本实现发布期择优活条目 (B,id3)
            val src2 = QueueSource(QueueItemSourceType.PLAYLIST, "pl-2", "另一歌单")
            qm.playQueue(listOf(track("B")), startIndex = 0, source = src)
            val qidB1 = qm.queueState.value.current!!.queueId     // (B,id2)
            launch { qm.playQueue(listOf(track("B")), startIndex = 0, source = src2) }
            scheduler.runCurrent()
            val qidB2 = qm.queueState.value.current!!.queueId     // (B,id3)
            assertTrue(qidB2 != qidB1)
            assertTrue(qidB2 != qidA)

            // 终帧 (B,id3)：所呈条目锚=最新活条目（footer/高亮同锚 id3），
            // 复位帧属主戳同取活条目（非捕条目 id2）
            assertEquals("B", vm.ui.value.trackId)
            assertEquals(qidB2, vm.ui.value.queueId)
            assertEquals(LyricPosition(0L, qidB2), vm.lyricPositionMs.value)
        }

    // ── R6-02 残行回调携旧条目戳：VM 命令面 fail-closed 三形 ──

    @Test
    fun `seekToLine rejects stale-frame owner stamp and null owner fails closed`() =
        runVmTest {
            playTrack("A")
            val qidA = qm.queueState.value.current!!.queueId
            playTrack("B")
            val qidB = qm.queueState.value.current!!.queueId
            assertTrue(qidB != qidA)
            assertEquals(qidB, vm.ui.value.queueId)
            player.positionMs = 1_000L                            // 基线位

            val line = LyricLine(timeMs = 60_000, text = "x")
            // 残帧回调：ui 已翻 B 而旧组合帧 lambda 仍携 A 戳+A 偏移——
            // QM 锁内变异点校验（current.queueId=B≠A）整条丢弃，位不动
            vm.seekToLine(line, ownerQueueId = qidA, offsetMs = 0)
            scheduler.runCurrent()
            assertEquals(1_000L, player.positionMs)
            // _ui 清空间隙的 null 属主 → fail-closed 同拒（不得绕过
            // expectedQueueId 校验走无约束旧语义）
            vm.seekToLine(line, ownerQueueId = null, offsetMs = 0)
            scheduler.runCurrent()
            assertEquals(1_000L, player.positionMs)
            // 现属主 B 戳 → 生效（line.timeMs - offsetMs）
            vm.seekToLine(line, ownerQueueId = qidB, offsetMs = 0)
            scheduler.runCurrent()
            assertEquals(60_000L, player.positionMs)
        }

    // ── R7-01 wiring 钉：lyricLineClick(uiState) 闭包持组合期快照实例 ──

    @Test
    fun `lyricLineClick handler captured for A frame keeps A owner stamp under current B`() =
        runVmTest {
            playTrack("A")
            val qidA = qm.queueState.value.current!!.queueId
            // A 组合帧快照（offset 取异值——offset 同 0 则携 A 与携 B 的
            // 提交目标不可区分，钉不住「读活态」回退）
            val uiA = LyricsViewModel.LyricsUiState(
                trackId = "A",
                queueId = qidA,
                offsetMs = 500,
            )
            val handler = vm.lyricLineClick(uiA)

            // R8-01 偏移钉（先于切歌）：同一 retained handler 在 A 仍 current
            // 时invoke须携所捕 offset 提交 (60_000-500, qidA) → 寻到 59_500。
            // 前置钉：活帧 offset 须与所捕 500 相异，否则「queueId 用快照、
            // offset 回读活 _ui」的单字段变异在 A 在播时提交同值目标 59_500
            // → 钉不住（变异版此处提交 60_000-0=60_000，下断言即红）
            assertTrue(uiA.offsetMs != vm.ui.value.offsetMs)
            handler(LyricLine(timeMs = 60_000, text = "x"))
            scheduler.runCurrent()
            assertEquals(59_500L, player.positionMs)

            playTrack("B")
            val qidB = qm.queueState.value.current!!.queueId
            assertTrue(qidB != qidA)
            assertEquals(qidB, vm.ui.value.queueId)
            player.positionMs = 1_000L                              // B 基线位
            val opsBefore = player.ops.size

            // 残行回调：handler 闭包持 uiA 实例——提交 (60_000-500, qidA)，
            // QM 变异点校验 current=B≠A 整条丢弃。实现若回读活 _ui/活
            // Compose 态 → 携 B 戳+offset 0 过校验把 B 寻到 60_000 → 即红
            handler(LyricLine(timeMs = 60_000, text = "x"))
            scheduler.runCurrent()
            assertEquals(1_000L, player.positionMs)
            assertTrue(
                player.ops.drop(opsBefore).none { it.startsWith("seekToPosition") },
            )

            // 对照：现属主 B 帧 handler 同 line 生效——B offset=0 → 60_000
            //（异于 A 帧的 59_500 与基线 1_000，双向区分提交目标）
            vm.lyricLineClick(vm.ui.value)(LyricLine(timeMs = 60_000, text = "x"))
            scheduler.runCurrent()
            assertEquals(60_000L, player.positionMs)
        }

    // ── SF-1 钉：残留 Ready(A) 的 pick/unbind 写口锚属主 trackId，不绑 live current ──

    @Test
    fun `residual ready pick posts owner trackId not live current`() = runVmTest {
        var postedId: String? = null
        api.lyricCandidatesHandler = { _, _, _, _ ->
            LyricCandidatesResponse(
                200,
                listOf(LyricCandidate(extId = "lrclib_1", source = "lrclib")),
            )
        }
        api.bindManualLyricHandler = { body ->
            postedId = body.id
            LyricManualHitResponse(200)
        }
        playTrack("A")
        vm.openPicker()
        scheduler.runCurrent()
        val ready = vm.candidateState.value as LyricsViewModel.LyricPickerState.Ready
        assertEquals("A", ready.trackId)

        // current 翻 B：queueState 直写同步生效，viewModelScope 的换曲清态
        //（collectLatest→Closed）未排期——Ready(A) 残挂即生产残留窗形态；
        // 此刻发写须锚属主 A——live-read 实现此处取到 B
        qm.playQueue(tracks = listOf(track("B")), startIndex = 0, source = src)
        assertEquals("B", vm.queueState.value.current?.track?.id)
        assertTrue(vm.candidateState.value is LyricsViewModel.LyricPickerState.Ready)

        vm.pick(ready.candidates.first())
        scheduler.runCurrent()

        assertEquals("A", postedId)
        assertTrue(api.calls.any { it == "bindManualLyric(A,lrclib_1)" })
        assertTrue(api.calls.none { it.startsWith("bindManualLyric(B") })
    }

    @Test
    fun `residual ready unbind deletes owner trackId not live current`() = runVmTest {
        var deletedId: String? = null
        api.lyricCandidatesHandler = { _, _, _, _ ->
            LyricCandidatesResponse(
                200,
                listOf(LyricCandidate(extId = "lrclib_1", source = "lrclib")),
            )
        }
        api.manualLyricHandler = {
            LyricManualHitResponse(
                200,
                hit = ManualLyricHit(lrc = "[00:01.00]词", source = "ytm", extId = "ytm_x"),
            )
        }
        api.unbindManualLyricHandler = { id ->
            deletedId = id
            OkResponse(200)
        }
        playTrack("A")
        vm.openPicker()
        scheduler.runCurrent()
        assertEquals(
            "A",
            (vm.candidateState.value as LyricsViewModel.LyricPickerState.Ready).trackId,
        )

        // 同上：current=B 而 Ready(A) 残挂的窗内解绑须摘 A 不摘 B
        qm.playQueue(tracks = listOf(track("B")), startIndex = 0, source = src)
        assertEquals("B", vm.queueState.value.current?.track?.id)
        assertTrue(vm.candidateState.value is LyricsViewModel.LyricPickerState.Ready)

        vm.unbind()
        scheduler.runCurrent()

        assertEquals("A", deletedId)
        assertTrue(api.calls.any { it == "unbindManualLyric(A)" })
        assertTrue(api.calls.none { it.startsWith("unbindManualLyric(B") })
    }
}
