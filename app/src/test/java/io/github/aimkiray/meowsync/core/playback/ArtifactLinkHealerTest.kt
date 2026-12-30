package io.github.aimkiray.meowsync.core.playback

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import io.github.aimkiray.meowsync.core.model.SongDownloadStatus
import io.github.aimkiray.meowsync.core.model.SongDownloadStatusResponse
import io.github.aimkiray.meowsync.core.model.SongUrlItem
import io.github.aimkiray.meowsync.core.model.SongUrlResponse
import io.github.aimkiray.meowsync.core.network.MusicRepository
import io.github.aimkiray.meowsync.core.unlock.ManualBindingProbe
import io.github.aimkiray.meowsync.core.unlock.ManualProbe
import io.github.aimkiray.meowsync.core.util.JsonUtil
import java.io.IOException
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * status-enrich §4 Android `/file` 404 自愈钉测：
 *
 * - [ArtifactLinkHealer]：404+工件链判形才进自愈（`artifactTrackIdFromUrl`
 *   同源判形——file_ 集外/异端点/非 404 皆拒且不占预算）；命中 →
 *   `prober.forget` 逐判决 + `resolve(forceRefresh)` 重解携新 spec
 *   （position/key 保留）；`trackId|host` 一次性预算防环；重解失败归 null
 *   （原 404 上抛）。
 * - [ArtifactHealingDataSource]：upstream 404 → heal 钩携 spec 重放一次，
 *   重放再败原样上抛；非 InvalidResponseCodeException 不经 heal。
 *
 * Robolectric 供 `android.net.Uri` 实实现（DataSpec.uri 必需真 Uri）。
 */
@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26])
class ArtifactLinkHealerTest {

    private val base = "http://test.local/base/".toHttpUrl()
    private val artifactUrl =
        "http://test.local/base/downloads/songs/33894312/file?playlistId=9&kind=audio"

    private lateinit var api: FakeMeowSyncApi
    private lateinit var connectivity: FakeConnectivityObserver
    private lateinit var registry: TrackRegistry
    private lateinit var urlStore: FakeServerUrlStore
    private var manualProbeCalls = 0
    private lateinit var prober: ServerArtifactProber
    private lateinit var resolver: StreamUrlResolver
    private lateinit var healer: ArtifactLinkHealer

    @Before
    fun setUp() {
        api = FakeMeowSyncApi()
        connectivity = FakeConnectivityObserver(online = true)
        registry = TrackRegistry()
        urlStore = FakeServerUrlStore(base)
        manualProbeCalls = 0
        prober = testArtifactProber(
            api,
            urlStore,
            ManualBindingProbe { manualProbeCalls++; ManualProbe.NotBound },
            clock = { 1_600_000_000_000L },
        )
        resolver = StreamUrlResolver(
            music = MusicRepository(api, JsonUtil.json),
            downloads = FakeLocalFileLocator(),
            settings = testSettingsRepository(),
            connectivity = connectivity,
            registry = registry,
            baseUrlStore = urlStore,
            prober = prober,
        )
        healer = ArtifactLinkHealer(prober, resolver)
        api.neteaseHandler = { _, params ->
            JsonUtil.json.parseToJsonElement(
                JsonUtil.json.encodeToString(
                    SongUrlResponse(
                        200,
                        listOf(SongUrlItem(id = params["id"] ?: "0", url = "https://cdn.x/${params["id"]}.mp3")),
                    ),
                ),
            ).jsonObject
        }
    }

    private fun specOf(url: String, position: Long = 0L): DataSpec =
        DataSpec.Builder()
            .setUri(Uri.parse(url))
            .setPosition(position)
            .setLength(1_000L)
            .setKey("k")
            .build()

    private fun httpError(code: Int, spec: DataSpec) =
        HttpDataSource.InvalidResponseCodeException(
            code, "err", IOException("io"), emptyMap(), spec, ByteArray(0),
        )

    // ── ArtifactLinkHealer ──

    @Test
    fun `404工件链 - forget逐判决forceRefresh重解携新链spec`() = runTest {
        // 前置：首发探测判决已入 verdict 缓存（NotBound, TTL 内）——forget 逐出
        // 后重探必再打 bindings（计数 1→2 即 forget 落点证据；未逐出则 TTL 复用=1）
        api.songDownloadStatusHandler = {
            SongDownloadStatusResponse(200, SongDownloadStatus(audioReady = true, audioPlaylistId = 9))
        }
        assertEquals(artifactUrl, resolver.resolve("33894312").uri)
        assertEquals(1, manualProbeCalls)

        val spec = specOf(artifactUrl)
        val healed = healer.healSpec(spec, httpError(404, spec))!!

        // status 仍报就绪 → 重解携新工件链（不同 playlistId 证明重探而非回放缓存）
        assertEquals(
            "http://test.local/base/downloads/songs/33894312/file?playlistId=9&kind=audio",
            healed.uri.toString(),
        )
        assertEquals(2, manualProbeCalls)            // forget 逐出 → bindings 重取
        assertEquals(0L, healed.position)            // 仅起始位自愈，key 保留
        assertEquals("k", healed.key)
    }

    @Test
    fun `404工件链 - 非零字节偏移不走DataSource层自愈且不占冷却预算`() = runTest {
        api.songDownloadStatusHandler = { SongDownloadStatusResponse(200, data = null) }
        val midSpec = specOf(artifactUrl, position = 500L)
        assertNull(healer.healSpec(midSpec, httpError(404, midSpec)))
        // 起始字节位 0 仍可自愈一次（未消耗冷却预算）
        val startSpec = specOf(artifactUrl, position = 0L)
        val healed = healer.healSpec(startSpec, httpError(404, startSpec))
        assertEquals("https://cdn.x/33894312.mp3", healed?.uri?.toString())
        assertEquals(0L, healed?.position)
    }

    @Test
    fun `404工件链 - 工件已删重解回落provider原链`() = runTest {
        api.songDownloadStatusHandler = {
            SongDownloadStatusResponse(200, SongDownloadStatus(audioReady = true, audioPlaylistId = 9))
        }
        resolver.resolve("33894312")
        // 工件随后被删——status 改报无工件 → forget+forceRefresh 重解走原链
        api.songDownloadStatusHandler = { SongDownloadStatusResponse(200, data = null) }

        val spec = specOf(artifactUrl)
        val healed = healer.healSpec(spec, httpError(404, spec))!!
        assertEquals("https://cdn.x/33894312.mp3", healed.uri.toString())
    }

    @Test
    fun `防环 - 每trackId至多一次自愈`() = runTest {
        api.songDownloadStatusHandler = { SongDownloadStatusResponse(200, data = null) }
        val spec = specOf(artifactUrl)
        assertTrue(healer.healSpec(spec, httpError(404, spec)) != null)
        // 第二次同 trackId 404——预算已耗 → null（原 404 上抛落 SKIP_NEXT）
        assertNull(healer.healSpec(spec, httpError(404, spec)))
        // 异曲预算独立
        val other = specOf("http://test.local/base/downloads/songs/42/file?playlistId=9&kind=audio")
        assertTrue(healer.healSpec(other, httpError(404, other)) != null)
    }

    @Test
    fun `判形闸 - 非404与非工件链同拒且不占预算`() = runTest {
        api.songDownloadStatusHandler = { SongDownloadStatusResponse(200, data = null) }
        // 403 工件链 → 不 heal（spec §4 仅 404）
        val spec = specOf(artifactUrl)
        assertNull(healer.healSpec(spec, httpError(403, spec)))
        // file_ 上传曲终链——id 判集外（isProbedArtifactUrl 同径判形）
        val fileSpec = specOf("http://test.local/base/downloads/songs/file_x/file?playlistId=local_uploads&kind=audio")
        assertNull(healer.healSpec(fileSpec, httpError(404, fileSpec)))
        // provider 端点链 404 ——非 /downloads/songs/{id}/file 段形
        val qqSpec = specOf("http://test.local/base/qq/stream?mid=m9")
        assertNull(healer.healSpec(qqSpec, httpError(404, qqSpec)))
        // 预算未被上面拒例消耗——真工件链 404 仍可自愈一次
        assertTrue(healer.healSpec(spec, httpError(404, spec)) != null)
    }

    @Test
    fun `重解失败归null - 原404上抛归因面不变`() = runTest {
        // status 面挂 → prober Absent → 原链 song_url 亦挂 → resolve 抛 → null
        api.songDownloadStatusHandler = { error("status down") }
        api.neteaseHandler = { _, _ -> error("song_url down") }
        val spec = specOf(artifactUrl)
        assertNull(healer.healSpec(spec, httpError(404, spec)))
    }

    @Test
    fun `重解挂起超时 - 归null原404上抛而非裸TimeoutCE`() = runTest {
        // withTimeout 的 TimeoutCancellationException 是 CancellationException
        // 子类——缺 TimeoutCE 臂会落 CE 臂以裸取消上抛，吞掉原 404 归因面；
        // 归 null 后原 InvalidResponseCodeException 上抛落 SKIP_NEXT 既有面。
        // healTimeoutMs 测试缝把 30s 上限缩到 50ms 真时
        val slowHealer = ArtifactLinkHealer(prober, resolver, healTimeoutMs = 50)
        api.songDownloadStatusHandler = { SongDownloadStatusResponse(200, data = null) }
        api.neteaseHandler = { _, _ -> awaitCancellation() }     // 重解挂死
        val spec = specOf(artifactUrl)
        assertNull(slowHealer.healSpec(spec, httpError(404, spec)))
        // 端到端：heal 归 null → upstream 原 404 异常原样上抛（非裸 CE）
        val ds = ArtifactHealingDataSource(
            FakeUpstream { _, s -> throw httpError(404, s) },
            slowHealer::healSpec,
        )
        val e = runCatching { ds.open(spec) }.exceptionOrNull()
        assertTrue(e is HttpDataSource.InvalidResponseCodeException)
        assertEquals(404, (e as HttpDataSource.InvalidResponseCodeException).responseCode)
    }

    @Test
    fun `重解真取消 - CE仍传播不归null`() = runTest {
        // TimeoutCE 臂不得误收真取消——plain CancellationException 原样传播
        //（loader 取消语义优先于任何回落）
        api.songDownloadStatusHandler = { SongDownloadStatusResponse(200, data = null) }
        api.neteaseHandler = { _, _ -> throw CancellationException("真取消") }
        val spec = specOf(artifactUrl)
        val e = runCatching {
            healer.healSpec(spec, httpError(404, spec))
        }.exceptionOrNull()
        assertTrue(e is CancellationException)
        assertTrue(e !is TimeoutCancellationException)
    }

    @Test
    fun `断网重解抛NO_NETWORK归null`() = runTest {
        connectivity.online = false
        val spec = specOf(artifactUrl)
        assertNull(healer.healSpec(spec, httpError(404, spec)))
    }

    // ── ArtifactHealingDataSource ──

    /**
     * 可编程 upstream：open 按调用序走 handler；记录收到的 spec 与 open/close
     * 事件序。建模 media3 `DefaultDataSource` 的 open-once-per-close 契约
     *（生产链唯一 upstream 型）——`open()` 首行 `checkState(dataSource==null)`：
     * 未关闭态再 open 恒抛 IllegalStateException，且失败 open 后字段已置
     * baseDataSource 非空、仅 `close()` finally 置 null 复位（S-1 测件失明
     * 根因即本契约未建模）；handler 抛异常时占态不松，与 media3 同口径。
     */
    private class FakeUpstream(
        var handler: (Int, DataSpec) -> Long,
    ) : DataSource {
        val openedSpecs = mutableListOf<DataSpec>()
        val events = mutableListOf<String>()
        val closeCalls get() = events.count { it == "close" }
        private var isOpen = false

        override fun open(dataSpec: DataSpec): Long {
            // media3 `checkState(dataSource == null)` 等价面——失败 open 亦占态
            check(!isOpen) { "open() on already-open DataSource (media3 contract)" }
            isOpen = true
            events += "open"
            openedSpecs += dataSpec
            return handler(openedSpecs.size, dataSpec)
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int = -1
        override fun getUri(): Uri? = openedSpecs.lastOrNull()?.uri

        override fun close() {
            events += "close"
            isOpen = false                       // media3 close() finally 置 null 等价面
        }

        override fun addTransferListener(transferListener: TransferListener) {}
    }

    @Test
    fun `wrapper - upstream404经heal钩携新spec重放成功`() {
        val upstream = FakeUpstream { nth, spec ->
            if (nth == 1) throw httpError(404, spec) else 777L
        }
        var healCalls = 0
        val ds = ArtifactHealingDataSource(upstream) { spec, _ ->
            healCalls++
            spec.withUri(Uri.parse("https://cdn.x/healed.mp3"))
        }
        assertEquals(777L, ds.open(specOf(artifactUrl, position = 500L)))
        assertEquals(1, healCalls)
        assertEquals(2, upstream.openedSpecs.size)
        // S-1 回归钉：失败 open 后重放前必须先 close 复位（media3
        // `checkState(dataSource == null)`）——事件序恰为 open→close→open
        assertEquals(listOf("open", "close", "open"), upstream.events)
        assertEquals(1, upstream.closeCalls)
        assertEquals(artifactUrl, upstream.openedSpecs[0].uri.toString())
        assertEquals("https://cdn.x/healed.mp3", upstream.openedSpecs[1].uri.toString())
        assertEquals(500L, upstream.openedSpecs[1].position)   // withUri 保位
    }

    @Test
    fun `wrapper - heal返null原404上抛 重放仍404同样上抛`() {
        // heal 弃疗 → 原异常
        val up1 = FakeUpstream { _, spec -> throw httpError(404, spec) }
        val ds1 = ArtifactHealingDataSource(up1) { _, _ -> null }
        val e1 = runCatching { ds1.open(specOf(artifactUrl)) }.exceptionOrNull()
        assertTrue(e1 is HttpDataSource.InvalidResponseCodeException)
        assertEquals(1, up1.openedSpecs.size)                  // 未重放
        assertEquals(0, up1.closeCalls)                        // heal 弃疗不收口不重放

        // heal 携新 spec 重放仍 404 → 上抛（无二次 heal——heal 钩只叫一次）
        val up2 = FakeUpstream { _, spec -> throw httpError(404, spec) }
        var healCalls = 0
        val ds2 = ArtifactHealingDataSource(up2) { spec, _ ->
            healCalls++
            spec.withUri(Uri.parse("https://cdn.x/retry.mp3"))
        }
        val e2 = runCatching { ds2.open(specOf(artifactUrl)) }.exceptionOrNull()
        assertTrue(e2 is HttpDataSource.InvalidResponseCodeException)
        assertEquals(1, healCalls)
        assertEquals(2, up2.openedSpecs.size)
        // 重放前的 close 收口恰夹在两发 open 之间；重放再败原样上抛语义不变
        assertEquals(listOf("open", "close", "open"), up2.events)
    }

    @Test
    fun `wrapper - 非InvalidResponseCode异常不经heal原样上抛`() {
        val upstream = FakeUpstream { _, _ -> throw IOException("conn reset") }
        var healCalls = 0
        val ds = ArtifactHealingDataSource(upstream) { spec, _ -> healCalls++; spec }
        val e = runCatching { ds.open(specOf(artifactUrl)) }.exceptionOrNull()
        assertTrue(e is IOException && e !is HttpDataSource.InvalidResponseCodeException)
        assertEquals(0, healCalls)
        assertEquals(1, upstream.openedSpecs.size)
        assertEquals(0, upstream.closeCalls)                   // 非 404 径不经 heal/收口
    }
}
