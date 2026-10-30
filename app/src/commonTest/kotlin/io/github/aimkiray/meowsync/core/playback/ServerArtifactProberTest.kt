package io.github.aimkiray.meowsync.core.playback

import io.github.aimkiray.meowsync.core.data.SettingsRepository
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

    private fun readyStatus(plId: Long = 7L, audioBitrate: Long? = null, audioFormat: String? = null) =
        SongDownloadStatusResponse(
            200,
            SongDownloadStatus(
                audioReady = true,
                audioPlaylistId = plId,
                audioBitrate = audioBitrate,
                audioFormat = audioFormat,
            ),
        )

    private fun boundHit(updatedAt: String?) =
        ManualProbe.Bound(UnlockManualHit(source = "netease", mediaId = "1", updatedAt = updatedAt))

    private class Harness(
        val api: FakeMeowSyncApi,
        val provider: FakeServerUrlProvider,
        val settings: SettingsRepository,
        var probeCalls: Int,
        var probeHandler: suspend (String) -> ManualProbe,
        var now: Long,
        val audioDecodable: (String) -> Boolean = ::platformAudioArtifactDecodable,
    ) {
        fun prober(): ServerArtifactProber = ServerArtifactProber(
            api = api,
            bindings = ManualBindingProbe { id -> probeCalls++; probeHandler(id) },
            serverUrlProvider = provider,
            settings = settings,
            clock = { now },
            audioDecodable = audioDecodable,
        )
    }

    // settings 居首——probeHandler 保末位让 `newHarness { ... }` trailing lambda 不破
    private fun newHarness(
        settings: SettingsRepository = testSettingsRepository(),
        audioDecodable: (String) -> Boolean = ::platformAudioArtifactDecodable,
        probeHandler: suspend (String) -> ManualProbe = { ManualProbe.NotBound },
    ): Harness {
        val api = FakeMeowSyncApi()
        // 现实基准钟：sqlite updatedAt（秒精度 UTC 文本）须落于 now±FUTURE_SKEW_MS
        // 内才计 floor——零钟会让一切现实戳被判「未来戳」拒收
        return Harness(
            api,
            FakeServerUrlProvider("http://srv.local/"),
            settings,
            0,
            probeHandler,
            1_600_000_000_000L,
            audioDecodable,
        )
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
    fun `host标签 - 同host异端口不同实例 verdict不串`() = runTest {
        // M-1 钉测：键段升级为 host:port（对齐 healer healKey 实例口径）——
        // 同 host 异端口是不同服务实例，旧实例 verdict 不得 TTL 内复用
        val h = newHarness()
        val p = h.prober()
        h.api.songDownloadStatusHandler = { readyStatus(1L) }
        p.probe("123", ServerArtifactProber.ArtifactProbeMode.TRIAL_LENIENT)
        assertEquals(1, h.probeCalls)
        h.provider.url = "http://srv.local:8080/"      // 同 host 异端口——实例段变更
        p.probe("123", ServerArtifactProber.ArtifactProbeMode.TRIAL_LENIENT)
        assertEquals(2, h.probeCalls)                  // 旧实例判决不串：重取绑定
    }

    @Test
    fun `host标签 - 同host异端口 floor墓碑不串实例`() = runTest {
        // M-1 钉测 floor 表同键径：实例 A Bound 立墓碑 floor；切实例 B（同
        // host 异端口）后 floor 不串——NotBound 判决下绑定时代旧工件不再按
        // 陈旧拒（floor 是绑定证据，随实例粒度隔离）
        var bound = true
        val h = newHarness { if (bound) boundHit("2020-01-01 00:00:00") else ManualProbe.NotBound }
        val p = h.prober()
        h.api.songDownloadStatusHandler = { readyStatus(5L) }
        h.api.headSongArtifactHandler = { _, _, _ -> "W/\"2048-1000\"" }   // 绑定时代工件
        assertIs<ServerArtifactProber.ArtifactVerdict.Absent>(
            p.probe("123", ServerArtifactProber.ArtifactProbeMode.TRIAL_LENIENT),
        )
        h.provider.url = "http://srv.local:8080/"      // 切实例——同 host 异端口
        bound = false
        assertIs<ServerArtifactProber.ArtifactVerdict.Ready>(
            p.probe("123", ServerArtifactProber.ArtifactProbeMode.TRIAL_LENIENT),
        )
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
    fun `invalidate 在途窗 - 携回前判决降 Absent 且弃写不落缓存（次探重发）`() = runTest {
        // verdictSeq 世代闸双段（status-enrich §2 在途宽放窗收口）：
        // bindings.probe 挂起期 invalidate 推进世代——①携回前判决按快照
        // 比对弃写（无写闸则落缓存、次探 TTL 内复用=1）；②返回点复核把
        // 当次 Ready 降 Absent（前语境证据不得供件，代价仅次探重发）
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
        // 前判决不再返回调用方——降 Absent（旧实现此处返 TRIAL Ready=单饮窗）
        assertIs<ServerArtifactProber.ArtifactVerdict.Absent>(inFlight.await())
        assertEquals(1, h.probeCalls)
        // 次探拿新世代权威判决——bindings 重发且 NotBound→TRIAL Ready 照供
        assertIs<ServerArtifactProber.ArtifactVerdict.Ready>(
            p.probe("123", ServerArtifactProber.ArtifactProbeMode.TRIAL_LENIENT),
        )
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

    // ── status-enrich 单发塌缩径（sole-spec §2）──
    // etag 在场=新服务端铁证：manual+HEAD 全省；boundUpdatedAt null=权威未绑定；
    // floor=max(墓碑, boundUpdatedAt)；分腿/新鲜度闸语义不变。

    /** status-enrich 回包构造——三字段全在场的新服务端面（br-gate 批次再增 audioBitrate，格式闸再增 audioFormat） */
    private fun enrichedStatus(
        plId: Long = 7L,
        etag: String? = "W/\"2048-1700000000000\"",
        boundUpdatedAt: Long? = null,
        artifactAt: Double? = 1700000000000.0,
        audioBitrate: Long? = null,
        audioFormat: String? = null,
    ) = SongDownloadStatusResponse(
        200,
        SongDownloadStatus(
            audioReady = true,
            audioPlaylistId = plId,
            audioArtifactAt = artifactAt,
            audioEtag = etag,
            boundUpdatedAt = boundUpdatedAt,
            audioBitrate = audioBitrate,
            audioFormat = audioFormat,
        ),
    )

    @Test
    fun `塌缩径 - etag在场单发判决 免manual免HEAD 两腿同Ready携etag`() = runTest {
        val h = newHarness { error("塌缩径不应打 manual") }
        val p = h.prober()
        // 绑定戳 2020-01-01 < 工件戳 1700000000000 → bound 且新鲜
        h.api.songDownloadStatusHandler = {
            enrichedStatus(plId = 42L, boundUpdatedAt = 1577836800000L)
        }
        h.api.headSongArtifactHandler = { _, _, _ -> error("塌缩径不应打 HEAD") }
        listOf(
            ServerArtifactProber.ArtifactProbeMode.TRIAL_LENIENT,
            ServerArtifactProber.ArtifactProbeMode.DOWNLOAD_STRICT,
        ).forEach { mode ->
            val v = p.probe("123", mode)
            assertIs<ServerArtifactProber.ArtifactVerdict.Ready>(v)
            assertEquals(42L, v.audioPlaylistId)
            assertEquals("W/\"2048-1700000000000\"", v.etag)   // status etag 直用
        }
        assertEquals(0, h.probeCalls)
        assertTrue(h.api.calls.none { it.startsWith("headSongArtifact") })
        assertEquals(2, h.api.calls.count { it.startsWith("songDownloadStatus") })
    }

    @Test
    fun `塌缩径 - boundUpdatedAt=null 权威未绑定 TRIAL直供 STRICT携etag`() = runTest {
        val h = newHarness { error("塌缩径不应打 manual") }
        val p = h.prober()
        h.api.songDownloadStatusHandler = { enrichedStatus(plId = 9L, boundUpdatedAt = null) }
        h.api.headSongArtifactHandler = { _, _, _ -> error("塌缩径不应打 HEAD") }
        val trial = p.probe("123", ServerArtifactProber.ArtifactProbeMode.TRIAL_LENIENT)
        assertEquals(9L, (trial as ServerArtifactProber.ArtifactVerdict.Ready).audioPlaylistId)
        assertNull(trial.etag)                               // 试听腿同旧径免证据形态
        val strict = p.probe("123", ServerArtifactProber.ArtifactProbeMode.DOWNLOAD_STRICT)
        assertEquals(
            "W/\"2048-1700000000000\"",
            (strict as ServerArtifactProber.ArtifactVerdict.Ready).etag,
        )                                                  // 严格腿 etag 已在场免 HEAD
        assertEquals(0, h.probeCalls)
        assertTrue(h.api.calls.none { it.startsWith("headSongArtifact") })
    }

    @Test
    fun `塌缩径 - 工件戳不晚于绑定戳判陈旧 两腿同Absent`() = runTest {
        val h = newHarness()
        val p = h.prober()
        // boundUpdatedAt=2020-01-01 合法绑定戳 > 工件戳 1000 → 陈旧
        //（戳须落 now±skew 内才立 floor——须用过去戳；artifactMs 取 etag
        // 解析故让 etag 携旧戳，artifactAt 仅备援）
        h.api.songDownloadStatusHandler = {
            enrichedStatus(
                plId = 5L,
                etag = "W/\"2048-1000\"",
                boundUpdatedAt = 1577836800000L,
                artifactAt = 1000.0,
            )
        }
        h.api.headSongArtifactHandler = { _, _, _ -> error("塌缩径不应打 HEAD") }
        assertIs<ServerArtifactProber.ArtifactVerdict.Absent>(
            p.probe("123", ServerArtifactProber.ArtifactProbeMode.TRIAL_LENIENT),
        )
        assertIs<ServerArtifactProber.ArtifactVerdict.Absent>(
            p.probe("123", ServerArtifactProber.ArtifactProbeMode.DOWNLOAD_STRICT),
        )
        assertEquals(0, h.probeCalls)
    }

    @Test
    fun `塌缩径 - 墓碑floor保留 status报未绑定仍按绑定时代陈旧拒`() = runTest {
        // 先旧径 Bound 立墓碑 floor（1577836800000），再切塌缩径报未绑定+
        // 绑定时代旧工件（mtime 1000 < floor）→ 仍按陈旧拒（墓碑语义跨径成立）
        var enriched = false
        val h = newHarness { boundHit("2020-01-01 00:00:00") }
        val p = h.prober()
        h.api.songDownloadStatusHandler = {
            if (enriched) {
                enrichedStatus(plId = 5L, etag = "W/\"2048-1000\"", boundUpdatedAt = null, artifactAt = 1000.0)
            } else {
                readyStatus(5L)
            }
        }
        h.api.headSongArtifactHandler = { _, _, _ -> "W/\"2048-1000\"" }   // 旧径 HEAD 亦陈旧
        assertIs<ServerArtifactProber.ArtifactVerdict.Absent>(
            p.probe("123", ServerArtifactProber.ArtifactProbeMode.TRIAL_LENIENT),
        )
        assertEquals(1, h.probeCalls)                  // 旧径 Bound 落 floor
        enriched = true
        assertIs<ServerArtifactProber.ArtifactVerdict.Absent>(   // 墓碑 floor 罩住塌缩径
            p.probe("123", ServerArtifactProber.ArtifactProbeMode.TRIAL_LENIENT),
        )
        assertEquals(1, h.probeCalls)                  // 塌缩径不重打 manual
    }

    @Test
    fun `塌缩径 - boundUpdatedAt未来戳不立floor bound身份仍在按floor0放行`() = runTest {
        // 服务端钟疯快戳（超 now+5min）→ 不立 floor；boundUpdatedAt 在场
        // 仍算 bound → floor=0 时凡可解析工件戳即新鲜（对齐旧径
        // kind==BOUND 而 floor 不立的分支语义）
        val h = newHarness { error("塌缩径不应打 manual") }
        val p = h.prober()
        h.api.songDownloadStatusHandler = {
            enrichedStatus(plId = 1L, boundUpdatedAt = h.now + ServerArtifactProber.FAILED_SOFT_TTL_MS * 10)
        }
        assertIs<ServerArtifactProber.ArtifactVerdict.Ready>(
            p.probe("123", ServerArtifactProber.ArtifactProbeMode.TRIAL_LENIENT),
        )
    }

    @Test
    fun `塌缩径 - etag坏形以audioArtifactAt备援 两源皆缺归Absent`() = runTest {
        val h = newHarness()
        val p = h.prober()
        // etag 坏形但 artifactAt 在场且晚于绑定戳 → 备援判新鲜照供
        //（浮点戳 1700000000000.9 顺带钉消费点 ?.toLong() 截断归一）
        h.api.songDownloadStatusHandler = {
            enrichedStatus(
                plId = 3L,
                etag = "not-an-etag",
                boundUpdatedAt = 1577836800000L,
                artifactAt = 1700000000000.9,
            )
        }
        val v = p.probe("123", ServerArtifactProber.ArtifactProbeMode.DOWNLOAD_STRICT)
        assertIs<ServerArtifactProber.ArtifactVerdict.Ready>(v)
        assertEquals("not-an-etag", v.etag)            // srcTag 桶键=原文（不透明键即足）
        // 两源皆缺（etag 坏形 + artifactAt 缺席）→ Absent
        h.api.songDownloadStatusHandler = {
            enrichedStatus(plId = 3L, etag = "not-an-etag", boundUpdatedAt = 1577836800000L, artifactAt = null)
        }
        assertIs<ServerArtifactProber.ArtifactVerdict.Absent>(
            p.probe("456", ServerArtifactProber.ArtifactProbeMode.DOWNLOAD_STRICT),
        )
    }

    @Test
    fun `字段缺回落 - etag缺场走manual加HEAD旧径`() = runTest {
        // 版本倾斜：三字段全缺=旧服务端——判流逐字同 enrich 前
        //（existing 矩阵的 readyStatus 三字段全缺本就在钉回落径，此钉显式计数面）
        val h = newHarness { boundHit("2020-01-01 00:00:00") }
        val p = h.prober()
        h.api.songDownloadStatusHandler = { readyStatus(5L) }   // 无 enrich 字段
        h.api.headSongArtifactHandler = { _, _, _ -> "W/\"2048-1600000000000\"" }
        assertIs<ServerArtifactProber.ArtifactVerdict.Ready>(
            p.probe("123", ServerArtifactProber.ArtifactProbeMode.TRIAL_LENIENT),
        )
        assertEquals(1, h.probeCalls)                          // manual 打了
        assertTrue(h.api.calls.any { it.startsWith("headSongArtifact") })  // HEAD 打了
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `塌缩径 - 在途invalidate降Absent 且floor弃写`() = runTest {
        // status 挂起期 invalidate 推进世代——携回的 enrich 证据属前语境：
        // 判决降 Absent；boundUpdatedAt 不落 floor 表（次探墓碑不存在→NotBound 放行钉）
        val gate = CompletableDeferred<Unit>()
        val h = newHarness { error("塌缩径不应打 manual") }
        val p = h.prober()
        h.api.songDownloadStatusHandler = {
            gate.await()
            enrichedStatus(plId = 2L, boundUpdatedAt = 1577836800000L, artifactAt = 1000.0)
        }
        val inFlight = async {
            p.probe("123", ServerArtifactProber.ArtifactProbeMode.TRIAL_LENIENT)
        }
        runCurrent()
        p.invalidate("123")                                    // 世代推进（在途窗）
        gate.complete(Unit)
        assertIs<ServerArtifactProber.ArtifactVerdict.Absent>(inFlight.await())
        // floor 弃写钉：次探同包（工件戳<前次绑定戳）——若前次 floor 落账会判
        // 陈旧 Absent；未落则 boundUpdatedAt 重取仍判陈旧——改用 boundUpdatedAt=null
        // 区分：floor 若残留 1577836800000 则 1000 仍陈旧；无残留则未绑定直供
        h.api.songDownloadStatusHandler = {
            enrichedStatus(plId = 2L, boundUpdatedAt = null, artifactAt = 1000.0)
        }
        assertIs<ServerArtifactProber.ArtifactVerdict.Ready>(
            p.probe("123", ServerArtifactProber.ArtifactProbeMode.TRIAL_LENIENT),
        )
    }

    // ── br-gate 质量闸（spec-br-gate §app 侧）──
    // Ready 出口塌缩+legacy 两径同罩：audioBitrate 在场且 < 闸基线 → Absent；
    // ==null（存量行/旧服务端）放行。闸基线 = settings.audioQuality 探测径
    // 起点顶层快照（netease 直用请求档、qq 经 qqEffectiveBitRate 映射有效
    // 履约档——其余 id 置 0 闸恒放行）。
    // verdict/floor 两表是 br 无关的绑定证据面——键不含 br 段，切档后次探
    // 即生效（缓存判决不携码率语义，status 每发重取）。

    @Test
    fun `br-gate 塌缩径 - 低质工件两腿同Absent`() = runTest {
        // 默认空偏好 = QUALITY_HIGH(320000)；status 报 STANDARD(192000) 工件 → 弃
        val h = newHarness { error("塌缩径不应打 manual") }
        val p = h.prober()
        h.api.songDownloadStatusHandler = {
            enrichedStatus(plId = 5L, audioBitrate = SettingsRepository.QUALITY_STANDARD.toLong())
        }
        listOf(
            ServerArtifactProber.ArtifactProbeMode.TRIAL_LENIENT,
            ServerArtifactProber.ArtifactProbeMode.DOWNLOAD_STRICT,
        ).forEach { mode ->
            assertIs<ServerArtifactProber.ArtifactVerdict.Absent>(p.probe("123", mode), "$mode 应弃")
        }
        assertEquals(0, h.probeCalls)
    }

    @Test
    fun `br-gate 塌缩径 - 等档与超档工件照供`() = runTest {
        val h = newHarness { error("塌缩径不应打 manual") }
        val p = h.prober()
        h.api.songDownloadStatusHandler = {
            enrichedStatus(plId = 5L, audioBitrate = SettingsRepository.QUALITY_HIGH.toLong())
        }
        val strict = p.probe("123", ServerArtifactProber.ArtifactProbeMode.DOWNLOAD_STRICT)
        assertIs<ServerArtifactProber.ArtifactVerdict.Ready>(strict)
        assertEquals("W/\"2048-1700000000000\"", strict.etag)      // 等档不判低
        h.api.songDownloadStatusHandler = { enrichedStatus(plId = 5L, audioBitrate = 999_999L) }
        assertIs<ServerArtifactProber.ArtifactVerdict.Ready>(      // 超档照供
            p.probe("123", ServerArtifactProber.ArtifactProbeMode.TRIAL_LENIENT),
        )
    }

    @Test
    fun `br-gate legacy径 - 低质工件两腿同罩Absent`() = runTest {
        // enrich 域全缺 → legacy manual+HEAD 径；TRIAL NotBound 放行 Ready 亦被闸降
        val h = newHarness()
        val p = h.prober()
        h.api.songDownloadStatusHandler = {
            readyStatus(5L, audioBitrate = SettingsRepository.QUALITY_STANDARD.toLong())
        }
        assertIs<ServerArtifactProber.ArtifactVerdict.Absent>(
            p.probe("123", ServerArtifactProber.ArtifactProbeMode.TRIAL_LENIENT),
        )
        h.api.headSongArtifactHandler = { _, _, _ -> "W/\"2048-1600000000000\"" }
        assertIs<ServerArtifactProber.ArtifactVerdict.Absent>(
            p.probe("123", ServerArtifactProber.ArtifactProbeMode.DOWNLOAD_STRICT),
        )
        assertEquals(1, h.probeCalls)              // 绑定判决 TTL 内复用
    }

    @Test
    fun `br-gate - audioBitrate=null 存量档放行 两腿同Ready`() = runTest {
        // 存量行/旧服务端无码率证据 → 不降级（spec：避免老档集体失效）
        val h = newHarness { error("塌缩径不应打 manual") }
        val p = h.prober()
        h.api.songDownloadStatusHandler = { enrichedStatus(plId = 9L, audioBitrate = null) }
        listOf(
            ServerArtifactProber.ArtifactProbeMode.TRIAL_LENIENT,
            ServerArtifactProber.ArtifactProbeMode.DOWNLOAD_STRICT,
        ).forEach { mode ->
            assertIs<ServerArtifactProber.ArtifactVerdict.Ready>(p.probe("123", mode), "$mode 应供")
        }
    }

    @Test
    fun `br-gate - 切档后重探生效 verdict缓存不携br键段`() = runTest {
        // STANDARD 档下等码率工件供 → 切 HIGH 后次探即弃；legacy 径绑定判决
        // 缓存（NotBound TTL 内复用，probeCalls 不增）不影响闸——verdict 表是
        // br 无关绑定证据，键无需 br 段（spec 评估结论：不改键）
        val settings = testSettingsRepository()
        settings.setAudioQuality(SettingsRepository.QUALITY_STANDARD)
        val h = newHarness(settings = settings)
        val p = h.prober()
        h.api.songDownloadStatusHandler = {
            readyStatus(5L, audioBitrate = SettingsRepository.QUALITY_STANDARD.toLong())
        }
        assertIs<ServerArtifactProber.ArtifactVerdict.Ready>(
            p.probe("123", ServerArtifactProber.ArtifactProbeMode.TRIAL_LENIENT),
        )
        assertEquals(1, h.probeCalls)
        settings.setAudioQuality(SettingsRepository.QUALITY_HIGH)
        assertIs<ServerArtifactProber.ArtifactVerdict.Absent>(   // 等码率工件对高档已低质
            p.probe("123", ServerArtifactProber.ArtifactProbeMode.TRIAL_LENIENT),
        )
        assertEquals(1, h.probeCalls)              // 判决缓存复用——br 不入键
        settings.setAudioQuality(SettingsRepository.QUALITY_STANDARD)
        assertIs<ServerArtifactProber.ArtifactVerdict.Ready>(    // 降档回切照供
            p.probe("123", ServerArtifactProber.ArtifactProbeMode.TRIAL_LENIENT),
        )
    }

    @Test
    fun `br-gate - 非netease-qq域 br=0 闸恒放行`() = runTest {
        // bv_/yt_ 无码率档语义：极低下报也不弃（否则 HIGH 档下外源工件全灭，
        // 工件短路对该域形同虚设）
        val h = newHarness { error("塌缩径不应打 manual") }
        val p = h.prober()
        h.api.songDownloadStatusHandler = { enrichedStatus(plId = 3L, audioBitrate = 1L) }
        assertIs<ServerArtifactProber.ArtifactVerdict.Ready>(
            p.probe("bv_BV1ab_p2", ServerArtifactProber.ArtifactProbeMode.TRIAL_LENIENT),
        )
        assertIs<ServerArtifactProber.ArtifactVerdict.Ready>(
            p.probe("yt_abcdefghij", ServerArtifactProber.ArtifactProbeMode.DOWNLOAD_STRICT),
        )
    }

    @Test
    fun `br-gate qq域 - STANDARD闸基线=履约顶档M500_128k 等档供低质弃`() = runTest {
        // 服务端 qqLadderFor(192000)=['M500','C400']——STANDARD 期 qq 履约
        // 上限 M500=128000；请求档 192000 直用作基线会把一切 qq 工件
        // （≤128000）100% 误弃（本钉防回归）——闸基线须取有效履约档
        val settings = testSettingsRepository()
        settings.setAudioQuality(SettingsRepository.QUALITY_STANDARD)
        val h = newHarness(settings = settings) { error("塌缩径不应打 manual") }
        val p = h.prober()
        h.api.songDownloadStatusHandler = { enrichedStatus(plId = 5L, audioBitrate = 128_000L) }
        assertIs<ServerArtifactProber.ArtifactVerdict.Ready>(
            p.probe("qq_001abc", ServerArtifactProber.ArtifactProbeMode.TRIAL_LENIENT),
        )                                                  // M500 等档照供
        h.api.songDownloadStatusHandler = { enrichedStatus(plId = 5L, audioBitrate = 96_000L) }
        assertIs<ServerArtifactProber.ArtifactVerdict.Absent>(
            p.probe("qq_001abc", ServerArtifactProber.ArtifactProbeMode.DOWNLOAD_STRICT),
        )                                                  // C400 低质弃
        assertEquals(0, h.probeCalls)
    }

    @Test
    fun `br-gate qq域 - HIGH闸基线=M800_320k M500履约仍低质弃`() = runTest {
        // HIGH → BEST_LADDER 顶定码率档 M800=320000；M500(128k) 履约对高档
        // 基线仍低质 → 弃回落原链（同 netease 高档闸口径）；空偏好=HIGH
        val h = newHarness { error("塌缩径不应打 manual") }
        val p = h.prober()
        h.api.songDownloadStatusHandler = { enrichedStatus(plId = 5L, audioBitrate = 128_000L) }
        assertIs<ServerArtifactProber.ArtifactVerdict.Absent>(
            p.probe("qq_001abc", ServerArtifactProber.ArtifactProbeMode.TRIAL_LENIENT),
        )
        assertIs<ServerArtifactProber.ArtifactVerdict.Absent>(
            p.probe("qq_001abc", ServerArtifactProber.ArtifactProbeMode.DOWNLOAD_STRICT),
        )
        assertEquals(0, h.probeCalls)
    }

    @Test
    fun `qqEffectiveBitRate - 请求档映射有效履约档`() {
        assertEquals(320_000, qqEffectiveBitRate(320_000))   // HIGH→M800（BEST_LADDER 顶定码率档）
        assertEquals(128_000, qqEffectiveBitRate(192_000))   // STANDARD→M500（短梯履约顶档）
        assertEquals(128_000, qqEffectiveBitRate(0))         // 非档值同归短梯口径
        assertEquals(320_000, qqEffectiveBitRate(999_999))   // 超档请求仍归 M800 基线
    }

    @Test
    fun `isArtifactBelowQuality - null放行 低弃 等供 0档恒放行`() {
        assertTrue(!isArtifactBelowQuality(null, 320000))
        assertTrue(isArtifactBelowQuality(192000, 320000))
        assertTrue(isArtifactBelowQuality(191999, 192000))
        assertTrue(!isArtifactBelowQuality(192000, 192000))   // 等档不判低
        assertTrue(!isArtifactBelowQuality(320000, 192000))
        assertTrue(!isArtifactBelowQuality(1, 0))             // 非音质域 br=0 恒放行
    }

    // ── 格式闸（artifact-format-gate）──
    // 注入 `audioDecodable = { it != "webm" }` 模拟 iOS 白名单闸：status 携
    // audioFormat 在场且平台不可解 → 两腿同 Absent；m4a 放行、null（旧服务
    // 端/stat 读败域缺）放行——无证据不降级同 audioBitrate 口径。缺省参
    // 走 `::platformAudioArtifactDecodable` 平台 actual（android 恒放行）。

    @Test
    fun `格式闸 塌缩径 - webm不可解两腿同Absent`() = runTest {
        val h = newHarness(audioDecodable = { it != "webm" }) { error("塌缩径不应打 manual") }
        val p = h.prober()
        h.api.songDownloadStatusHandler = { enrichedStatus(plId = 5L, audioFormat = "webm") }
        listOf(
            ServerArtifactProber.ArtifactProbeMode.TRIAL_LENIENT,
            ServerArtifactProber.ArtifactProbeMode.DOWNLOAD_STRICT,
        ).forEach { mode ->
            assertIs<ServerArtifactProber.ArtifactVerdict.Absent>(p.probe("123", mode), "$mode 应弃")
        }
        assertEquals(0, h.probeCalls)
    }

    @Test
    fun `格式闸 塌缩bound径 - webm不可解Absent`() = runTest {
        // bound 径同罩：绑定戳+新鲜工件戳先判 Ready 再被格式闸降——闸位在
        // Ready 出口，与径别/分腿无关（绑定戳 2020 < 工件戳 1700000000000 新鲜）
        val h = newHarness(audioDecodable = { it != "webm" }) { error("塌缩径不应打 manual") }
        val p = h.prober()
        h.api.songDownloadStatusHandler = {
            enrichedStatus(plId = 5L, boundUpdatedAt = 1577836800000L, audioFormat = "webm")
        }
        assertIs<ServerArtifactProber.ArtifactVerdict.Absent>(
            p.probe("123", ServerArtifactProber.ArtifactProbeMode.TRIAL_LENIENT),
        )
    }

    @Test
    fun `格式闸 - m4a可解与audioFormat缺域两腿放行Ready`() = runTest {
        val h = newHarness(audioDecodable = { it != "webm" }) { error("塌缩径不应打 manual") }
        val p = h.prober()
        h.api.songDownloadStatusHandler = { enrichedStatus(plId = 5L, audioFormat = "m4a") }
        listOf(
            ServerArtifactProber.ArtifactProbeMode.TRIAL_LENIENT,
            ServerArtifactProber.ArtifactProbeMode.DOWNLOAD_STRICT,
        ).forEach { mode ->
            assertIs<ServerArtifactProber.ArtifactVerdict.Ready>(p.probe("123", mode), "$mode 应供")
        }
        // audioFormat==null（旧服务端/stat 读败）放行——无证据不降级
        h.api.songDownloadStatusHandler = { enrichedStatus(plId = 5L, audioFormat = null) }
        assertIs<ServerArtifactProber.ArtifactVerdict.Ready>(
            p.probe("123", ServerArtifactProber.ArtifactProbeMode.TRIAL_LENIENT),
        )
    }

    @Test
    fun `格式闸 legacy径 - webm不可解两腿同Absent`() = runTest {
        // etag 缺场 → legacy manual+HEAD 径：NotBound TRIAL 放行 Ready 与
        // strict HEAD 携回 Ready 同被闸降
        val h = newHarness(audioDecodable = { it != "webm" })
        val p = h.prober()
        h.api.songDownloadStatusHandler = { readyStatus(5L, audioFormat = "webm") }
        assertIs<ServerArtifactProber.ArtifactVerdict.Absent>(
            p.probe("123", ServerArtifactProber.ArtifactProbeMode.TRIAL_LENIENT),
        )
        h.api.headSongArtifactHandler = { _, _, _ -> "W/\"2048-1600000000000\"" }
        assertIs<ServerArtifactProber.ArtifactVerdict.Absent>(
            p.probe("123", ServerArtifactProber.ArtifactProbeMode.DOWNLOAD_STRICT),
        )
    }

    @Test
    fun `格式闸 - audioDecodable缺省走平台actual 判决与平台实现一致`() = runTest {
        // 不注入 → 构造缺省 ::platformAudioArtifactDecodable——android
        // ExoPlayer actual 恒放行（webm→Ready）；iOS AVPlayer actual 白名单
        // 外（webm→Absent）。commonTest 双端各钉本平台 actual 语义
        val h = newHarness { error("塌缩径不应打 manual") }
        val p = h.prober()
        h.api.songDownloadStatusHandler = { enrichedStatus(plId = 5L, audioFormat = "webm") }
        val v = p.probe("123", ServerArtifactProber.ArtifactProbeMode.TRIAL_LENIENT)
        if (platformAudioArtifactDecodable("webm")) {
            assertIs<ServerArtifactProber.ArtifactVerdict.Ready>(v)
        } else {
            assertIs<ServerArtifactProber.ArtifactVerdict.Absent>(v)
        }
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
