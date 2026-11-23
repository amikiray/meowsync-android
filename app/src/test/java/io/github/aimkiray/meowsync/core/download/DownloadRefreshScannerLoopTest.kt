package io.github.aimkiray.meowsync.core.download

import io.github.aimkiray.meowsync.core.data.DownloadEntity
import io.github.aimkiray.meowsync.core.data.DownloadState
import io.github.aimkiray.meowsync.core.data.FakeConnectivityObserver
import io.github.aimkiray.meowsync.core.data.FakeDownloadDao
import io.github.aimkiray.meowsync.core.model.Track
import io.github.aimkiray.meowsync.core.model.UnlockManualHit
import io.github.aimkiray.meowsync.core.unlock.ManualBindingProbe
import io.github.aimkiray.meowsync.core.unlock.ManualProbe
import io.github.aimkiray.meowsync.feature.fakeSettingsRepository
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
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
 * `DownloadRefreshScanner` 扫描循环钉测——真 `TrackDownloadManager` 装配
 *（`testTrackDownloadManager`：workerDispatcher 独占永不驱动的 scheduler，
 * redownload 落的 QUEUED 行定格检视、不真跑 worker）。
 * 候选/判据纯函数用例在 commonTest `DownloadRefreshScannerTest`。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DownloadRefreshScannerLoopTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var scheduler: TestCoroutineScheduler
    private lateinit var scope: TestScope
    private lateinit var filesDir: File
    private lateinit var layout: DownloadLayout
    private lateinit var dao: FakeDownloadDao
    private lateinit var connectivity: FakeConnectivityObserver
    private lateinit var manager: TrackDownloadManager

    private var nowMs = NOW_MS

    private fun row(
        id: String,
        state: DownloadState,
        downloadedAt: Long? = 1_000L,
    ) = DownloadEntity(
        trackId = id, playlistId = null, state = state, progress = 1f,
        filePath = null, bytes = 0, totalBytes = null,
        coverPath = null, lyricsPath = null,
        downloadedAt = downloadedAt, error = null, updatedAt = 1,
    )

    private fun track(id: String) = Track(id = id, name = "t-$id")

    private fun hit(updatedAt: String) =
        UnlockManualHit(source = "youtube", mediaId = "dQw4w9WgXcQ", updatedAt = updatedAt)

    private fun scannerOf(
        intervalMs: Long = 0,
        probe: suspend (String) -> ManualProbe,
    ) = DownloadRefreshScanner(
        probe = ManualBindingProbe { id -> probe(id) },
        downloads = manager,
        scope = scope,
        clock = { nowMs },
        intervalMs = intervalMs,
    )

    @Before
    fun setUp() {
        scheduler = TestCoroutineScheduler()
        scope = TestScope(scheduler)
        filesDir = tmp.newFolder("files")
        layout = DownloadLayout(filesDir) { Long.MAX_VALUE }
        dao = FakeDownloadDao()
        // unmetered=false 常驻 wifi 阻塞——QUEUED 行不进 worker，纯检视行态
        connectivity = FakeConnectivityObserver(initial = true).apply { unmetered = false }
        manager = testTrackDownloadManager(dao, layout, fakeSettingsRepository(), connectivity, scope)
        scope.advanceUntilIdle()
    }

    @After
    fun tearDown() {
        scope.cancel()
    }

    // ── 扫描循环 ──

    @Test
    fun `Bound+过期 → redownload 入队 Done 计数与 ownerKey 透传`() = runTest(scheduler) {
        dao.upsert(row("111", DownloadState.COMPLETED, downloadedAt = 1_000L))
        val sc = scannerOf { ManualProbe.Bound(hit("2026-03-01 00:00:00")) }
        assertTrue(sc.start(ownerKey = "pl1", tracks = listOf(track("111")), playlistId = "pl1"))
        scheduler.advanceUntilIdle()
        val d = sc.state.value as DownloadRefreshScanner.ScanState.Done
        assertEquals("pl1", d.ownerKey)
        assertEquals(1, d.total)
        assertEquals(1, d.requeued)
        assertEquals(0, d.failed)
        assertFalse(d.cancelled)
        val r = dao.byTrackId("111")!!
        assertEquals(DownloadState.QUEUED, r.state)
        assertEquals("pl1", r.playlistId)
        assertNull(r.downloadedAt)
    }

    @Test
    fun `Bound 未过期 → 不重下行不动`() = runTest(scheduler) {
        // downloadedAt 晚于绑定戳——不是旧音源
        dao.upsert(row("111", DownloadState.COMPLETED, downloadedAt = NOW_MS - 60_000L))
        val sc = scannerOf { ManualProbe.Bound(hit("2026-03-01 00:00:00")) }
        sc.start(null, listOf(track("111")), null)
        scheduler.advanceUntilIdle()
        val d = sc.state.value as DownloadRefreshScanner.ScanState.Done
        assertEquals(1, d.total)
        assertEquals(0, d.requeued)
        assertEquals(DownloadState.COMPLETED, dao.byTrackId("111")!!.state)
    }

    @Test
    fun `NotBound 与 Failed 分桶`() = runTest(scheduler) {
        dao.upsert(row("1", DownloadState.COMPLETED))
        dao.upsert(row("2", DownloadState.COMPLETED))
        dao.upsert(row("3", DownloadState.COMPLETED, downloadedAt = NOW_MS - 60_000L))
        val sc = scannerOf { id ->
            when (id) {
                "1" -> ManualProbe.NotBound
                "2" -> ManualProbe.Failed(rateLimited = false)
                else -> ManualProbe.Bound(hit("2020-01-01 00:00:00"))   // 未过期
            }
        }
        sc.start(null, listOf(track("1"), track("2"), track("3")), null)
        scheduler.advanceUntilIdle()
        val d = sc.state.value as DownloadRefreshScanner.ScanState.Done
        assertEquals(3, d.total)
        assertEquals(1, d.failed)
        assertEquals(0, d.requeued)
        assertEquals(DownloadState.COMPLETED, dao.byTrackId("1")!!.state)
    }

    @Test
    fun `候选空集 → Done total 0`() = runTest(scheduler) {
        dao.upsert(row("file_x", DownloadState.COMPLETED))  // 收单集闸排除（file_ 服务端同拒）
        dao.upsert(row("111", DownloadState.QUEUED))        // 非 COMPLETED 排除
        val sc = scannerOf { error("不应被调用") }
        sc.start("k", listOf(track("file_x"), track("111"), track("999")), null)
        scheduler.advanceUntilIdle()
        val d = sc.state.value as DownloadRefreshScanner.ScanState.Done
        assertEquals(0, d.total)
        assertEquals(0, d.requeued)
        assertEquals(0, d.failed)
    }

    @Test
    fun `Bound+过期 qq_ bv_ yt_ 前缀曲 → redownload 入队`() = runTest(scheduler) {
        // T17：换源闸换口 isUnlockManualTrackId——服务端收单集形 qq_/bv_/yt_
        // 自有源曲可手动绑定，陈旧工件同该重下；全链钉 入候选→Bound→过期→重排
        val ids = listOf("qq_004b3F0m0YgHhD", "bv_BV1xx411c7mD", "yt_dQw4w9WgXcQ")
        ids.forEach { dao.upsert(row(it, DownloadState.COMPLETED, downloadedAt = 1_000L)) }
        val sc = scannerOf { ManualProbe.Bound(hit("2026-03-01 00:00:00")) }
        sc.start("pl1", ids.map(::track), "pl1")
        scheduler.advanceUntilIdle()
        val d = sc.state.value as DownloadRefreshScanner.ScanState.Done
        assertEquals(3, d.total)
        assertEquals(3, d.requeued)
        ids.forEach { assertEquals(DownloadState.QUEUED, dao.byTrackId(it)!!.state) }
    }

    @Test
    fun `CTO裁注2 - 扫描期间被删的曲不复活入队`() = runTest(scheduler) {
        dao.upsert(row("111", DownloadState.COMPLETED, downloadedAt = 1_000L))
        val sc = scannerOf { id ->
            // 模拟扫描期间用户删行——起跑快照有、现值已缺
            manager.removeDownloads(listOf(id))
            scheduler.runCurrent()                        // downloads 流收编新值
            ManualProbe.Bound(hit("2026-03-01 00:00:00"))
        }
        sc.start(null, listOf(track("111")), null)
        scheduler.advanceUntilIdle()
        assertNull(dao.byTrackId("111"))                  // 未复活
        val d = sc.state.value as DownloadRefreshScanner.ScanState.Done
        assertEquals(0, d.requeued)
    }

    @Test
    fun `429 - retryAfterMs 封顶 60s 退避一次后计失败不重发`() = runTest(scheduler) {
        dao.upsert(row("111", DownloadState.COMPLETED))
        var calls = 0
        val sc = scannerOf { calls++; ManualProbe.Failed(rateLimited = true, retryAfterMs = 90_000) }
        val t0 = scheduler.currentTime
        sc.start(null, listOf(track("111")), null)
        scheduler.advanceUntilIdle()
        assertEquals(1, calls)                            // CTO裁注#3：不重发第二发
        assertEquals(60_000L, scheduler.currentTime - t0) // 封顶 60s
        val d = sc.state.value as DownloadRefreshScanner.ScanState.Done
        assertEquals(1, d.failed)
        assertEquals(0, d.requeued)
        assertEquals(DownloadState.COMPLETED, dao.byTrackId("111")!!.state)
    }

    @Test
    fun `429 无 retryAfterMs - 默认 15s 退避`() = runTest(scheduler) {
        dao.upsert(row("111", DownloadState.COMPLETED))
        val sc = scannerOf { ManualProbe.Failed(rateLimited = true, retryAfterMs = null) }
        val t0 = scheduler.currentTime
        sc.start(null, listOf(track("111")), null)
        scheduler.advanceUntilIdle()
        assertEquals(15_000L, scheduler.currentTime - t0)
        val d = sc.state.value as DownloadRefreshScanner.ScanState.Done
        assertEquals(1, d.failed)
    }

    @Test
    fun `节奏 - intervalMs 逐发起间隔`() = runTest(scheduler) {
        dao.upsert(row("1", DownloadState.COMPLETED))
        dao.upsert(row("2", DownloadState.COMPLETED))
        dao.upsert(row("3", DownloadState.COMPLETED))
        val sc = scannerOf(intervalMs = 100) { ManualProbe.NotBound }
        val t0 = scheduler.currentTime
        sc.start(null, listOf(track("1"), track("2"), track("3")), null)
        scheduler.advanceUntilIdle()
        // 每曲后 delay(intervalMs - elapsed)=100（假 clock 恒 0 耗时）×3
        assertEquals(300L, scheduler.currentTime - t0)
    }

    @Test
    fun `单飞 - 在飞时重复 start 返 false`() = runTest(scheduler) {
        dao.upsert(row("1", DownloadState.COMPLETED))
        val gate = CompletableDeferred<Unit>()
        val sc = scannerOf { gate.await(); ManualProbe.NotBound }
        assertTrue(sc.start("k1", listOf(track("1")), null))
        scheduler.runCurrent()
        val r = sc.state.value as DownloadRefreshScanner.ScanState.Running
        assertEquals("k1", r.ownerKey)
        assertEquals(1, r.total)
        assertFalse(sc.start("k2", listOf(track("1")), null))
        sc.cancel()
        scheduler.advanceUntilIdle()
    }

    @Test
    fun `Done 后可再 start`() = runTest(scheduler) {
        dao.upsert(row("1", DownloadState.COMPLETED))
        val sc = scannerOf { ManualProbe.NotBound }
        sc.start(null, listOf(track("1")), null)
        scheduler.advanceUntilIdle()
        assertTrue(sc.state.value is DownloadRefreshScanner.ScanState.Done)
        assertTrue(sc.start(null, listOf(track("1")), null))
        scheduler.advanceUntilIdle()
    }

    @Test
    fun `cancel - 探测中即断 Done cancelled 已 requeued 不回滚`() = runTest(scheduler) {
        dao.upsert(row("1", DownloadState.COMPLETED, downloadedAt = 1_000L))
        dao.upsert(row("2", DownloadState.COMPLETED, downloadedAt = 1_000L))
        val gate = CompletableDeferred<Unit>()
        val sc = scannerOf { id ->
            if (id == "1") {
                ManualProbe.Bound(hit("2026-03-01 00:00:00"))
            } else {
                gate.await()
                ManualProbe.NotBound
            }
        }
        sc.start("pl", listOf(track("1"), track("2")), "pl")
        scheduler.runCurrent()                            // t1 探测+重下完；t2 探进 gate
        val r = sc.state.value as DownloadRefreshScanner.ScanState.Running
        assertEquals(1, r.checked)
        assertEquals(1, r.requeued)
        sc.cancel()
        scheduler.advanceUntilIdle()
        val d = sc.state.value as DownloadRefreshScanner.ScanState.Done
        assertTrue(d.cancelled)
        assertEquals(1, d.requeued)
        assertEquals(2, d.total)
        // 已入队的不回滚；未到曲保持原态
        assertEquals(DownloadState.QUEUED, dao.byTrackId("1")!!.state)
        assertEquals(DownloadState.COMPLETED, dao.byTrackId("2")!!.state)
    }

    @Test
    fun `429 退避 delay 中 cancel → Done cancelled 不等满退避`() = runTest(scheduler) {
        dao.upsert(row("111", DownloadState.COMPLETED))
        val sc = scannerOf { ManualProbe.Failed(rateLimited = true, retryAfterMs = 60_000) }
        val t0 = scheduler.currentTime
        sc.start(null, listOf(track("111")), null)
        scheduler.runCurrent()                          // probe 回 429 → 进 60s 退避 delay
        val r = sc.state.value as DownloadRefreshScanner.ScanState.Running
        assertEquals(0, r.checked)                      // 退避期间 checked 不前进
        sc.cancel()                                     // 取消不吃退避——delay 照常被断
        scheduler.advanceUntilIdle()
        val d = sc.state.value as DownloadRefreshScanner.ScanState.Done
        assertTrue(d.cancelled)
        assertEquals(1, d.total)
        assertEquals(0, d.requeued)
        assertTrue(scheduler.currentTime - t0 < 60_000) // 未等满退避即收口
    }

    companion object {
        private const val NOW_MS = 1_775_001_600_000L     // 2026-04-01 00:00:00Z
    }
}
