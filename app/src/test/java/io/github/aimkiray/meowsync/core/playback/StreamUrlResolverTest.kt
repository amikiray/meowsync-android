package io.github.aimkiray.meowsync.core.playback

import androidx.datastore.preferences.core.preferencesOf
import io.github.aimkiray.meowsync.core.data.LocalFileLocator
import io.github.aimkiray.meowsync.core.data.SettingsRepository
import io.github.aimkiray.meowsync.core.model.BilibiliMeta
import io.github.aimkiray.meowsync.core.model.QqMeta
import io.github.aimkiray.meowsync.core.model.SongDownloadStatus
import io.github.aimkiray.meowsync.core.model.SongDownloadStatusResponse
import io.github.aimkiray.meowsync.core.model.SongUrlItem
import io.github.aimkiray.meowsync.core.model.SongUrlResponse
import io.github.aimkiray.meowsync.core.model.Track
import io.github.aimkiray.meowsync.core.model.YoutubeMeta
import io.github.aimkiray.meowsync.core.network.MusicRepository
import io.github.aimkiray.meowsync.core.unlock.ManualBindingProbe
import io.github.aimkiray.meowsync.core.unlock.ManualProbe
import io.github.aimkiray.meowsync.core.util.JsonUtil
import java.io.File
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * §8.6 懒解析链全覆盖：本地优先 → file_/bv_/yt_/qq_ 端点 → song_url →
 * provider 回退 → 降档重试 → 分类抛出。URL 断言走 base path 前缀拼接。
 */
class StreamUrlResolverTest {

    private val base = "http://test.local/base/".toHttpUrl()

    private lateinit var api: FakeMeowSyncApi
    private lateinit var music: MusicRepository
    private lateinit var downloads: FakeLocalFileLocator
    private lateinit var connectivity: FakeConnectivityObserver
    private lateinit var registry: TrackRegistry
    private lateinit var urlStore: FakeServerUrlStore
    private lateinit var prober: ServerArtifactProber
    private var quality = SettingsRepository.QUALITY_HIGH
    private var qqLoggedIn = false
    // local-file-shortcut：绑定判决编程面（默认 NotBound）+ 调用计数；
    // fakeNow 现实基准——sqlite updatedAt 须落 now±5min 内才计 floor
    private var manualProbe: suspend (String) -> ManualProbe = { ManualProbe.NotBound }
    private var manualProbeCalls = 0
    private var fakeNow = 1_600_000_000_000L
    // 本地完成件格式闸——构造注入缝（ServerArtifactProber.audioDecodable 同款）：
    // 平台 actual 于 androidUnitTest 恒放行，注伪闸钉「闸拒不短路」径
    private var audioDecodable: (String) -> Boolean = ::platformAudioArtifactDecodable

    private val resolver: StreamUrlResolver
        get() = newResolver()

    private fun newResolver(locator: LocalFileLocator = downloads) = StreamUrlResolver(
        music = music,
        downloads = locator,
        settings = testSettingsRepository(
            preferencesOf(
                SettingsRepository.KEY_AUDIO_QUALITY to quality,
                SettingsRepository.KEY_QQ_LOGGED_IN to qqLoggedIn,
            ),
        ),
        connectivity = connectivity,
        registry = registry,
        baseUrlStore = urlStore,
        prober = prober,
        audioDecodable = audioDecodable,
    )

    private fun songUrlBody(vararg items: SongUrlItem): JsonObject =
        JsonUtil.json.parseToJsonElement(
            JsonUtil.json.encodeToString(SongUrlResponse(200, items.toList())),
        ).jsonObject

    private fun item(
        id: String,
        url: String? = null,
        fee: Int? = null,
        time: Long? = null,
        unlockFailed: Boolean? = null,
        trial: Boolean = false,
    ) = SongUrlItem(
        id = id, url = url, fee = fee, time = time, unlockFailed = unlockFailed,
        freeTrialInfo = if (trial) JsonObject(emptyMap()) else null,
    )

    private fun songUrlCalls() = api.calls.filter { it.startsWith("neteaseApi(song_url") }

    private suspend fun expectReason(trackId: String): UnplayableReason {
        val e = runCatching { resolver.resolve(trackId) }.exceptionOrNull()
        assertTrue("expected UnplayableException, got $e", e is UnplayableException)
        return (e as UnplayableException).reason
    }

    @Before
    fun setUp() {
        api = FakeMeowSyncApi()
        music = MusicRepository(api, JsonUtil.json)
        downloads = FakeLocalFileLocator()
        connectivity = FakeConnectivityObserver(online = true)
        registry = TrackRegistry()
        urlStore = FakeServerUrlStore(base)
        quality = SettingsRepository.QUALITY_HIGH
        qqLoggedIn = false
        manualProbe = { ManualProbe.NotBound }
        manualProbeCalls = 0
        audioDecodable = ::platformAudioArtifactDecodable
        prober = testArtifactProber(
            api,
            urlStore,
            ManualBindingProbe { id -> manualProbeCalls++; manualProbe(id) },
            clock = { fakeNow },
        )
        api.neteaseHandler = { name, _ -> error("unexpected $name call") }
    }

    private fun artifactReady(plId: Long) = SongDownloadStatusResponse(
        200,
        SongDownloadStatus(audioReady = true, audioPlaylistId = plId),
    )

    // ── 本地优先 / 离线 ──

    @Test
    fun `本地完成件优先 - 离线也解析 file scheme`() = runTest {
        downloads.audioFiles["123"] = File("/tmp/x.mp3")
        connectivity.online = false
        val r = resolver.resolve("123")
        assertTrue(r.uri.startsWith("file:"))
        assertTrue(r.uri.endsWith("/x.mp3"))
    }

    @Test
    fun `离线无本地 - NO_NETWORK_LOCAL_ONLY`() = runTest {
        connectivity.online = false
        assertEquals(UnplayableReason.NO_NETWORK_LOCAL_ONLY, expectReason("123"))
    }

    @Test
    fun `未配置 base URL - SERVER_NOT_CONFIGURED`() = runTest {
        urlStore.url = null
        assertEquals(UnplayableReason.SERVER_NOT_CONFIGURED, expectReason("123"))
    }

    @Test
    fun `未知 id 形态 - UNSUPPORTED_ID`() = runTest {
        assertEquals(UnplayableReason.UNSUPPORTED_ID, expectReason("weird_1"))
    }

    // ── provider 端点（302 契约：直出端点 URL 由 HTTP 栈跟随）──

    @Test
    fun `file_ id 走 downloads file 端点`() = runTest {
        val r = resolver.resolve("file_abc.mp3")
        assertEquals(
            "http://test.local/base/downloads/songs/file_abc.mp3/file?playlistId=local_uploads&kind=audio",
            r.uri,
        )
    }

    @Test
    fun `bv_ id 走 bilibili stream - id 内嵌 page`() = runTest {
        val r = resolver.resolve("bv_BV1abc_p2")
        assertEquals(
            "http://test.local/base/bilibili/stream?bvid=BV1abc&p=2&kind=audio",
            r.uri,
        )
    }

    @Test
    fun `bv_ 无 page 后缀默认 p=1 - registry 凭据优先`() = runTest {
        assertEquals(
            "http://test.local/base/bilibili/stream?bvid=BV9zz&p=1&kind=audio",
            resolver.resolve("bv_BV9zz").uri,
        )
        registry.put(Track(id = "bv_x", bilibili = BilibiliMeta(bvid = "BVreal", page = 3)))
        assertEquals(
            "http://test.local/base/bilibili/stream?bvid=BVreal&p=3&kind=audio",
            resolver.resolve("bv_x").uri,
        )
    }

    @Test
    fun `yt_ id 走 youtube stream`() = runTest {
        assertEquals(
            "http://test.local/base/youtube/stream?v=abc123xy&kind=audio",
            resolver.resolve("yt_abc123xy").uri,
        )
        registry.put(Track(id = "yt_aaaaaa", youtube = YoutubeMeta(videoId = "VID42")))
        assertEquals(
            "http://test.local/base/youtube/stream?v=VID42&kind=audio",
            resolver.resolve("yt_aaaaaa").uri,
        )
    }

    @Test
    fun `qq_ id 走 qq stream - 高音质带 prefer=best`() = runTest {
        assertEquals(
            "http://test.local/base/qq/stream?mid=mid77&prefer=best",
            resolver.resolve("qq_mid77").uri,
        )
        // mediaMid 凭据 → mmid
        registry.put(Track(id = "qq_m", qq = QqMeta(mid = "M1", mediaMid = "MM9")))
        assertEquals(
            "http://test.local/base/qq/stream?mid=M1&mmid=MM9&prefer=best",
            resolver.resolve("qq_m").uri,
        )
        // 标准档不带 prefer
        quality = SettingsRepository.QUALITY_STANDARD
        assertEquals(
            "http://test.local/base/qq/stream?mid=mid77",
            resolver.resolve("qq_mid77").uri,
        )
    }

    // ── qqUseNetease 腿（QQ 上游关停匿名取流——neteaseId 绑定曲未登录走网易支）──

    @Test
    fun `qq_ 绑 neteaseId 且未登录 - 改走网易 song_url 腿`() = runTest {
        registry.put(
            Track(id = "qq_m1", neteaseId = "99887", qq = QqMeta(mid = "m1", mediaMid = "mm")),
        )
        api.neteaseHandler = { _, params ->
            assertEquals("99887", params["id"])
            songUrlBody(item("99887", url = "https://cdn.x/ne.mp3"))
        }
        assertEquals("https://cdn.x/ne.mp3", resolver.resolve("qq_m1").uri)
        // 走单曲懒请求腿——不打 /qq/stream 构建链之外的端点调用
        assertTrue(songUrlCalls().any { it.contains("br=320000") })
        // vault 相对链同走 absoluteUrl 归一（网易腿既有构造口径）
        api.neteaseHandler = { _, _ -> songUrlBody(item("99887", url = "/vault/t/qq.mp3")) }
        assertEquals(
            "http://test.local/base/vault/t/qq.mp3",
            resolver.resolveStream(Track(id = "qq_m2", neteaseId = "99887", qq = QqMeta(mid = "m2"))).uri,
        )
    }

    @Test
    fun `qq_ 绑 neteaseId 且已登录 - 保留 qq-stream 原径`() = runTest {
        qqLoggedIn = true
        registry.put(
            Track(id = "qq_m1", neteaseId = "99887", qq = QqMeta(mid = "m1", mediaMid = "mm")),
        )
        api.neteaseHandler = { _, _ -> error("已登录不应打 song_url") }
        assertEquals(
            "http://test.local/base/qq/stream?mid=m1&mmid=mm&prefer=best",
            resolver.resolve("qq_m1").uri,
        )
    }

    @Test
    fun `qq_ 无 neteaseId 且未登录 - 保留 qq-stream 原径`() = runTest {
        api.neteaseHandler = { _, _ -> error("无 neteaseId 不应打 song_url") }
        assertEquals(
            "http://test.local/base/qq/stream?mid=m9&prefer=best",
            resolver.resolve("qq_m9").uri,
        )
        // track 在场但 neteaseId 缺席（含空白串）同判无绑定
        registry.put(Track(id = "qq_m2", neteaseId = "  ", qq = QqMeta(mid = "m2")))
        assertEquals(
            "http://test.local/base/qq/stream?mid=m2&prefer=best",
            resolver.resolve("qq_m2").uri,
        )
    }

    @Test
    fun `qq_ 网易腿不可播 - 同曲 qq 凭据回退 qq-stream 端点`() = runTest {
        // 网易支 unlockFailed → provider 回退命中 track.qq → 仍产 /qq/stream
        // （服务端 unlock/凭据残口），链条终止不递归
        registry.put(Track(id = "qq_m1", neteaseId = "99887", qq = QqMeta(mid = "m1")))
        api.neteaseHandler = { _, _ -> songUrlBody(item("99887", unlockFailed = true)) }
        assertEquals(
            "http://test.local/base/qq/stream?mid=m1&prefer=best",
            resolver.resolve("qq_m1").uri,
        )
    }

    @Test
    fun `非 qq 源不受 qqLoggedIn 闸影响`() = runTest {
        // 未登录态下：bv_ 仍端点直连、网易数字 id 仍走 song_url——qqUseNetease
        // 腿闸只挂 qq_ 分支
        assertEquals(
            "http://test.local/base/bilibili/stream?bvid=BV1&p=1&kind=audio",
            resolver.resolve("bv_BV1").uri,
        )
        api.neteaseHandler = { _, _ -> songUrlBody(item("777", url = "https://cdn.x/n.mp3")) }
        assertEquals("https://cdn.x/n.mp3", resolver.resolve("777").uri)
        // 已登录亦不改变网易支
        qqLoggedIn = true
        assertEquals("https://cdn.x/n.mp3", resolver.resolve("777").uri)
    }

    // ── 网易云 song_url 链 ──

    @Test
    fun `网易云 - 可播绝对链直传`() = runTest {
        api.neteaseHandler = { _, _ -> songUrlBody(item("33894312", url = "https://cdn.x/a.mp3")) }
        val r = resolver.resolve("33894312")
        assertEquals("https://cdn.x/a.mp3", r.uri)
        assertTrue(songUrlCalls().any { it.contains("br=320000") })
    }

    @Test
    fun `网易云 - vault 相对链拼 base 前缀`() = runTest {
        api.neteaseHandler = { _, _ -> songUrlBody(item("1", url = "/vault/t/abc.mp3")) }
        assertEquals("http://test.local/base/vault/t/abc.mp3", resolver.resolve("1").uri)
    }

    @Test
    fun `网易云 - 回包无该 id 抛 NOT_FOUND`() = runTest {
        api.neteaseHandler = { _, _ -> songUrlBody() }
        assertEquals(UnplayableReason.NOT_FOUND, expectReason("777"))
        // id 不匹配也算 not found
        api.neteaseHandler = { _, _ -> songUrlBody(item("999", url = "https://x/a.mp3")) }
        assertEquals(UnplayableReason.NOT_FOUND, expectReason("777"))
    }

    @Test
    fun `网易云 - 高音质缺失降档重试`() = runTest {
        api.neteaseHandler = { _, params ->
            when (params["br"]) {
                "320000" -> songUrlBody(item("42", url = null, fee = 1, time = 200_000))
                else -> songUrlBody(item("42", url = "https://cdn.x/std.mp3"))
            }
        }
        val r = resolver.resolve("42")
        assertEquals("https://cdn.x/std.mp3", r.uri)
        assertEquals(2, songUrlCalls().size)
        assertTrue(songUrlCalls()[0].contains("br=320000"))
        assertTrue(songUrlCalls()[1].contains("br=192000"))
    }

    @Test
    fun `网易云 - 已是标准档不重复降档`() = runTest {
        quality = SettingsRepository.QUALITY_STANDARD
        api.neteaseHandler = { _, _ -> songUrlBody(item("42", url = null, unlockFailed = true)) }
        assertEquals(UnplayableReason.UNLOCK_FAILED, expectReason("42"))
        assertEquals(1, songUrlCalls().size)
    }

    @Test
    fun `网易云 - 试听片抛 TRIAL_ONLY`() = runTest {
        api.neteaseHandler = { _, _ -> songUrlBody(item("55", url = "https://x/t.mp3", trial = true)) }
        assertEquals(UnplayableReason.TRIAL_ONLY, expectReason("55"))
        // 时长启发式：≤60s 且 fee>0 同判试听
        api.neteaseHandler = { _, _ ->
            songUrlBody(item("55", url = "https://x/t.mp3", fee = 1, time = 30_000))
        }
        assertEquals(UnplayableReason.TRIAL_ONLY, expectReason("55"))
    }

    @Test
    fun `网易云 - unlockFailed 抛 UNLOCK_FAILED`() = runTest {
        api.neteaseHandler = { _, _ -> songUrlBody(item("66", unlockFailed = true)) }
        assertEquals(UnplayableReason.UNLOCK_FAILED, expectReason("66"))
    }

    @Test
    fun `网易云 - 非法 URL 形态抛 MALFORMED_URL`() = runTest {
        api.neteaseHandler = { _, _ -> songUrlBody(item("88", url = "notaurl")) }
        assertEquals(UnplayableReason.MALFORMED_URL, expectReason("88"))
    }

    @Test
    fun `网易云 - 同曲 provider 凭据回退 bilibili`() = runTest {
        registry.put(Track(id = "1234", bilibili = BilibiliMeta(bvid = "BVfb", page = 2)))
        api.neteaseHandler = { _, _ -> songUrlBody(item("1234", unlockFailed = true)) }
        val r = resolver.resolve("1234")
        assertEquals(
            "http://test.local/base/bilibili/stream?bvid=BVfb&p=2&kind=audio",
            r.uri,
        )
        // 回退命中即返回——不再做降档重试
        assertEquals(1, songUrlCalls().size)
    }

    @Test
    fun `网易云 - 回退链次序 bilibili-youtube-qq`() = runTest {
        // 只挂 youtube 凭据 → 落到 youtube 端点（handler 按请求 id 回包）
        registry.put(Track(id = "2000", youtube = YoutubeMeta(videoId = "YB1")))
        api.neteaseHandler = { _, params -> songUrlBody(item(params["id"] ?: "0", url = null)) }
        assertEquals(
            "http://test.local/base/youtube/stream?v=YB1&kind=audio",
            resolver.resolve("2000").uri,
        )
        // bilibili 优先于 youtube/qq
        registry.put(
            Track(
                id = "2001",
                bilibili = BilibiliMeta(bvid = "BVpri"),
                youtube = YoutubeMeta(videoId = "YLose"),
                qq = QqMeta(mid = "QLose"),
            ),
        )
        assertEquals(
            "http://test.local/base/bilibili/stream?bvid=BVpri&p=1&kind=audio",
            resolver.resolve("2001").uri,
        )
    }

    @Test
    fun `resolveStream - 纯 URL 路径不查本地不判离线`() = runTest {
        connectivity.online = false
        downloads.audioFiles.clear()
        val r = resolver.resolveStream(Track(id = "bv_BVd", bilibili = BilibiliMeta(bvid = "BVd")))
        assertEquals(
            "http://test.local/base/bilibili/stream?bvid=BVd&p=1&kind=audio",
            r.uri,
        )
    }

    // ── 服务端已下载工件短路（local-file-shortcut §6 试听腿清单）──

    @Test
    fun `工件 Ready - 产 file 终链且不落 60s 正缓存`() = runTest {
        val r = resolver   // getter 每次新建实例——缓存断言须同一 resolver
        api.songDownloadStatusHandler = { artifactReady(9L) }
        assertEquals(
            "http://test.local/base/downloads/songs/33894312/file?playlistId=9&kind=audio",
            r.resolve("33894312").uri,
        )
        // 工件终链不进正缓存——下次 resolve 重探测（status 计数+1，song_url 零调用）
        r.resolve("33894312")
        assertEquals(2, api.calls.count { it.startsWith("songDownloadStatus") })
        assertTrue(songUrlCalls().isEmpty())
    }

    @Test
    fun `探测 Absent - 原链产物照常入正缓存免再探`() = runTest {
        val r = resolver
        api.songDownloadStatusHandler = { error("no artifact") }
        api.neteaseHandler = { _, _ -> songUrlBody(item("33894312", url = "https://cdn.x/a.mp3")) }
        assertEquals("https://cdn.x/a.mp3", r.resolve("33894312").uri)
        assertEquals("https://cdn.x/a.mp3", r.resolve("33894312").uri)
        // 负探测无缓存但原链成功产物进正缓存——二探直接命中不烧 status
        assertEquals(1, api.calls.count { it.startsWith("songDownloadStatus") })
        assertEquals(1, songUrlCalls().size)
    }

    @Test
    fun `本地完成件优先于工件 - 不消耗探测`() = runTest {
        downloads.audioFiles["33894312"] = File("/tmp/x.mp3")
        api.songDownloadStatusHandler = { error("本地件在不应探测") }
        assertTrue(resolver.resolve("33894312").uri.startsWith("file:"))
    }

    // ── source-switch CTO-1：源迁中标记——本地件短路判负让位 ──

    @Test
    fun `源迁中标记置位 - 本地件短路让位落穿provider链,清除后file短路恢复`() = runTest {
        var transitioning = true
        // locator 窄口承载查询面（接口默认 false 缺省实现）——委派 fake
        // 叠编程标记，等价 TDM 置位/清位两态
        val gated = object : LocalFileLocator by downloads {
            override fun isSourceTransitioning(trackId: String) = transitioning
        }
        downloads.audioFiles["33894312"] = File("/tmp/x.mp3")
        api.songDownloadStatusHandler = { SongDownloadStatusResponse(200, data = null) }
        api.neteaseHandler = { _, _ -> songUrlBody(item("33894312", url = "https://cdn.x/a.mp3")) }
        val r = newResolver(gated)
        // 置位期：本地件在案仍不喂 file://——落穿探测+provider 链；
        // 有网语境 NO_NETWORK_LOCAL_ONLY 不误发（联动重下端到端 T16 半侧）
        assertEquals("https://cdn.x/a.mp3", r.resolve("33894312").uri)
        assertEquals(1, api.calls.count { it.startsWith("songDownloadStatus") })
        // 清除后同一 resolver 本地短路恢复（locator 件仍在案）
        transitioning = false
        val restored = r.resolve("33894312").uri
        assertTrue(restored.startsWith("file:"))
        assertTrue(restored.endsWith("/x.mp3"))
    }

    @Test
    fun `源迁中标记置位且离线 - 让位撞 NO_NETWORK_LOCAL_ONLY 瞬态语义`() = runTest {
        var transitioning = true
        val gated = object : LocalFileLocator by downloads {
            override fun isSourceTransitioning(trackId: String) = transitioning
        }
        downloads.audioFiles["33894312"] = File("/tmp/x.mp3")
        connectivity.online = false
        val r = newResolver(gated)
        // 绑→断网且重下未完的瞬态窗（§8-1）：让位后撞连通性闸——
        // 离线不再喂旧源件（与「件已删」同口径降级，非稳态错误）
        val e = runCatching { r.resolve("33894312") }.exceptionOrNull()
        assertTrue(e is UnplayableException)
        assertEquals(UnplayableReason.NO_NETWORK_LOCAL_ONLY, (e as UnplayableException).reason)
        transitioning = false
        assertTrue(r.resolve("33894312").uri.startsWith("file:"))
    }

    // ── 本地完成件格式闸（artifact-format-gate 存量件对拍）──
    // 构造注入伪闸 `{ it != "webm" }` 模拟 iOS 白名单外件——平台 actual 于
    // androidUnitTest 恒放行，无注入则闸径在本域不可达。

    @Test
    fun `本地件格式闸 - webm闸拒不短路落穿连通性闸`() = runTest {
        // 闸上线前落盘的不可解件不喂 file://——短路位在连通性检查之前，
        // 离线撞 NO_NETWORK_LOCAL_ONLY 即证已落穿原链（本地件不删）
        audioDecodable = { it != "webm" }
        downloads.audioFiles["33894312"] = File("/tmp/dead.webm")
        connectivity.online = false
        assertEquals(UnplayableReason.NO_NETWORK_LOCAL_ONLY, expectReason("33894312"))
    }

    @Test
    fun `本地件格式闸 - webm闸拒在线走探测加live链`() = runTest {
        audioDecodable = { it != "webm" }
        downloads.audioFiles["33894312"] = File("/tmp/dead.webm")
        api.songDownloadStatusHandler = { SongDownloadStatusResponse(200, data = null) }
        api.neteaseHandler = { _, _ -> songUrlBody(item("33894312", url = "https://cdn.x/a.mp3")) }
        assertEquals("https://cdn.x/a.mp3", resolver.resolve("33894312").uri)
        // 落穿证据：探测真被打（status 一发）+ song_url 履约——非 file:// 短路
        assertEquals(1, api.calls.count { it.startsWith("songDownloadStatus") })
        assertEquals(1, songUrlCalls().size)
    }

    @Test
    fun `本地件格式闸 - 闸拒webm下mp3可解件照短路`() = runTest {
        // 可解件不回归——同一伪闸下 mp3 仍走 file:// 短路且不消耗探测
        audioDecodable = { it != "webm" }
        downloads.audioFiles["33894312"] = File("/tmp/x.mp3")
        api.songDownloadStatusHandler = { error("短路不应探测") }
        val r = resolver.resolve("33894312")
        assertTrue(r.uri.startsWith("file:"))
        assertTrue(r.uri.endsWith("/x.mp3"))
    }

    @Test
    fun `本地件格式闸 - 无扩展名按可解照短路`() = runTest {
        // ext 空（无扩展名）= 无证据不降级——连「全拒」伪闸下也照短路
        audioDecodable = { false }
        downloads.audioFiles["33894312"] = File("/tmp/noext")
        api.songDownloadStatusHandler = { error("短路不应探测") }
        assertTrue(resolver.resolve("33894312").uri.startsWith("file:"))
    }

    @Test
    fun `forceRefresh 逐正缓存重探测 - Absent 转 Ready 即供件`() = runTest {
        val r = resolver
        // 首发无工件 → 原链产物入正缓存；服务端随后下载完成 → forceRefresh 重探命中
        api.songDownloadStatusHandler = { SongDownloadStatusResponse(200, data = null) }
        api.neteaseHandler = { _, _ -> songUrlBody(item("33894312", url = "https://cdn.x/a.mp3")) }
        assertEquals("https://cdn.x/a.mp3", r.resolve("33894312").uri)
        api.songDownloadStatusHandler = { artifactReady(9L) }
        assertEquals(
            "http://test.local/base/downloads/songs/33894312/file?playlistId=9&kind=audio",
            r.resolve("33894312", forceRefresh = true).uri,
        )
    }

    @Test
    fun `invalidate 联动逐探测判决 - 换源后重取绑定`() = runTest {
        val r = resolver
        api.songDownloadStatusHandler = { artifactReady(9L) }
        r.resolve("33894312")
        r.resolve("33894312")
        assertEquals(1, manualProbeCalls)                 // verdict TTL 内复用
        r.invalidate("33894312")                         // pick/unbind 挂钩路径
        r.resolve("33894312")
        assertEquals(2, manualProbeCalls)                 // 判决已逐——首探重取权威 updatedAt
    }

    @Test
    fun `探测 CE 传播不被回落吞`() = runTest {
        api.songDownloadStatusHandler = {
            throw kotlinx.coroutines.CancellationException("test-cancel")
        }
        val e = runCatching { resolver.resolve("33894312") }.exceptionOrNull()
        assertTrue(e is kotlinx.coroutines.CancellationException)
    }

    @Test
    fun `工件命中 Bound+floor - 换源前旧工件判陈旧回落原链`() = runTest {
        // 绑定时代工件（mtime<updatedAt floor）——两腿同径 HEAD 对账判陈旧 → 原链
        manualProbe = {
            ManualProbe.Bound(
                io.github.aimkiray.meowsync.core.model.UnlockManualHit(
                    source = "netease", mediaId = "1", updatedAt = "2020-01-01 00:00:00",
                ),
            )
        }
        api.songDownloadStatusHandler = { artifactReady(9L) }
        api.headSongArtifactHandler = { _, _, _ -> "W/\"2048-1000\"" }  // < floor
        api.neteaseHandler = { _, _ -> songUrlBody(item("33894312", url = "https://cdn.x/n.mp3")) }
        assertEquals("https://cdn.x/n.mp3", resolver.resolve("33894312").uri)
    }

    @Test
    fun `notePrefetchedStream file 工件终链弃写 - 不落正缓存`() = runTest {
        val r = resolver
        // `/file` 工件终链（探测判定集 id）——可换可删不落 60s 正缓存，
        // 与 resolve 写块 isProbedArtifactUrl 判据同口径（负例钉）
        r.notePrefetchedStream(
            "33894312",
            "http://test.local/base/downloads/songs/33894312/file?playlistId=9&kind=audio",
            r.resolveEpochSnapshot("33894312"),
        )
        api.songDownloadStatusHandler = { SongDownloadStatusResponse(200, data = null) }
        api.neteaseHandler = { _, _ -> songUrlBody(item("33894312", url = "https://cdn.x/a.mp3")) }
        // 若终链落缓存这里会零上游命中 /file——弃写则照走探测+原链
        assertEquals("https://cdn.x/a.mp3", r.resolve("33894312").uri)
        assertEquals(1, songUrlCalls().size)
    }
}
