package io.github.aimkiray.meowsync.feature.player

import android.app.Application
import androidx.media3.session.MediaController
import io.github.aimkiray.meowsync.core.model.Artist
import io.github.aimkiray.meowsync.core.model.OkResponse
import io.github.aimkiray.meowsync.core.model.Track
import io.github.aimkiray.meowsync.core.model.UnlockCandidate
import io.github.aimkiray.meowsync.core.model.UnlockCandidatesResponse
import io.github.aimkiray.meowsync.core.model.UnlockManualHit
import io.github.aimkiray.meowsync.core.model.UnlockManualHitResponse
import io.github.aimkiray.meowsync.core.model.UnlockManualPickBody
import io.github.aimkiray.meowsync.core.model.UnlockResolveMediaResponse
import io.github.aimkiray.meowsync.core.model.UnlockSourceError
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
import io.github.aimkiray.meowsync.core.unlock.UnlockRepository
import io.github.aimkiray.meowsync.core.util.JsonUtil
import io.github.aimkiray.meowsync.feature.fakeSettingsRepository
import com.google.common.util.concurrent.Futures
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * 换源面板 `SourcePickerViewModel` 回归（unlock-manual.js UI 层——Robolectric
 * 装配法逐字对齐 `LyricsViewModelPickerTest`：`PlaybackController` 惰性
 * MediaController 需真 Context、controller 常驻环挂已取消 scope 不起跑、
 * `runVmTest` 在 runTest 收尾排空**之前**杀 viewModelScope、泵一律
 * `runCurrent()`）。
 *
 * 与词选测试的语义差（刻意）：picker 绑 `track0` 开屏曲快照——换曲不清态
 *（词选的「track change clears picker」用例在此是反例断言 Ready 保持）；
 * 写成功重物化断言面 = `resolver.cacheEntryAgeMs`（invalidate 逐出正缓存）+
 * `FakeQueuePlayer.ops` 的 `refreshItem(idx)`（正播同曲才落——非正播同曲
 * 由 QueueManager 闸 no-op）。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26])
@OptIn(ExperimentalCoroutinesApi::class)
class SourcePickerViewModelTest {

    private val base = "http://test.local/".toHttpUrl()
    private val src = QueueSource(QueueItemSourceType.PLAYLIST, "pl1", "测试单")

    private lateinit var scheduler: TestCoroutineScheduler
    private lateinit var scope: CoroutineScope
    private lateinit var api: FakeMeowSyncApi
    private lateinit var qm: QueueManager
    private lateinit var player: FakeQueuePlayer
    private lateinit var resolver: StreamUrlResolver
    private lateinit var repo: UnlockRepository
    private lateinit var vm: SourcePickerViewModel

    private val candYt = UnlockCandidate(
        source = "youtube", mediaId = "dQw4w9WgXcQ", title = "原版 MV",
        owner = "Official", durationSec = 250.0, cover = "https://i.ytimg.com/vi/x/hq.jpg",
    )
    private val candBv = UnlockCandidate(
        source = "bilibili", mediaId = "BV1xx411c7mD", title = "投稿版",
        owner = "UP主", durationSec = 241.0,
    )
    private val candNoDur = UnlockCandidate(
        source = "bilibili", mediaId = "BV1yy411c7nE", title = "无时长",
    )

    private fun track(id: String) = Track(id = id, name = "歌$id", dt = 240_000)

    @Before
    fun setUp() {
        scheduler = TestCoroutineScheduler()
        Dispatchers.setMain(StandardTestDispatcher(scheduler))
        scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(scheduler))
        api = FakeMeowSyncApi()
        // 默认安全态：绑定读口 error 归 null（「没绑过」常态），候选/写口未配置即炸
        api.manualUnlockHandler = { throw ApiException(404, "no bind", 404) }
        val settings = fakeSettingsRepository()
        val registry = TrackRegistry()
        val connectivity = FakeConnectivityObserver()
        qm = QueueManager(FakeQueueSnapshotDao(), JsonUtil.json, registry, settings, scope)
        player = FakeQueuePlayer()
        qm.attachPlayer(player)
        repo = UnlockRepository(api, JsonUtil.json)
        val music = MusicRepository(api, JsonUtil.json)
        resolver = StreamUrlResolver(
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
            // 独占 scope 让该环不起跑（LyricsViewModelPickerTest 原注照搬）
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
                .also { it.cancel() },
        )
        controller.futureFactory = {
            Futures.immediateFailedFuture<MediaController>(RuntimeException("test-no-service"))
        }
        vm = SourcePickerViewModel(
            unlock = repo,
            resolver = resolver,
            controller = controller,
            serverUrlStore = FakeServerUrlStore(base),
            api = api,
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

    /** runTest 包装：finally 在收尾排空**之前**杀 viewModelScope（防常驻环卡 drain） */
    private fun runVmTest(testBody: suspend TestScope.() -> Unit) = runTest(scheduler) {
        try {
            testBody()
        } finally {
            closeViewModelScope()
        }
    }

    private suspend fun playTrack(t: Track) {
        qm.playQueue(tracks = listOf(t), startIndex = 0, source = src)
        scheduler.runCurrent()
    }

    private fun readyOf() =
        vm.pickerState.value as SourcePickerViewModel.SourcePickerState.Ready

    private fun unlockCandidateCalls() = api.calls.filter { it.startsWith("unlockCandidates") }

    // ── 出场闸 ──

    @Test
    fun `openPicker non-manual id stays closed with no calls`() = runVmTest {
        // D5 闸换口 isUnlockManualTrackId：file_/mix_/ext_/21 位数值同服务端拒收
        vm.openPicker(Track(id = "file_abc12345", name = "上传曲"))
        vm.openPicker(Track(id = "mix_9", name = "壳"))
        vm.openPicker(Track(id = "ext_x", name = "词源命名空间"))
        vm.openPicker(Track(id = "123456789012345678901", name = "21位"))   // >20 位不过闸
        vm.openPicker(Track(id = "yt_tooshort01", name = "yt 非 11 位"))    // {11} 严卡
        scheduler.runCurrent()
        assertEquals(SourcePickerViewModel.SourcePickerState.Closed, vm.pickerState.value)
        assertTrue(api.calls.isEmpty())
    }

    @Test
    fun `openPicker accepts numeric and qq-bv-yt prefixed ids`() = runVmTest {
        // D5：qq_/bv_/yt_ 自有源曲服务端同集收单（manualStreamOverride 消费）——
        // 出场闸换 isUnlockManualTrackId 后前缀形同放行
        api.unlockCandidatesHandler = { _, kw ->
            UnlockCandidatesResponse(200, keyword = kw, candidates = emptyList())
        }
        for (id in listOf("bv_BV1xx411c7mD", "yt_dQw4w9WgXcQ", "qq_0022a1Xb3f4g5h", "100")) {
            vm.openPicker(track(id))
            scheduler.runCurrent()
            assertTrue(
                "$id 应开面板",
                vm.pickerState.value is SourcePickerViewModel.SourcePickerState.Ready,
            )
            vm.dismiss()
        }
    }

    // ── openPicker 装载流 ──

    @Test
    fun `openPicker loads candidates and binding concurrently`() = runVmTest {
        val gate = CompletableDeferred<Unit>()
        api.unlockCandidatesHandler = { id, kw ->
            assertEquals("100", id)
            gate.await()                       // 候选腿挂住——绑定腿须仍能并发落地
            UnlockCandidatesResponse(200, keyword = kw, candidates = listOf(candBv, candYt))
        }
        api.manualUnlockHandler = {
            UnlockManualHitResponse(
                200,
                hit = UnlockManualHit(source = "youtube", mediaId = "dQw4w9WgXcQ"),
            )
        }
        val t = track("100")
        vm.openPicker(t)
        assertEquals(SourcePickerViewModel.SourcePickerState.Loading, vm.pickerState.value)
        scheduler.runCurrent()
        // 候选腿仍在 gate 上挂着时绑定腿已发出——coroutineScope 双 async 并发证据
        assertTrue(api.calls.any { it == "manualUnlock(100)" })
        gate.complete(Unit)
        scheduler.runCurrent()

        val st = readyOf()
        assertEquals("100", st.trackId)
        assertEquals("歌100", st.trackName)
        assertEquals(240_000, st.trackDurationMs)
        // 时长贴近排序：|241-240|=1 居前、|250-240|=10 居后
        assertEquals(listOf("BV1xx411c7mD", "dQw4w9WgXcQ"), st.candidates.map { it.mediaId })
        assertEquals("dQw4w9WgXcQ", st.bound?.mediaId)
        assertFalse(st.busy)
        assertFalse(st.refreshing)
        assertFalse(st.manualFeed)
        assertNull(st.loadFailed)
    }

    @Test
    fun `openPicker derives canonical keyword and re-anchors on server echo`() = runVmTest {
        val t = Track(
            id = "100", name = "曲名", dt = 240_000,
            ar = listOf(Artist(name = "甲"), Artist(name = "乙")),
        )
        api.unlockCandidatesHandler = { _, kw ->
            // 首载恒显式传派生词：name - artists.join(' / ')
            assertEquals("曲名 - 甲 / 乙", kw)
            UnlockCandidatesResponse(200, keyword = "服务端回显词", candidates = emptyList())
        }
        vm.openPicker(t)
        scheduler.runCurrent()
        assertTrue(unlockCandidateCalls().any { it == "unlockCandidates(100,曲名 - 甲 / 乙)" })

        val st = readyOf()
        // 服务端回显实际用掉的词回灌默认锚与 keyword（manualFeed=false 口径）；
        // query 保本地派生词不回写（web query 只在 mount/restore 时动）
        assertEquals("服务端回显词", st.keyword)
        assertEquals("服务端回显词", st.defaultKeyword)
        assertEquals("曲名 - 甲 / 乙", st.query)
    }

    @Test
    fun `openPicker pool failure lands ready with loadFailed and empty list`() = runVmTest {
        api.unlockCandidatesHandler = { _, _ -> throw ApiException(502, "双源全灭", 502) }
        api.manualUnlockHandler = { throw ApiException(404, "no bind", 404) }
        vm.openPicker(track("100"))
        scheduler.runCurrent()

        val st = readyOf()
        assertEquals("媒体源检索失败", st.loadFailed)
        assertTrue(st.candidates.isEmpty())
        assertNull(st.bound)
    }

    @Test
    fun `openPicker surfaces per-source errors from successful pool`() = runVmTest {
        api.unlockCandidatesHandler = { _, kw ->
            UnlockCandidatesResponse(
                200,
                keyword = kw,
                candidates = listOf(candYt),
                errors = listOf(UnlockSourceError(source = "bilibili", msg = "风控")),
            )
        }
        vm.openPicker(track("100"))
        scheduler.runCurrent()
        val st = readyOf()
        assertNull(st.loadFailed)
        assertEquals(1, st.errors.size)
        assertEquals("风控", st.errors[0].msg)
    }

    @Test
    fun `openPicker re-entry cancels in-flight load and lands on new track`() = runVmTest {
        val gate = CompletableDeferred<Unit>()
        var calls = 0
        api.unlockCandidatesHandler = { id, kw ->
            calls++
            if (id == "100") gate.await()      // load1 在途挂住
            UnlockCandidatesResponse(200, keyword = kw, candidates = listOf(candYt))
        }
        vm.openPicker(track("100"))
        scheduler.runCurrent()
        assertEquals(1, calls)

        vm.openPicker(track("200"))            // 重入整重置——在途 load1 被取消
        scheduler.runCurrent()
        assertEquals("200", readyOf().trackId)
        assertEquals(2, calls)

        gate.complete(Unit)                    // 补落地不盖新 Ready（load1 已死）
        scheduler.runCurrent()
        assertEquals("200", readyOf().trackId)
    }

    @Test
    fun `dismiss during loading discards late result`() = runVmTest {
        api.unlockCandidatesHandler = { _, kw ->
            UnlockCandidatesResponse(200, keyword = kw, candidates = listOf(candYt))
        }
        vm.openPicker(track("100"))
        vm.dismiss()
        scheduler.runCurrent()                 // 迟到落地被「态仍 Loading」闸丢弃
        assertEquals(SourcePickerViewModel.SourcePickerState.Closed, vm.pickerState.value)
    }

    @Test
    fun `track change does not close or retarget open picker`() = runVmTest {
        // 与词选面板的刻意偏差：绑/解绑是曲级写——队列 current 换了不收面板
        api.unlockCandidatesHandler = { _, kw ->
            UnlockCandidatesResponse(200, keyword = kw, candidates = listOf(candYt))
        }
        playTrack(track("100"))
        vm.openPicker(track("100"))
        scheduler.runCurrent()
        assertTrue(vm.pickerState.value is SourcePickerViewModel.SourcePickerState.Ready)

        playTrack(track("200"))

        val st = readyOf()
        assertEquals("100", st.trackId)        // 仍锚开屏曲快照
    }

    // ── submitKeyword / retry / restoreDefault ──

    private fun openReady(kwEcho: String? = null) {
        api.unlockCandidatesHandler = { _, kw ->
            UnlockCandidatesResponse(200, keyword = kwEcho ?: kw, candidates = listOf(candYt))
        }
        vm.openPicker(track("100"))
        scheduler.runCurrent()
        assertTrue(vm.pickerState.value is SourcePickerViewModel.SourcePickerState.Ready)
    }

    @Test
    fun `submitKeyword default query is idempotent`() = runVmTest {
        openReady()
        val callsBefore = unlockCandidateCalls().size
        vm.submitKeyword()                     // query==defaultKeyword 且手动口径未发——幂等
        scheduler.runCurrent()
        assertEquals(callsBefore, unlockCandidateCalls().size)
    }

    @Test
    fun `submitKeyword manual keyword refreshes in place preserving candidates`() = runVmTest {
        openReady()
        val gate = CompletableDeferred<Unit>()
        api.unlockCandidatesHandler = { _, kw ->
            if (kw == "换个词") {
                gate.await()
                UnlockCandidatesResponse(200, keyword = kw, candidates = listOf(candBv))
            } else {
                UnlockCandidatesResponse(200, keyword = kw, candidates = listOf(candYt))
            }
        }
        vm.updateQuery("换个词")
        vm.submitKeyword()
        scheduler.runCurrent()
        // 在途期：仍 Ready 保列 + refreshing——不切 Loading（web runSearch 同口径）
        val mid = readyOf()
        assertTrue(mid.refreshing)
        assertEquals(1, mid.candidates.size)   // 旧列保显
        gate.complete(Unit)
        scheduler.runCurrent()

        val st = readyOf()
        assertFalse(st.refreshing)
        assertEquals(listOf("BV1xx411c7mD"), st.candidates.map { it.mediaId })
        assertEquals("换个词", st.keyword)
        assertTrue(st.manualFeed)
        assertEquals("换个词", st.query)       // 输入框不回写
    }

    @Test
    fun `submitKeyword during refreshing aborts in-flight reload`() = runVmTest {
        // RE-06：refreshing 不闸再提交——loadJob?.cancel() abort 前发，
        // 迟到结果不盖第二发（规格 §4.2「在飞期换词再提交允许——abort 前一发」）
        openReady()
        val gate = CompletableDeferred<Unit>()
        api.unlockCandidatesHandler = { _, kw ->
            if (kw == "词一") {
                gate.await()
                UnlockCandidatesResponse(200, keyword = kw, candidates = listOf(candBv))
            } else {
                UnlockCandidatesResponse(200, keyword = kw, candidates = listOf(candYt))
            }
        }
        vm.updateQuery("词一")
        vm.submitKeyword()
        scheduler.runCurrent()
        assertTrue(readyOf().refreshing)                 // 第一发在飞（refreshing 非 busy）

        vm.updateQuery("词二")
        vm.submitKeyword()                               // 再提交——前发被 abort
        scheduler.runCurrent()
        val st = readyOf()
        assertFalse(st.refreshing)
        assertEquals("词二", st.keyword)                  // 第二发已落地
        assertEquals(listOf("dQw4w9WgXcQ"), st.candidates.map { it.mediaId })

        gate.complete(Unit)                              // 迟到第一发补产——job 已死不落
        scheduler.runCurrent()
        assertEquals("词二", readyOf().keyword)
        assertEquals(listOf("dQw4w9WgXcQ"), readyOf().candidates.map { it.mediaId })
        assertEquals(3, unlockCandidateCalls().size)      // 首载 + 词一 + 词二
    }

    @Test
    fun `submitKeyword empty and same-manual queries are ignored`() = runVmTest {
        openReady()
        vm.updateQuery("   ")
        vm.submitKeyword()                     // 空串不提交
        vm.updateQuery("手动词")
        vm.submitKeyword()
        scheduler.runCurrent()
        assertEquals(2, unlockCandidateCalls().size)

        vm.submitKeyword()                     // 手动同词幂等闸
        scheduler.runCurrent()
        assertEquals(2, unlockCandidateCalls().size)
    }

    @Test
    fun `submitKeyword on failed default search retries`() = runVmTest {
        var failOnce = true
        api.unlockCandidatesHandler = { _, kw ->
            if (failOnce) {
                failOnce = false
                throw ApiException(502, "down", 502)
            }
            UnlockCandidatesResponse(200, keyword = kw, candidates = listOf(candYt))
        }
        vm.openPicker(track("100"))
        scheduler.runCurrent()
        assertEquals("媒体源检索失败", readyOf().loadFailed)

        vm.submitKeyword()                     // 默认口径失败态放行=重试通道
        scheduler.runCurrent()
        val st = readyOf()
        assertNull(st.loadFailed)
        assertEquals(1, st.candidates.size)
        assertEquals(2, unlockCandidateCalls().size)
    }

    @Test
    fun `retry replays last submitted manual feed`() = runVmTest {
        openReady()
        api.unlockCandidatesHandler = { _, kw ->
            if (kw == "手动词") throw ApiException(500, "boom", 500)
            UnlockCandidatesResponse(200, keyword = kw, candidates = listOf(candYt))
        }
        vm.updateQuery("手动词")
        vm.submitKeyword()
        scheduler.runCurrent()
        assertEquals("媒体源检索失败", readyOf().loadFailed)
        assertTrue(readyOf().manualFeed)

        var retried: String? = null
        api.unlockCandidatesHandler = { _, kw ->
            retried = kw
            UnlockCandidatesResponse(200, keyword = kw, candidates = listOf(candBv))
        }
        vm.retry()                             // 复打手动词不回落默认
        scheduler.runCurrent()
        assertEquals("手动词", retried)
        assertEquals(listOf("BV1xx411c7mD"), readyOf().candidates.map { it.mediaId })
        assertNull(readyOf().loadFailed)
    }

    @Test
    fun `restoreDefault resets query and reloads with default feed`() = runVmTest {
        openReady()
        vm.updateQuery("手动词")
        vm.submitKeyword()
        scheduler.runCurrent()
        assertTrue(readyOf().manualFeed)
        val callsBefore = unlockCandidateCalls().size

        vm.restoreDefault()
        val mid = readyOf()
        assertEquals(mid.defaultKeyword, mid.query)   // 输入框回灌默认锚
        scheduler.runCurrent()
        val st = readyOf()
        assertFalse(st.manualFeed)
        assertEquals(st.defaultKeyword, st.keyword)
        assertEquals(callsBefore + 1, unlockCandidateCalls().size)
        assertTrue(unlockCandidateCalls().last().contains("歌100"))
    }

    // ── pick ──

    @Test
    fun `pick success closes picker notices and refreshes resolver and stream`() = runVmTest {
        playTrack(track("100"))
        openReady()
        // 先喂正缓存——invalidate 的可见证据（key=trackId|br|host 全键逐出）
        resolver.notePrefetchedStream(
            "100",
            "http://test.local/audio-proxy/t/old",
            resolver.resolveEpochSnapshot("100"),
        )
        assertNotNull(resolver.cacheEntryAgeMs("100"))
        api.bindManualUnlockHandler = { body ->
            assertEquals("100", body.id)
            assertEquals("bilibili", body.source)
            assertEquals("BV1xx411c7mD", body.mediaId)
            assertEquals(241, body.durationSec)         // Double→Int 归一
            UnlockManualHitResponse(
                200,
                hit = UnlockManualHit(source = body.source, mediaId = body.mediaId),
            )
        }
        val opsBefore = player.ops.size

        vm.pick(candBv)
        scheduler.runCurrent()

        assertEquals(SourcePickerViewModel.SourcePickerState.Closed, vm.pickerState.value)
        assertEquals("已绑定 B站 媒体源", vm.notice.first())
        assertTrue(api.calls.any { it == "bindManualUnlock(100,bilibili,BV1xx411c7mD)" })
        // 重物化链直调证据：invalidate 逐出 + 正播同曲 refreshItem 落 ops
        assertNull(resolver.cacheEntryAgeMs("100"))
        assertEquals(listOf("refreshItem(0)"), player.ops.drop(opsBefore))
    }

    @Test
    fun `pick on non-current track closes but stream refresh is gated`() = runVmTest {
        playTrack(track("100"))
        api.unlockCandidatesHandler = { _, kw ->
            UnlockCandidatesResponse(200, keyword = kw, candidates = listOf(candBv))
        }
        api.bindManualUnlockHandler = { body ->
            UnlockManualHitResponse(
                200,
                hit = UnlockManualHit(source = body.source, mediaId = body.mediaId),
            )
        }
        vm.openPicker(track("200"))            // 队列外/非正播曲开面板合法（写库≠重物化）
        scheduler.runCurrent()
        val opsBefore = player.ops.size

        vm.pick(candBv)
        scheduler.runCurrent()

        assertEquals(SourcePickerViewModel.SourcePickerState.Closed, vm.pickerState.value)
        // invalidate 仍直调（曲级事实）；refreshItem 被 QM「正播同曲」闸 no-op
        assertTrue(player.ops.drop(opsBefore).none { it.startsWith("refreshItem") })
    }

    @Test
    fun `pick double-tap is gated by busy flag`() = runVmTest {
        openReady()
        api.bindManualUnlockHandler = {
            UnlockManualHitResponse(200, hit = UnlockManualHit(source = "bilibili", mediaId = it.mediaId))
        }
        vm.pick(candBv)
        vm.pick(candBv)                        // 同步连点——busy 闸已立
        scheduler.runCurrent()
        assertEquals(1, api.calls.count { it.startsWith("bindManualUnlock") })
    }

    @Test
    fun `pick 404 keeps sheet with inline media-dead error and no refresh`() = runVmTest {
        playTrack(track("100"))
        openReady()
        resolver.notePrefetchedStream(
            "100",
            "http://test.local/audio-proxy/t/old",
            resolver.resolveEpochSnapshot("100"),
        )
        api.bindManualUnlockHandler = { throw ApiException(404, "gone", 404) }
        val opsBefore = player.ops.size

        vm.pick(candBv)
        scheduler.runCurrent()

        val st = readyOf()                     // 唯 404 走内联留窗重挑
        assertEquals("该媒体源已失效或不可播", st.pickError)
        assertFalse(st.busy)
        assertEquals(1, st.candidates.size)
        // 失败分支不触发重物化链
        assertNotNull(resolver.cacheEntryAgeMs("100"))
        assertTrue(player.ops.drop(opsBefore).none { it.startsWith("refreshItem") })
    }

    @Test
    fun `pick 429 toasts rate-limited notice`() = runVmTest {
        openReady()
        api.bindManualUnlockHandler = { throw ApiException(429, "rl", 429) }
        vm.pick(candBv)
        scheduler.runCurrent()
        assertEquals("请求过于频繁，请稍后再试", vm.notice.first())
        assertFalse(readyOf().busy)
    }

    @Test
    fun `pick 502 passes server message to notice`() = runVmTest {
        openReady()
        api.bindManualUnlockHandler = { throw ApiException(502, "源站凭据被拒（风控）", 502) }
        vm.pick(candBv)
        scheduler.runCurrent()
        // Failed(e.message) 透传——502 文案由服务端经 message 通道落地
        assertEquals("源站凭据被拒（风控）", vm.notice.first())
        assertFalse(readyOf().busy)
        assertNull(readyOf().pickError)
    }

    @Test
    fun `pick unknown source is intercepted before post`() = runVmTest {
        openReady()
        vm.pick(UnlockCandidate(source = "nicovideo", mediaId = "sm9", title = "未知源"))
        scheduler.runCurrent()
        val st = readyOf()
        assertEquals("该媒体源类型不支持", st.pickError)
        assertFalse(st.busy)
        assertTrue(api.calls.none { it.startsWith("bindManualUnlock") })
    }

    @Test
    fun `pick blank mediaId sets inline pickError without post`() = runVmTest {
        // T4/C1：落地过滤之外的防御支——行可点即须反馈，null/空白同归内联
        openReady()
        vm.pick(UnlockCandidate(source = "bilibili", mediaId = "   ", title = "空白id"))
        scheduler.runCurrent()
        assertEquals("该媒体源信息缺失", readyOf().pickError)
        assertFalse(readyOf().busy)
        assertTrue(api.calls.none { it.startsWith("bindManualUnlock") })

        vm.pick(UnlockCandidate(source = "bilibili", mediaId = null, title = "缺id"))
        scheduler.runCurrent()
        assertEquals("该媒体源信息缺失", readyOf().pickError)
        assertTrue(api.calls.none { it.startsWith("bindManualUnlock") })
    }

    @Test
    fun `openPicker and reload filter blank mediaId candidates`() = runVmTest {
        // C1 落地过滤：空白 mediaId 行不可绑不渲染（首载+改词重检双口）
        val blank = UnlockCandidate(source = "bilibili", mediaId = "  ", title = "空白行")
        api.unlockCandidatesHandler = { _, kw ->
            UnlockCandidatesResponse(200, keyword = kw, candidates = listOf(blank, candBv, candYt))
        }
        vm.openPicker(track("100"))
        scheduler.runCurrent()
        // 按时长差排序后空白行不在列（|241-240|=1 前、|250-240|=10 后→bv 前 yt 后）
        assertEquals(listOf("BV1xx411c7mD", "dQw4w9WgXcQ"), readyOf().candidates.map { it.mediaId })

        api.unlockCandidatesHandler = { _, kw ->
            UnlockCandidatesResponse(200, keyword = kw, candidates = listOf(blank, candBv))
        }
        vm.updateQuery("手动词")
        vm.submitKeyword()
        scheduler.runCurrent()
        assertEquals(listOf("BV1xx411c7mD"), readyOf().candidates.map { it.mediaId })
    }

    @Test
    fun `pick durationSec rounds into 1-7200 else drops key`() = runVmTest {
        // T5/C2：舍入后域闸——(0,0.5) 舍出 0 不挂键（zod positive 拒 0 注定 400），
        // >7200 上限同弃；[0.5,7200] 区间按 roundToInt 归一上行
        openReady()
        val posted = mutableListOf<UnlockManualPickBody>()
        api.bindManualUnlockHandler = { body ->
            posted += body
            UnlockManualHitResponse(200, hit = UnlockManualHit(body.source, body.mediaId))
        }
        fun pickWith(d: Double?) {
            vm.openPicker(track("100"))      // 写成功 Closed——重开复位重挑
            scheduler.runCurrent()
            vm.pick(UnlockCandidate(source = "bilibili", mediaId = "BV1xx411c7mD", durationSec = d))
            scheduler.runCurrent()
        }
        pickWith(0.4);   assertNull(posted.last().durationSec)
        pickWith(0.5);   assertEquals(1, posted.last().durationSec)
        pickWith(0.6);   assertEquals(1, posted.last().durationSec)
        pickWith(241.4); assertEquals(241, posted.last().durationSec)
        pickWith(7200.4); assertEquals(7200, posted.last().durationSec)
        pickWith(7200.6); assertNull(posted.last().durationSec)
        pickWith(-1.0);  assertNull(posted.last().durationSec)
        pickWith(null);  assertNull(posted.last().durationSec)
    }

    @Test
    fun `pick bound landing after dismiss still notifies manual change`() = runVmTest {
        // T1/C4：写在途关窗——服务端已落账的 Bound 迟到落地时，曲级副作用
        //（invalidate+refreshItem）出闸兑现换源；notice/Closed 属主效果丢弃
        playTrack(track("100"))
        openReady()
        val gate = CompletableDeferred<Unit>()
        api.bindManualUnlockHandler = { body ->
            gate.await()
            UnlockManualHitResponse(200, hit = UnlockManualHit(body.source, body.mediaId))
        }
        resolver.notePrefetchedStream(
            "100", "http://test.local/audio-proxy/t/old", resolver.resolveEpochSnapshot("100"),
        )
        assertNotNull(resolver.cacheEntryAgeMs("100"))
        val notices = mutableListOf<String>()
        val collect = backgroundScope.launch { vm.notice.collect { notices += it } }
        scheduler.runCurrent()
        val opsBefore = player.ops.size

        vm.pick(candBv)
        scheduler.runCurrent()
        assertTrue(readyOf().busy)
        vm.dismiss()                               // 写在途关窗——面板属主效果竞关丢弃
        gate.complete(Unit)                        // 服务端已落账的写迟到落地
        scheduler.runCurrent()

        assertNull(resolver.cacheEntryAgeMs("100"))
        assertEquals(listOf("refreshItem(0)"), player.ops.drop(opsBefore))
        assertEquals(SourcePickerViewModel.SourcePickerState.Closed, vm.pickerState.value)
        assertTrue(notices.isEmpty())
        collect.cancel()
    }

    // ── bindDirect ──

    @Test
    fun `bindDirect unparseable text sets inline error without post`() = runVmTest {
        openReady()
        vm.bindDirect("随便一段文字")
        vm.bindDirect("example.com/av123")       // 'av数字' 只在裸锚形收——URL 段不误送远端
        vm.bindDirect("https://notbilibili.com/video/notabvid")      // 域支边界类挡 xbilibili
        scheduler.runCurrent()
        assertEquals("无法识别的链接或 ID", readyOf().pickError)
        assertTrue(api.calls.none { it.startsWith("bindManualUnlock") })
        assertTrue(api.calls.none { it.startsWith("unlockResolveMedia") })
    }

    @Test
    fun `bindDirect bvid posts source and mediaId only`() = runVmTest {
        playTrack(track("100"))
        openReady()
        api.bindManualUnlockHandler = { body ->
            assertEquals("bilibili", body.source)
            assertEquals("BV1xx411c7mD", body.mediaId)   // URL 串永不上行——只喂净 id
            assertNull(body.title)
            assertNull(body.owner)
            assertNull(body.durationSec)
            UnlockManualHitResponse(200, hit = UnlockManualHit("bilibili", body.mediaId))
        }
        vm.bindDirect("https://www.bilibili.com/video/BV1xx411c7mD?t=3")
        scheduler.runCurrent()
        assertEquals(SourcePickerViewModel.SourcePickerState.Closed, vm.pickerState.value)
        assertTrue(api.calls.any { it == "bindManualUnlock(100,bilibili,BV1xx411c7mD)" })
    }

    @Test
    fun `bindDirect youtube url extracts video id`() = runVmTest {
        openReady()
        var postedMid: String? = null
        api.bindManualUnlockHandler = { body ->
            postedMid = body.mediaId
            UnlockManualHitResponse(200, hit = UnlockManualHit("youtube", body.mediaId))
        }
        vm.bindDirect("https://youtu.be/dQw4w9WgXcQ")
        scheduler.runCurrent()
        assertEquals("dQw4w9WgXcQ", postedMid)
        assertEquals(SourcePickerViewModel.SourcePickerState.Closed, vm.pickerState.value)
    }

    @Test
    fun `bindDirect double-tap is gated by busy flag`() = runVmTest {
        // RE-06：busy 闸直连钉（pick 双点闸同例——busy 闸在 mediaLinkParse 之前）
        openReady()
        api.bindManualUnlockHandler = {
            UnlockManualHitResponse(200, hit = UnlockManualHit("bilibili", it.mediaId))
        }
        vm.bindDirect("https://www.bilibili.com/video/BV1xx411c7mD")
        vm.bindDirect("https://www.bilibili.com/video/BV1xx411c7mD")   // 同步连点——busy 闸已立
        scheduler.runCurrent()
        assertEquals(1, api.calls.count { it.startsWith("bindManualUnlock") })
    }

    // ── D7 直绑远端解析支（resolve-media 二级流）──

    @Test
    fun `bindDirect local hit skips remote resolve entirely`() = runVmTest {
        // T19：本地正则命中路径零远端读——resolve-media 调用记账恒空
        openReady()
        api.bindManualUnlockHandler = {
            UnlockManualHitResponse(200, hit = UnlockManualHit("bilibili", it.mediaId))
        }
        vm.bindDirect("https://www.bilibili.com/video/BV1xx411c7mD?t=3")
        scheduler.runCurrent()
        assertTrue(api.calls.none { it.startsWith("unlockResolveMedia") })
        assertTrue(api.calls.any { it == "bindManualUnlock(100,bilibili,BV1xx411c7mD)" })
    }

    @Test
    fun `bindDirect av id resolves remotely then posts snapshot`() = runVmTest {
        // T20：av 裸号本地 miss → resolve-media 归一净 BV + 快照原样上 POST
        playTrack(track("100"))
        openReady()
        api.unlockResolveMediaHandler = { input ->
            assertEquals("av170001", input)
            UnlockResolveMediaResponse(
                code = 200, source = "bilibili", mediaId = "BV1xx411c7mD",
                title = "投稿标题", owner = "UP主", durationSec = 241,
            )
        }
        api.bindManualUnlockHandler = { body ->
            assertEquals("bilibili", body.source)
            assertEquals("BV1xx411c7mD", body.mediaId)   // av 串/URL 永不上行——只喂净 id
            assertEquals("投稿标题", body.title)
            assertEquals("UP主", body.owner)
            assertEquals(241, body.durationSec)          // 远端快照随 POST 上带
            UnlockManualHitResponse(200, hit = UnlockManualHit(body.source, body.mediaId))
        }
        val opsBefore = player.ops.size

        vm.bindDirect("av170001")
        vm.bindDirect("av170001")                        // busy 闸全包 resolve+POST——连点拒
        scheduler.runCurrent()

        assertEquals(SourcePickerViewModel.SourcePickerState.Closed, vm.pickerState.value)
        assertTrue(api.calls.any { it == "unlockResolveMedia(av170001)" })
        assertEquals(1, api.calls.count { it.startsWith("bindManualUnlock") })
        assertEquals(1, api.calls.count { it.startsWith("unlockResolveMedia") })
        assertEquals("已绑定 B站 媒体源", vm.notice.first())
        assertEquals(listOf("refreshItem(0)"), player.ops.drop(opsBefore))
    }

    @Test
    fun `bindDirect b23 short link resolves remotely`() = runVmTest {
        // T20：b23.tv 短链同支——谓词收单 → 远端逐跳归一 → 同一条 POST
        openReady()
        api.unlockResolveMediaHandler = {
            UnlockResolveMediaResponse(200, source = "bilibili", mediaId = "BV1yy411c7nE")
        }
        api.bindManualUnlockHandler = {
            UnlockManualHitResponse(200, hit = UnlockManualHit("bilibili", it.mediaId))
        }
        vm.bindDirect("【标题】 https://b23.tv/abc123 复制打开")   // 包裹分享文本支同收
        scheduler.runCurrent()
        assertTrue(
            api.calls.any { it == "unlockResolveMedia(【标题】 https://b23.tv/abc123 复制打开)" },
        )
        assertTrue(api.calls.any { it == "bindManualUnlock(100,bilibili,BV1yy411c7nE)" })
    }

    @Test
    fun `bindDirect remote resolve error kinds map to inline pickError`() = runVmTest {
        // T21：kind 分诊七值——HTTP 200 裹业务错误体的契约漂移防御支钉表
        openReady()
        val cases = linkedMapOf(
            "invalid" to "无法识别的链接或 ID",
            "favlist" to "这是收藏夹链接，请到顶部搜索框粘贴导入",
            "live" to "直播间链接不支持绑定媒体源",
            "bangumi" to "番剧链接不支持绑定媒体源",
            "other" to "链接指向的内容不支持绑定为媒体源",
            "unresolved" to "无法解析该链接（短链失效或内容不可读）",
            "gone" to "该视频不存在或已失效",
        )
        for ((kind, expect) in cases) {
            api.unlockResolveMediaHandler = {
                UnlockResolveMediaResponse(code = 400, kind = kind)
            }
            vm.bindDirect("av170001")
            scheduler.runCurrent()
            val st = readyOf()
            assertEquals("$kind 分诊文案", expect, st.pickError)
            assertFalse("$kind 释 busy 留窗", st.busy)
            assertTrue(api.calls.none { it.startsWith("bindManualUnlock") })
        }
    }

    @Test
    fun `bindDirect remote resolve api errors pass through to ui`() = runVmTest {
        // T21：HTTP 错误体经传输层归一 ApiException——kind 不过边界，
        // 服务端 message 即按 kind 定死的分诊文案原样透传内联；429 走 notice
        openReady()
        api.unlockResolveMediaHandler = { throw ApiException(404, "该视频不存在或已失效", 404) }
        vm.bindDirect("https://b23.tv/abc")
        scheduler.runCurrent()
        assertEquals("该视频不存在或已失效", readyOf().pickError)
        assertFalse(readyOf().busy)

        api.unlockResolveMediaHandler = { throw ApiException(429, "请求太频繁", 429) }
        vm.bindDirect("https://b23.tv/abc")
        scheduler.runCurrent()
        assertEquals("请求过于频繁，请稍后再试", vm.notice.first())
        assertNull(readyOf().pickError)
        assertFalse(readyOf().busy)

        api.unlockResolveMediaHandler = { throw ApiException(502, "B 站解析失败：跳解超时", 502) }
        vm.bindDirect("https://b23.tv/abc")
        scheduler.runCurrent()
        assertEquals("B 站解析失败：跳解超时", readyOf().pickError)

        // 传输层超时/断网等无文案异常——明确失败兜底非「无法识别」误报
        api.unlockResolveMediaHandler = { throw java.net.SocketTimeoutException("timeout") }
        vm.bindDirect("https://b23.tv/abc")
        scheduler.runCurrent()
        assertEquals("解析失败，请重试", readyOf().pickError)
    }

    @Test
    fun `bindDirect degraded resolve still posts mediaId`() = runVmTest {
        // T22：degraded 200——view 瞬态失败降级放行，只携 mediaId 无快照键；
        // POST schema 三键 optional 照常提交（服务端 resolveById 再验存在性）
        openReady()
        api.unlockResolveMediaHandler = {
            UnlockResolveMediaResponse(
                200, source = "bilibili", mediaId = "BV1xx411c7mD", degraded = true,
            )
        }
        api.bindManualUnlockHandler = { body ->
            assertEquals("BV1xx411c7mD", body.mediaId)
            assertNull(body.title)
            assertNull(body.owner)
            assertNull(body.durationSec)
            UnlockManualHitResponse(200, hit = UnlockManualHit("bilibili", body.mediaId))
        }
        vm.bindDirect("av170001")
        scheduler.runCurrent()
        assertTrue(api.calls.any { it == "bindManualUnlock(100,bilibili,BV1xx411c7mD)" })
        assertEquals(SourcePickerViewModel.SourcePickerState.Closed, vm.pickerState.value)
    }

    @Test
    fun `bindDirect resolve landing after dismiss does not post`() = runVmTest {
        // 解析在途关窗——POST 未发即无曲级副作用可兑现，产物不喂写口
        //（web signal.aborted 判同口径；resolve 读口只读不写无回冲义务）
        openReady()
        val gate = CompletableDeferred<Unit>()
        api.unlockResolveMediaHandler = {
            gate.await()
            UnlockResolveMediaResponse(200, source = "bilibili", mediaId = "BV1xx411c7mD")
        }
        vm.bindDirect("av170001")
        scheduler.runCurrent()
        vm.dismiss()
        gate.complete(Unit)
        scheduler.runCurrent()
        assertTrue(api.calls.none { it.startsWith("bindManualUnlock") })
        assertEquals(SourcePickerViewModel.SourcePickerState.Closed, vm.pickerState.value)
    }

    // ── unbind ──

    @Test
    fun `unbind success closes picker and refreshes`() = runVmTest {
        playTrack(track("100"))
        api.manualUnlockHandler = {
            UnlockManualHitResponse(
                200,
                hit = UnlockManualHit(source = "youtube", mediaId = "dQw4w9WgXcQ"),
            )
        }
        api.unlockCandidatesHandler = { _, kw ->
            UnlockCandidatesResponse(200, keyword = kw, candidates = listOf(candYt))
        }
        api.unbindManualUnlockHandler = { OkResponse(200) }
        vm.openPicker(track("100"))
        scheduler.runCurrent()
        assertEquals("dQw4w9WgXcQ", readyOf().bound?.mediaId)
        val opsBefore = player.ops.size

        vm.unbind()
        scheduler.runCurrent()

        assertEquals(SourcePickerViewModel.SourcePickerState.Closed, vm.pickerState.value)
        assertEquals("已恢复自动匹配", vm.notice.first())
        assertTrue(api.calls.any { it == "unbindManualUnlock(100)" })
        assertEquals(listOf("refreshItem(0)"), player.ops.drop(opsBefore))
    }

    @Test
    fun `unbind failure keeps picker bound and toasts`() = runVmTest {
        api.manualUnlockHandler = {
            UnlockManualHitResponse(
                200,
                hit = UnlockManualHit(source = "youtube", mediaId = "dQw4w9WgXcQ"),
            )
        }
        api.unlockCandidatesHandler = { _, kw ->
            UnlockCandidatesResponse(200, keyword = kw, candidates = listOf(candYt))
        }
        api.unbindManualUnlockHandler = { OkResponse(500) }
        vm.openPicker(track("100"))
        scheduler.runCurrent()

        vm.unbind()
        scheduler.runCurrent()

        val st = readyOf()                     // 绑态原样保留
        assertEquals("dQw4w9WgXcQ", st.bound?.mediaId)
        assertFalse(st.busy)
        assertEquals("操作失败，请稍后再试", vm.notice.first())
    }

    @Test
    fun `unbind 429 toasts rate-limited notice`() = runVmTest {
        api.manualUnlockHandler = {
            UnlockManualHitResponse(200, hit = UnlockManualHit("bilibili", "BV1xx411c7mD"))
        }
        api.unlockCandidatesHandler = { _, kw ->
            UnlockCandidatesResponse(200, keyword = kw, candidates = listOf(candBv))
        }
        api.unbindManualUnlockHandler = { throw ApiException(429, "rl", 429) }
        vm.openPicker(track("100"))
        scheduler.runCurrent()

        vm.unbind()
        scheduler.runCurrent()

        assertEquals("请求过于频繁，请稍后再试", vm.notice.first())
        assertEquals("BV1xx411c7mD", readyOf().bound?.mediaId)
    }

    @Test
    fun `unbind cleared landing after dismiss still notifies manual change`() = runVmTest {
        // T3/C4：解绑写在途关窗——Cleared 迟到落地同样兑现曲级副作用；
        // 数值曲的「已恢复自动匹配」notice 属主效果随闸丢弃
        playTrack(track("100"))
        api.manualUnlockHandler = {
            UnlockManualHitResponse(200, hit = UnlockManualHit("bilibili", "BV1xx411c7mD"))
        }
        api.unlockCandidatesHandler = { _, kw ->
            UnlockCandidatesResponse(200, keyword = kw, candidates = listOf(candBv))
        }
        val gate = CompletableDeferred<Unit>()
        api.unbindManualUnlockHandler = { gate.await(); OkResponse(200) }
        resolver.notePrefetchedStream(
            "100", "http://test.local/audio-proxy/t/old", resolver.resolveEpochSnapshot("100"),
        )
        vm.openPicker(track("100"))
        scheduler.runCurrent()
        val opsBefore = player.ops.size

        vm.unbind()
        scheduler.runCurrent()
        vm.dismiss()
        gate.complete(Unit)
        scheduler.runCurrent()

        assertNull(resolver.cacheEntryAgeMs("100"))
        assertEquals(listOf("refreshItem(0)"), player.ops.drop(opsBefore))
        assertEquals(SourcePickerViewModel.SourcePickerState.Closed, vm.pickerState.value)
    }

    @Test
    fun `unbind on external-source track notices manual-unbind text`() = runVmTest {
        // CTO-2：外源曲（qq_/bv_/yt_）无「自动匹配」可恢复——解绑回落自有源腿，
        // 文案分岔不谎报回落面（web clearManual isExtTrack 分岔同义）
        api.manualUnlockHandler = {
            UnlockManualHitResponse(200, hit = UnlockManualHit("bilibili", "BV1xx411c7mD"))
        }
        api.unlockCandidatesHandler = { _, kw ->
            UnlockCandidatesResponse(200, keyword = kw, candidates = listOf(candBv))
        }
        api.unbindManualUnlockHandler = { OkResponse(200) }
        vm.openPicker(Track(id = "bv_BV1xx411c7mD", name = "B站曲"))
        scheduler.runCurrent()
        assertEquals("BV1xx411c7mD", readyOf().bound?.mediaId)

        vm.unbind()
        scheduler.runCurrent()

        assertEquals("已解除手动绑定", vm.notice.first())
        assertEquals(SourcePickerViewModel.SourcePickerState.Closed, vm.pickerState.value)
    }

    @Test
    fun `unbind on yt and qq tracks also uses manual-unbind text`() = runVmTest {
        // CTO-2 外源三形并钉：yt_/qq_ 同归「已解除手动绑定」
        api.manualUnlockHandler = {
            UnlockManualHitResponse(200, hit = UnlockManualHit("youtube", "dQw4w9WgXcQ"))
        }
        api.unlockCandidatesHandler = { _, kw ->
            UnlockCandidatesResponse(200, keyword = kw, candidates = listOf(candYt))
        }
        api.unbindManualUnlockHandler = { OkResponse(200) }
        vm.openPicker(Track(id = "yt_dQw4w9WgXcQ", name = "油管曲"))
        scheduler.runCurrent()
        vm.unbind()
        scheduler.runCurrent()
        assertEquals("已解除手动绑定", vm.notice.first())

        vm.openPicker(Track(id = "qq_0022a1Xb3f4g5h", name = "鹅厂曲"))
        scheduler.runCurrent()
        vm.unbind()
        scheduler.runCurrent()
        assertEquals("已解除手动绑定", vm.notice.first())
    }

    // ── dismiss / 竞关 ──

    @Test
    fun `dismiss during busy resets to closed and discards write result`() = runVmTest {
        openReady()
        api.bindManualUnlockHandler = {
            UnlockManualHitResponse(200, hit = UnlockManualHit("bilibili", it.mediaId))
        }
        vm.pick(candBv)
        assertTrue(readyOf().busy)

        vm.dismiss()                           // VM 层无条件硬复位（UI 层另有 !busy 闸）
        assertEquals(SourcePickerViewModel.SourcePickerState.Closed, vm.pickerState.value)
        scheduler.runCurrent()
        // 迟到写结果按「track0 已清」丢弃属主效果——不复活面板、不发 notice；
        // C4 曲级副作用（notifyManualChange）仍落——本测非正播曲由 QM 闸 no-op
        assertEquals(SourcePickerViewModel.SourcePickerState.Closed, vm.pickerState.value)
    }

    @Test
    fun `notice channel is buffered for collect-after-fact reads`() = runVmTest {
        openReady()
        api.bindManualUnlockHandler = {
            UnlockManualHitResponse(200, hit = UnlockManualHit("youtube", it.mediaId))
        }
        vm.pick(candYt)
        scheduler.runCurrent()
        // BUFFERED channel——事后收集仍拿到（snackbar/toast 管线同款消费式）
        assertEquals("已绑定 YT 媒体源", vm.notice.first())
    }
}
