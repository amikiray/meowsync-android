package io.github.aimkiray.meowsync.core.playback

import io.github.aimkiray.meowsync.core.model.SongDownloadStatus
import io.github.aimkiray.meowsync.core.model.SongDownloadStatusResponse
import io.github.aimkiray.meowsync.core.model.UnlockManualHit
import io.github.aimkiray.meowsync.core.unlock.ManualBindingProbe
import io.github.aimkiray.meowsync.core.unlock.ManualProbe
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

/**
 * `ServerArtifactProber` 纯逻辑矩阵（local-file-shortcut §6 prober 清单）：
 *
 * - 判定集四收三拒（netease/qq_/bv_/yt_ 收；file_/mix_/异形拒——集外零 API 调用）；
 * - status 各失败形 → Absent；TRIAL NotBound → Ready 免 HEAD；
 * - Failed 软缓存 + lenient/strict 分腿；strict HEAD 取 ETag（败 → Absent）；
 * - Bound→floor 对账（fresh 供 / stale 拒 / HEAD 败拒）；unbind 墓碑保 floor；
 * - verdict TTL（Bound/NotBound 5min；Failed 60s）与 host 标签、invalidate/forget 逐出；
 * - 未来戳/坏戳钳制；ETag 解析与 `isArtifactFresh` 边界；4s 预算与 CE 传播。
 *
 * 时钟全注入——TTL/墓碑判读零真等待；`runTest` 虚拟钟驱动 4s 预算用例。
 */
class ServerArtifactProberTest {

    private fun readyStatus(plId: Long = 7L) =
        SongDownloadStatusResponse(200, SongDownloadStatus(audioReady = true, audioPlaylistId = plId))

    private fun boundHit(updatedAt: String?) =
        ManualProbe.Bound(UnlockManualHit(source = "netease", mediaId = "1", updatedAt = updatedAt))

    private class Harness(
        val api: FakeMeowSyncApi,
        val provider: FakeServerUrlProvider,
        var probeCalls: Int,
        var probeHandler: suspend (String) -> ManualProbe,
        var now: Long,
    ) {
        fun prober(): ServerArtifactProber = ServerArtifactProber(
            api = api,
            bindings = ManualBindingProbe { id -> probeCalls++; probeHandler(id) },
            serverUrlProvider = provider,
            clock = { now },
        )
    }

    private fun newHarness(
        probeHandler: suspend (String) -> ManualProbe = { ManualProbe.NotBound },
    ): Harness {
        val api = FakeMeowSyncApi()
        // 现实基准钟：sqlite updatedAt（秒精度 UTC 文本）须落于 now±FUTURE_SKEW_MS
        // 内才计 floor——零钟会让一切现实戳被判「未来戳」拒收
        return Harness(api, FakeServerUrlProvider("http://srv.local/"), 0, probeHandler, 1_600_000_000_000L)
    }

    // ── 判定集 ──

    @Test
    fun `判定集 - netease-qq-bv-yt 收 file-mix-异形 拒`() {
        listOf("123", "qq_001abc", "bv_BV1ab_p2", "yt_abcdefghij")
            .forEach { assertTrue(isArtifactProbableId(it), "$it 应收") }
        listOf("file_ab12", "mix_x1", "spotify_xyz", "", "bv_bad page")
            .forEach { assertTrue(!isArtifactProbableId(it), "'$it' 应拒") }
    }

    @Test
    fun `集外 id - 两腿同 Absent 且零 API 调用`() = runTest {
        val h = newHarness()
        val p = h.prober()
        h.api.songDownloadStatusHandler = { error("集外不应探测") }
        assertIs<ServerArtifactProber.ArtifactVerdict.Absent>(
            p.probe("file_x", ServerArtifactProber.ArtifactProbeMode.TRIAL_LENIENT),
        )
        assertIs<ServerArtifactProber.ArtifactVerdict.Absent>(
            p.probe("mix_x", ServerArtifactProber.ArtifactProbeMode.DOWNLOAD_STRICT),
        )
        assertTrue(h.api.calls.isEmpty())
    }

    // ── status 面 ──

    @Test
    fun `status Ready - TRIAL 直供 plId 免 HEAD`() = runTest {
        val h = newHarness()
        val p = h.prober()
        h.api.songDownloadStatusHandler = { readyStatus(42L) }
        h.api.headSongArtifactHandler = { _, _, _ -> error("TRIAL NotBound 径免 HEAD") }
        val v = p.probe("123", ServerArtifactProber.ArtifactProbeMode.TRIAL_LENIENT)
        assertEquals(42L, (v as ServerArtifactProber.ArtifactVerdict.Ready).audioPlaylistId)
        assertNull(v.etag)      // 试听腿免 HEAD——无 ETag 证据
        assertTrue(h.api.calls.none { it.startsWith("headSongArtifact") })
    }

    @Test
    fun `status 各失败形同归 Absent`() = runTest {
        val h = newHarness()
        val p = h.prober()
        val mode = ServerArtifactProber.ArtifactProbeMode.TRIAL_LENIENT
        h.api.songDownloadStatusHandler = { error("IO") }
        assertIs<ServerArtifactProber.ArtifactVerdict.Absent>(p.probe("123", mode))
        h.api.songDownloadStatusHandler = { SongDownloadStatusResponse(404) }
        assertIs<ServerArtifactProber.ArtifactVerdict.Absent>(p.probe("123", mode))
        h.api.songDownloadStatusHandler = {
            SongDownloadStatusResponse(200, SongDownloadStatus(audioReady = false, audioPlaylistId = 1))
        }
        assertIs<ServerArtifactProber.ArtifactVerdict.Absent>(p.probe("123", mode))
        h.api.songDownloadStatusHandler = {
            SongDownloadStatusResponse(200, SongDownloadStatus(audioReady = true, audioPlaylistId = null))
        }
        assertIs<ServerArtifactProber.ArtifactVerdict.Absent>(p.probe("123", mode))
        h.api.songDownloadStatusHandler = { SongDownloadStatusResponse(200, data = null) }
        assertIs<ServerArtifactProber.ArtifactVerdict.Absent>(p.probe("123", mode))
    }

    // ── 分腿（!bound 且 verdict==Failed）──

    @Test
    fun `Failed 无绑定证据 - TRIAL 放行 STRICT 拒`() = runTest {
        val h = newHarness { ManualProbe.Failed(rateLimited = true, retryAfterMs = 5_000) }
        val p = h.prober()
        h.api.songDownloadStatusHandler = { readyStatus(3L) }
        assertIs<ServerArtifactProber.ArtifactVerdict.Ready>(
            p.probe("123", ServerArtifactProber.ArtifactProbeMode.TRIAL_LENIENT),
        )
        // Failed 软缓存 60s 内——strict 探复用判决不二次打 manual
        assertIs<ServerArtifactProber.ArtifactVerdict.Absent>(
            p.probe("123", ServerArtifactProber.ArtifactProbeMode.DOWNLOAD_STRICT),
        )
        assertEquals(1, h.probeCalls)
    }

    @Test
    fun `Failed 软缓存 60s 到期重取`() = runTest {
        val h = newHarness { ManualProbe.Failed(rateLimited = false) }
        val p = h.prober()
        h.api.songDownloadStatusHandler = { readyStatus(3L) }
        p.probe("123", ServerArtifactProber.ArtifactProbeMode.TRIAL_LENIENT)
        h.now += ServerArtifactProber.FAILED_SOFT_TTL_MS - 1
        p.probe("123", ServerArtifactProber.ArtifactProbeMode.TRIAL_LENIENT)
        assertEquals(1, h.probeCalls)      // 软缓存期内复用
        h.now += 2                          // 越过 60s
        p.probe("123", ServerArtifactProber.ArtifactProbeMode.TRIAL_LENIENT)
        assertEquals(2, h.probeCalls)
    }

    // ── strict NotBound：HEAD 取 srcTag 证据 ──

    @Test
    fun `STRICT NotBound - HEAD 出 etag 则 Ready 携 etag`() = runTest {
        val h = newHarness()
        val p = h.prober()
        h.api.songDownloadStatusHandler = { readyStatus(9L) }
        h.api.headSongArtifactHandler = { id, pl, kind ->
            assertEquals("123", id); assertEquals("9", pl)
            assertEquals(ServerArtifactProber.KIND_AUDIO, kind)
            "W/\"2048-1700000000000\""
        }
        val v = p.probe("123", ServerArtifactProber.ArtifactProbeMode.DOWNLOAD_STRICT)
        assertEquals("W/\"2048-1700000000000\"", (v as ServerArtifactProber.ArtifactVerdict.Ready).etag)
        assertEquals(9L, v.audioPlaylistId)
    }

    @Test
    fun `STRICT NotBound - HEAD 缺席-失败同归 Absent`() = runTest {
        val h = newHarness()
        val p = h.prober()
        h.api.songDownloadStatusHandler = { readyStatus(9L) }
        h.api.headSongArtifactHandler = { _, _, _ -> null }          // 404/无 ETag
        assertIs<ServerArtifactProber.ArtifactVerdict.Absent>(
            p.probe("123", ServerArtifactProber.ArtifactProbeMode.DOWNLOAD_STRICT),
        )
        h.api.headSongArtifactHandler = { _, _, _ -> error("IO") }   // 传输失败
        assertIs<ServerArtifactProber.ArtifactVerdict.Absent>(
            p.probe("123", ServerArtifactProber.ArtifactProbeMode.DOWNLOAD_STRICT),
        )
    }

    // ── bound 径：HEAD + floor 对账（两腿同径）──

    @Test
    fun `Bound floor 对账 - 工件戳晚于绑定戳才供`() = runTest {
        // updatedAt = 2020-01-01T00:00:00Z = 1577836800000
        val h = newHarness { boundHit("2020-01-01 00:00:00") }
        val p = h.prober()
        h.api.songDownloadStatusHandler = { readyStatus(5L) }
        h.api.headSongArtifactHandler = { _, _, _ -> "W/\"2048-1600000000000\"" }  // > floor
        listOf(
            ServerArtifactProber.ArtifactProbeMode.TRIAL_LENIENT,
            ServerArtifactProber.ArtifactProbeMode.DOWNLOAD_STRICT,
        ).forEach { mode ->
            val v = p.probe("123", mode)
            assertIs<ServerArtifactProber.ArtifactVerdict.Ready>(v)
            assertEquals("W/\"2048-1600000000000\"", v.etag)
        }
    }

    @Test
    fun `Bound floor 对账 - 工件戳早于或同于绑定戳判陈旧`() = runTest {
        val h = newHarness { boundHit("2020-01-01 00:00:00") }
        val p = h.prober()
        h.api.songDownloadStatusHandler = { readyStatus(5L) }
        h.api.headSongArtifactHandler = { _, _, _ -> "W/\"2048-1000\"" }           // < floor
        assertIs<ServerArtifactProber.ArtifactVerdict.Absent>(
            p.probe("123", ServerArtifactProber.ArtifactProbeMode.TRIAL_LENIENT),
        )
        // 同刻按陈旧拒（戳精度不对称宁可保守——isArtifactFresh 严格大于）
        h.api.headSongArtifactHandler = { _, _, _ -> "W/\"2048-1577836800000\"" }
        assertIs<ServerArtifactProber.ArtifactVerdict.Absent>(
            p.probe("123", ServerArtifactProber.ArtifactProbeMode.DOWNLOAD_STRICT),
        )
    }

    @Test
    fun `Bound floor 对账 - HEAD 404-无etag-坏形同归 Absent`() = runTest {
        val h = newHarness { boundHit("2020-01-01 00:00:00") }
        val p = h.prober()
        h.api.songDownloadStatusHandler = { readyStatus(5L) }
        h.api.headSongArtifactHandler = { _, _, _ -> null }
        assertIs<ServerArtifactProber.ArtifactVerdict.Absent>(
            p.probe("123", ServerArtifactProber.ArtifactProbeMode.TRIAL_LENIENT),
        )
        h.api.headSongArtifactHandler = { _, _, _ -> error("404") }
        assertIs<ServerArtifactProber.ArtifactVerdict.Absent>(
            p.probe("123", ServerArtifactProber.ArtifactProbeMode.TRIAL_LENIENT),
        )
        h.api.headSongArtifactHandler = { _, _, _ -> "not-an-etag" }
        assertIs<ServerArtifactProber.ArtifactVerdict.Absent>(
            p.probe("123", ServerArtifactProber.ArtifactProbeMode.TRIAL_LENIENT),
        )
    }

    @Test
    fun `Bound floor 存活时 Failed 判决仍走对账径（墓碑证据）`() = runTest {
        // 先 Bound 立 floor，再 Failed（429 窗口）——floor>0 使 bound 成立，
        // 两腿同走 HEAD 对账而非 lenient 放行
        var phase = 0
        val h = newHarness { if (phase == 0) boundHit("2020-01-01 00:00:00") else ManualProbe.Failed(false) }
        val p = h.prober()
        h.api.songDownloadStatusHandler = { readyStatus(5L) }
        h.api.headSongArtifactHandler = { _, _, _ -> "W/\"2048-1600000000000\"" }
        assertIs<ServerArtifactProber.ArtifactVerdict.Ready>(
            p.probe("123", ServerArtifactProber.ArtifactProbeMode.TRIAL_LENIENT),
        )
        phase = 1
        h.now += ServerArtifactProber.BINDING_TTL_MS + 1      // 逐出 Bound 缓存逼重探
        assertIs<ServerArtifactProber.ArtifactVerdict.Ready>(  // Failed+floor>0 → bound 径 HEAD 新鲜
            p.probe("123", ServerArtifactProber.ArtifactProbeMode.TRIAL_LENIENT),
        )
        h.now += ServerArtifactProber.FAILED_SOFT_TTL_MS + 1   // Failed 软 TTL 后重探
        h.api.headSongArtifactHandler = { _, _, _ -> "W/\"2048-1000\"" }   // 陈旧
        assertIs<ServerArtifactProber.ArtifactVerdict.Absent>(
            p.probe("123", ServerArtifactProber.ArtifactProbeMode.DOWNLOAD_STRICT),
        )
    }

    @Test
    fun `unbind 墓碑 - NotBound 后 floor 仍按绑定时代对账`() = runTest {
        // 换源序列：Bound(t0) → unbind → NotBound——墓碑 floor 使
        // 「绑定时代旧工件」仍判陈旧，不靠 invalidate 清 floor
        var bound = true
        val h = newHarness { if (bound) boundHit("2020-01-01 00:00:00") else ManualProbe.NotBound }
        val p = h.prober()
        h.api.songDownloadStatusHandler = { readyStatus(5L) }
        h.api.headSongArtifactHandler = { _, _, _ -> "W/\"2048-1000\"" }  // 绑定时代工件
        assertIs<ServerArtifactProber.ArtifactVerdict.Absent>(
            p.probe("123", ServerArtifactProber.ArtifactProbeMode.TRIAL_LENIENT),
        )
        bound = false                          // 模拟 unbind（新 probe 得 NotBound）
        p.invalidate("123")                    // app 内换源挂钩：verdict 逐出、floor 保留
        // 墓碑在 → 仍走 HEAD 对账：绑定时代工件判陈旧
        assertIs<ServerArtifactProber.ArtifactVerdict.Absent>(
            p.probe("123", ServerArtifactProber.ArtifactProbeMode.TRIAL_LENIENT),
        )
        assertTrue(h.api.calls.any { it.startsWith("headSongArtifact") })
    }

    // ── verdict TTL / host 标签 / 逐出 ──

    @Test
    fun `verdict TTL - NotBound-Bound 缓存 5min 内复用`() = runTest {
        val h = newHarness()
        val p = h.prober()
        h.api.songDownloadStatusHandler = { readyStatus(1L) }
        p.probe("123", ServerArtifactProber.ArtifactProbeMode.TRIAL_LENIENT)
        h.now += ServerArtifactProber.BINDING_TTL_MS - 1
        p.probe("123", ServerArtifactProber.ArtifactProbeMode.TRIAL_LENIENT)
        assertEquals(1, h.probeCalls)              // TTL 内复用
        h.now += 2                                  // 越 5min
        p.probe("123", ServerArtifactProber.ArtifactProbeMode.TRIAL_LENIENT)
        assertEquals(2, h.probeCalls)
    }

    @Test
    fun `host 标签 - 切服后 verdict 不串新服`() = runTest {
        val h = newHarness()
        val p = h.prober()
        h.api.songDownloadStatusHandler = { readyStatus(1L) }
        p.probe("123", ServerArtifactProber.ArtifactProbeMode.TRIAL_LENIENT)
        assertEquals(1, h.probeCalls)
        h.provider.url = "http://other.local/"       // 换服——host 键段变更
        p.probe("123", ServerArtifactProber.ArtifactProbeMode.TRIAL_LENIENT)
        assertEquals(2, h.probeCalls)                // 旧服判决不串：重取绑定
    }

    @Test
    fun `invalidate-forget 逐 verdict 保 floor`() = runTest {
        var bound = true
        val h = newHarness { if (bound) boundHit("2020-01-01 00:00:00") else ManualProbe.NotBound }
        val p = h.prober()
        h.api.songDownloadStatusHandler = { readyStatus(1L) }
        h.api.headSongArtifactHandler = { _, _, _ -> "W/\"2048-1600000000000\"" }
        p.probe("123", ServerArtifactProber.ArtifactProbeMode.DOWNLOAD_STRICT)
        assertEquals(1, h.probeCalls)
        p.forget("123")                              // runner /file 404 钩——verdict 逐出
        p.probe("123", ServerArtifactProber.ArtifactProbeMode.TRIAL_LENIENT)
        assertEquals(2, h.probeCalls)                // 重取绑定判决
        bound = false
        p.invalidate("123")                          // 换源钩——verdict 再逐、floor 墓碑保留
        assertIs<ServerArtifactProber.ArtifactVerdict.Ready>(   // bound 径：HEAD 新鲜照供
            p.probe("123", ServerArtifactProber.ArtifactProbeMode.TRIAL_LENIENT),
        )
        assertEquals(3, h.probeCalls)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `invalidate 在途窗 - 在途 probe 携回的前判决弃写不落缓存（次探重发）`() = runTest {
        // verdictSeq 世代闸：bindings.probe 挂起期 invalidate 推进世代——
        // 放行后携回的前判决按快照比对弃写；无闸则落缓存、次探 TTL 内复用=1
        val gate = CompletableDeferred<Unit>()
        val h = newHarness { gate.await(); ManualProbe.NotBound }
        val p = h.prober()
        h.api.songDownloadStatusHandler = { readyStatus(1L) }
        val inFlight = async {
            p.probe("123", ServerArtifactProber.ArtifactProbeMode.TRIAL_LENIENT)
        }
        runCurrent()                                   // 推进至 bindings.probe 挂起点
        p.invalidate("123")                            // 换源窗——世代推进
        gate.complete(Unit)                            // 放行在途探测
        // 当次判决照常返回调用方（TRIAL NotBound→Ready 免 HEAD）——弃写的只是缓存回填
        assertIs<ServerArtifactProber.ArtifactVerdict.Ready>(inFlight.await())
        assertEquals(1, h.probeCalls)
        p.probe("123", ServerArtifactProber.ArtifactProbeMode.TRIAL_LENIENT)
        assertEquals(2, h.probeCalls)                  // 前判决未落缓存——次探重发 bindings
    }

    // ── floor 戳钳制 ──

    @Test
    fun `未来戳不计 floor - Bound 判决仍走 bound 径`() = runTest {
        // updatedAt 超 now+5min（服务端钟疯快）→ floor 不立；kind=BOUND 仍 bound →
        // HEAD 对账，floor=0 时凡可解析戳即新鲜（artifactMs>0 恒成立）
        val h = newHarness { boundHit("2999-01-01 00:00:00") }
        val p = h.prober()
        h.api.songDownloadStatusHandler = { readyStatus(1L) }
        h.api.headSongArtifactHandler = { _, _, _ -> "W/\"2048-1000\"" }
        assertIs<ServerArtifactProber.ArtifactVerdict.Ready>(
            p.probe("123", ServerArtifactProber.ArtifactProbeMode.TRIAL_LENIENT),
        )
    }

    @Test
    fun `updatedAt 坏形解析败 - floor 不立 Bound 径照走`() = runTest {
        val h = newHarness { boundHit("garbage-stamp") }
        val p = h.prober()
        h.api.songDownloadStatusHandler = { readyStatus(1L) }
        h.api.headSongArtifactHandler = { _, _, _ -> "W/\"2048-1000\"" }
        assertIs<ServerArtifactProber.ArtifactVerdict.Ready>(
            p.probe("123", ServerArtifactProber.ArtifactProbeMode.TRIAL_LENIENT),
        )
        h.api.headSongArtifactHandler = { _, _, _ -> error("HEAD 败") }
        assertIs<ServerArtifactProber.ArtifactVerdict.Absent>(   // bound 径 HEAD 败 → 拒
            p.probe("123", ServerArtifactProber.ArtifactProbeMode.TRIAL_LENIENT),
        )
    }

    // ── ETag 解析与 fresh 判定（纯函数面）──

    @Test
    fun `parseArtifactEtagMs - 弱 tag-强 tag-浮点戳-坏形`() {
        assertEquals(1700000000000L, parseArtifactEtagMs("W/\"2048-1700000000000\""))
        assertEquals(1700000000000L, parseArtifactEtagMs("\"2048-1700000000000\""))   // 强 tag 宽收
        assertEquals(1700000000000L, parseArtifactEtagMs("W/\"2048-1700000000000.9\"")) // 浮点 mtime 取整
        assertEquals(0L, parseArtifactEtagMs("W/\"2048-0\""))
        listOf(null, "", "garbage", "W/\"\"", "W/\"2048-\"", "W/\"-123\"", "W/\"abc-123\"",
            "W/\"2048-x\"", "W/2048-1700000000000", "\"2048-1700000000000")
            .forEach { assertNull(parseArtifactEtagMs(it), "应拒: $it") }
    }

    @Test
    fun `isArtifactFresh - 严格大于 floor`() {
        assertTrue(isArtifactFresh(1001, 1000))
        assertTrue(!isArtifactFresh(1000, 1000))
        assertTrue(!isArtifactFresh(999, 1000))
        assertTrue(isArtifactFresh(1, 0))
    }

    // ── 预算与 CE ──

    @Test
    fun `4s 探测预算 - status 挂死归 Absent`() = runTest {
        val h = newHarness()
        val p = h.prober()
        h.api.songDownloadStatusHandler = { awaitCancellation() }
        assertIs<ServerArtifactProber.ArtifactVerdict.Absent>(
            p.probe("123", ServerArtifactProber.ArtifactProbeMode.TRIAL_LENIENT),
        )
    }

    @Test
    fun `探测 CE 传播不吞`() = runTest {
        val h = newHarness()
        val p = h.prober()
        h.api.songDownloadStatusHandler = { throw CancellationException("cancel") }
        val e = runCatching {
            p.probe("123", ServerArtifactProber.ArtifactProbeMode.TRIAL_LENIENT)
        }.exceptionOrNull()
        assertIs<CancellationException>(e)
    }
}
