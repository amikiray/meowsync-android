package io.github.aimkiray.meowsync.core.playback

import androidx.datastore.preferences.core.preferencesOf
import io.github.aimkiray.meowsync.core.data.SettingsRepository
import io.github.aimkiray.meowsync.core.model.BilibiliMeta
import io.github.aimkiray.meowsync.core.model.QqMeta
import io.github.aimkiray.meowsync.core.model.SongUrlItem
import io.github.aimkiray.meowsync.core.model.SongUrlResponse
import io.github.aimkiray.meowsync.core.model.Track
import io.github.aimkiray.meowsync.core.model.YoutubeMeta
import io.github.aimkiray.meowsync.core.network.MusicRepository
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
    private var quality = SettingsRepository.QUALITY_HIGH
    private var qqLoggedIn = false

    private val resolver: StreamUrlResolver
        get() = StreamUrlResolver(
            music = music,
            downloads = downloads,
            settings = testSettingsRepository(
                preferencesOf(
                    SettingsRepository.KEY_AUDIO_QUALITY to quality,
                    SettingsRepository.KEY_QQ_LOGGED_IN to qqLoggedIn,
                ),
            ),
            connectivity = connectivity,
            registry = registry,
            baseUrlStore = urlStore,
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
        api.neteaseHandler = { name, _ -> error("unexpected $name call") }
    }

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
}
