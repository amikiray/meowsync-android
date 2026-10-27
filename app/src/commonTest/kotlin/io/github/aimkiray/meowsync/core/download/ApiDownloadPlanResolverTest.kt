package io.github.aimkiray.meowsync.core.download

import io.github.aimkiray.meowsync.core.data.SettingsRepository
import io.github.aimkiray.meowsync.core.model.BilibiliMeta
import io.github.aimkiray.meowsync.core.model.ExternalLyricResponse
import io.github.aimkiray.meowsync.core.model.FileMeta
import io.github.aimkiray.meowsync.core.model.QqMeta
import io.github.aimkiray.meowsync.core.model.SongDownloadStatus
import io.github.aimkiray.meowsync.core.model.SongDownloadStatusResponse
import io.github.aimkiray.meowsync.core.model.Track
import io.github.aimkiray.meowsync.core.model.YoutubeMeta
import io.github.aimkiray.meowsync.core.network.MusicRepository
import io.github.aimkiray.meowsync.core.playback.FakeMeowSyncApi
import io.github.aimkiray.meowsync.core.playback.FakeServerUrlProvider
import io.github.aimkiray.meowsync.core.playback.testArtifactProber
import io.github.aimkiray.meowsync.core.playback.testSettingsRepository
import io.github.aimkiray.meowsync.core.util.JsonUtil
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject

/**
 * `ApiDownloadPlanResolver`（P1 上提 commonMain 单源——原 android/ios 双份
 * 逐环同构实现合并）矩阵测试——依赖全 fake（`FakeMeowSyncApi`/
 * `MusicRepository` 真件/`testSettingsRepository`/`FakeServerUrlProvider`），
 * 钉死与两端旧实现的平移等价（iosTest `IosDownloadPlanResolverTest` 同源移植，
 * commonTest 化后 android JVM 与 iOS 双端同测）：
 *
 * - 五路 audioUrl：file_/bv_/yt_/qq_/网易数字 id（含 track 凭据覆盖 id 内嵌值）；
 * - qq `prefer=best` 按 `audioQuality==QUALITY_HIGH` 门控；
 * - 网易 `isPlayable` 判定链：provider 凭据回退 → 降档 192000 重试 →
 *   `TRIAL_ONLY`/`UNLOCK_FAILED`/`NOT_FOUND` 异常型；
 * - lyrics 级联：`lyric`→`lyric_new`→`external`，file_/qq_ 专属端点，
 *   bv_/yt_ 仅 external；
 * - cover：file_ `kind=cover` 端点 + 外部 `http→https` 混合内容规避。
 *
 * `runTest` 驱动 suspend（fakes 同步完成，resolver 内无 dispatcher 切换，
 * 虚拟时钟下确定性直跑）。
 */
class ApiDownloadPlanResolverTest {

    private class Harness(
        val api: FakeMeowSyncApi,
        val settings: SettingsRepository,
        val resolver: ApiDownloadPlanResolver,
    )

    private fun newHarness(base: String = "http://srv.local/"): Harness {
        val api = FakeMeowSyncApi()
        val settings = testSettingsRepository()
        val provider = FakeServerUrlProvider(base)
        val resolver = ApiDownloadPlanResolver(
            api = api,
            music = MusicRepository(api, JsonUtil.json),
            serverUrlProvider = provider,
            settings = settings,
            json = JsonUtil.json,
            prober = testArtifactProber(api, provider),
        )
        return Harness(api, settings, resolver)
    }

    private fun json(text: String): JsonObject =
        JsonUtil.json.parseToJsonElement(text) as JsonObject

    // ── audioUrl 五路构建 ──

    @Test
    fun `audioUrl - file_ id 走 downloads-songs 工件端点`() = runTest {
        val h = newHarness()
        assertEquals(
            "http://srv.local/downloads/songs/file_ab12/file?playlistId=local_uploads&kind=audio",
            h.resolver.audioUrl("file_ab12", null).url,
        )
    }

    // ── 服务端工件短路（local-file-shortcut §6 下载腿清单）──

    @Test
    fun `audioUrl - 工件探测 Ready 产 file 链与 art-etag 桶`() = runTest {
        val h = newHarness()
        h.api.songDownloadStatusHandler = {
            SongDownloadStatusResponse(200, SongDownloadStatus(audioReady = true, audioPlaylistId = 9))
        }
        h.api.headSongArtifactHandler = { id, pl, kind ->
            assertEquals("33894312", id); assertEquals("9", pl); assertEquals("audio", kind)
            "W/\"2048-1700000000000\""
        }
        val plan = h.resolver.audioUrl("33894312", null)
        assertEquals(
            "http://srv.local/downloads/songs/33894312/file?playlistId=9&kind=audio",
            plan.url,
        )
        // strict 腿 srcTag=etag 原文入桶——runner .part 血缘对账键
        assertEquals("art:W/\"2048-1700000000000\"", plan.srcTag)
        assertTrue(plan.isArtifactPlan)
    }

    @Test
    fun `audioUrl - strict HEAD 缺席回落原链 net 桶`() = runTest {
        val h = newHarness()
        h.api.songDownloadStatusHandler = {
            SongDownloadStatusResponse(200, SongDownloadStatus(audioReady = true, audioPlaylistId = 9))
        }
        h.api.headSongArtifactHandler = { _, _, _ -> null }   // strict 腿 etag 必需 → Absent
        h.api.neteaseHandler = { _, _ ->
            json("""{"code":200,"data":[{"id":"33894312","url":"/proxy/x.mp3","br":320000}]}""")
        }
        val plan = h.resolver.audioUrl("33894312", null)
        assertEquals("http://srv.local/proxy/x.mp3", plan.url)
        assertEquals(AudioPlan.TAG_NET, plan.srcTag)
        assertFalse(plan.isArtifactPlan)
    }

    @Test
    fun `audioUrl - status 无工件不影响原链`() = runTest {
        val h = newHarness()
        h.api.songDownloadStatusHandler = { error("status 面挂——探测不升级终败") }
        assertEquals(
            "http://srv.local/downloads/songs/file_ab12/file?playlistId=local_uploads&kind=audio",
            h.resolver.audioUrl("file_ab12", null).url,
        )
        h.api.neteaseHandler = { _, _ ->
            json("""{"code":200,"data":[{"id":"33894312","url":"/proxy/x.mp3"}]}""")
        }
        assertEquals("http://srv.local/proxy/x.mp3", h.resolver.audioUrl("33894312", null).url)
    }

    @Test
    fun `audioUrl - file_ srcTag 桶 HEAD 出 etag 与缺席退化`() = runTest {
        val h = newHarness()
        h.api.headSongArtifactHandler = { id, pl, kind ->
            assertEquals("file_ab12", id); assertEquals("local_uploads", pl); assertEquals("audio", kind)
            "W/\"42-1000\""
        }
        val plan = h.resolver.audioUrl("file_ab12", null)
        assertEquals("up:W/\"42-1000\"", plan.srcTag)
        assertTrue(plan.isArtifactPlan)                     // up: 桶同享 404 重 plan 门
        h.api.headSongArtifactHandler = { _, _, _ -> null }   // HEAD 缺席 → up:none 常量桶
        assertEquals("up:none", h.resolver.audioUrl("file_ab12", null).srcTag)
    }

    @Test
    fun `audioUrl - bv_ id 内嵌凭据与 track 凭据覆盖`() = runTest {
        val h = newHarness()
        // id 内嵌 bvid+page
        assertEquals(
            "http://srv.local/bilibili/stream?bvid=BV1ab&p=2&kind=audio",
            h.resolver.audioUrl("bv_BV1ab_p2", null).url,
        )
        // track 凭据覆盖 id 内嵌值（进程恢复后凭据内存化口径）
        val track = Track(id = "bv_X_p9", bilibili = BilibiliMeta(bvid = "BVreal", page = 3))
        assertEquals(
            "http://srv.local/bilibili/stream?bvid=BVreal&p=3&kind=audio",
            h.resolver.audioUrl("bv_X_p9", track).url,
        )
    }

    @Test
    fun `audioUrl - yt_ id 走 youtube-stream 端点`() = runTest {
        val h = newHarness()
        assertEquals(
            "http://srv.local/youtube/stream?v=abcdefghij&kind=audio",
            h.resolver.audioUrl("yt_abcdefghij", null).url,
        )
        val track = Track(id = "yt_abcdefghij", youtube = YoutubeMeta(videoId = "vidReal"))
        assertEquals(
            "http://srv.local/youtube/stream?v=vidReal&kind=audio",
            h.resolver.audioUrl("yt_abcdefghij", track).url,
        )
    }

    @Test
    fun `audioUrl - qq_ id 高音质带 prefer-best 与 mmid`() = runTest {
        val h = newHarness()
        // 默认 QUALITY_HIGH → prefer=best；无 track 时无 mmid
        assertEquals(
            "http://srv.local/qq/stream?mid=001abc&prefer=best",
            h.resolver.audioUrl("qq_001abc", null).url,
        )
        val track = Track(id = "qq_001abc", qq = QqMeta(mid = "midX", mediaMid = "mmidY"))
        assertEquals(
            "http://srv.local/qq/stream?mid=midX&mmid=mmidY&prefer=best",
            h.resolver.audioUrl("qq_001abc", track).url,
        )
        // 降档 QUALITY_STANDARD → 不带 prefer
        h.settings.setAudioQuality(SettingsRepository.QUALITY_STANDARD)
        assertEquals(
            "http://srv.local/qq/stream?mid=001abc",
            h.resolver.audioUrl("qq_001abc", null).url,
        )
    }

    // ── qqUseNetease 腿（QQ 上游关停匿名取流——neteaseId 绑定曲未登录走网易支）──

    @Test
    fun `audioUrl - qq 绑 neteaseId 未登录走 song_url 网易腿`() = runTest {
        val h = newHarness()   // 默认 qqLoggedIn=false
        val track = Track(id = "qq_001abc", neteaseId = "777", qq = QqMeta(mid = "midX"))
        h.api.neteaseHandler = { name, params ->
            assertEquals("song_url", name)
            assertEquals("777", params["id"])
            json("""{"code":200,"data":[{"id":"777","url":"/proxy/ne.mp3","br":320000}]}""")
        }
        assertEquals(
            "http://srv.local/proxy/ne.mp3",   // 网易腿产物同走 absolutize
            h.resolver.audioUrl("qq_001abc", track).url,
        )
    }

    @Test
    fun `audioUrl - qq 绑 neteaseId 已登录保留 qq-stream 原径`() = runTest {
        val h = newHarness()
        h.settings.setQqLoggedIn(true)
        val track = Track(id = "qq_001abc", neteaseId = "777", qq = QqMeta(mid = "midX", mediaMid = "mm"))
        h.api.neteaseHandler = { _, _ -> error("已登录不应打 song_url") }
        assertEquals(
            "http://srv.local/qq/stream?mid=midX&mmid=mm&prefer=best",
            h.resolver.audioUrl("qq_001abc", track).url,
        )
    }

    @Test
    fun `audioUrl - qq 无 neteaseId 未登录仍走 qq-stream`() = runTest {
        val h = newHarness()
        h.api.neteaseHandler = { _, _ -> error("无 neteaseId 不应打 song_url") }
        assertEquals(
            "http://srv.local/qq/stream?mid=001abc&prefer=best",
            h.resolver.audioUrl("qq_001abc", null).url,
        )
        val track = Track(id = "qq_001abc", qq = QqMeta(mid = "midX"))
        assertEquals(
            "http://srv.local/qq/stream?mid=midX&prefer=best",
            h.resolver.audioUrl("qq_001abc", track).url,
        )
    }

    @Test
    fun `audioUrl - qq 网易腿不可播回退 qq-stream 端点不递归`() = runTest {
        // allowNeteaseLeg 环回闸钉测：网易支 unlockFailed → provider 回退命中
        // track.qq → 若回退腿再进网易支会无限递归；须直产 /qq/stream 端点链
        val h = newHarness()
        val track = Track(id = "qq_001abc", neteaseId = "777", qq = QqMeta(mid = "midX"))
        var songUrlCalls = 0
        h.api.neteaseHandler = { _, _ ->
            songUrlCalls++
            json("""{"code":200,"data":[{"id":"777","url":null,"unlockFailed":true}]}""")
        }
        assertEquals(
            "http://srv.local/qq/stream?mid=midX&prefer=best",
            h.resolver.audioUrl("qq_001abc", track).url,
        )
        assertEquals(1, songUrlCalls)   // 环回闸生效——song_url 只打一次
    }

    @Test
    fun `audioUrl - 网易数字 id 单曲懒请求并 absolutize`() = runTest {
        val h = newHarness()
        h.api.neteaseHandler = { name, params ->
            assertEquals("song_url", name)
            assertEquals("12345", params["id"])
            json("""{"code":200,"data":[{"id":"12345","url":"/proxy/x.mp3","br":320000}]}""")
        }
        assertEquals(
            "http://srv.local/proxy/x.mp3",
            h.resolver.audioUrl("12345", null).url,
        )
    }

    @Test
    fun `audioUrl - 未知前缀抛 UNSUPPORTED_ID`() = runTest {
        val h = newHarness()
        val e = assertFailsWith<DownloadUnplayableException> {
            h.resolver.audioUrl("spotify_xyz", null)
        }
        assertEquals("UNSUPPORTED_ID", e.reason)
    }

    @Test
    fun `audioUrl - 无 base 抛 NO_SERVER_URL`() = runTest {
        val api = FakeMeowSyncApi()
        val resolver = ApiDownloadPlanResolver(
            api = api,
            music = MusicRepository(api, JsonUtil.json),
            serverUrlProvider = FakeServerUrlProvider(null),   // base 缺失 → base() 抛
            settings = testSettingsRepository(),
            json = JsonUtil.json,
            prober = testArtifactProber(api, FakeServerUrlProvider(null)),
        )
        val e = assertFailsWith<DownloadUnplayableException> {
            resolver.audioUrl("file_ab12", null)
        }
        assertEquals("NO_SERVER_URL", e.reason)
    }

    // ── 网易 isPlayable 判定链（§8.6 回退）──

    @Test
    fun `audioUrl - 网易不可播回退同曲 bilibili 凭据`() = runTest {
        val h = newHarness()
        h.api.neteaseHandler = { _, _ ->
            json("""{"code":200,"data":[{"id":"12345","url":null,"unlockFailed":true}]}""")
        }
        val track = Track(id = "12345", bilibili = BilibiliMeta(bvid = "BVfb", page = 2))
        assertEquals(
            "http://srv.local/bilibili/stream?bvid=BVfb&p=2&kind=audio",
            h.resolver.audioUrl("12345", track).url,
        )
    }

    @Test
    fun `audioUrl - 网易不可播降档 192000 重试`() = runTest {
        val h = newHarness()
        val brs = mutableListOf<String>()
        h.api.neteaseHandler = { _, params ->
            brs += params["br"] ?: "?"
            if (params["br"] == "320000") {
                json("""{"code":200,"data":[{"id":"12345","url":null,"unlockFailed":true}]}""")
            } else {
                json("""{"code":200,"data":[{"id":"12345","url":"/ok.mp3"}]}""")
            }
        }
        assertEquals("http://srv.local/ok.mp3", h.resolver.audioUrl("12345", null).url)
        assertEquals(listOf("320000", "192000"), brs)   // 降档一次到 QUALITY_STANDARD
    }

    @Test
    fun `audioUrl - 试听片段 TRIAL_ONLY 与解锁失败 UNLOCK_FAILED`() = runTest {
        val h = newHarness()
        // freeTrialInfo 非空 → TRIAL_ONLY（降档重试后仍不可播）
        h.api.neteaseHandler = { _, _ ->
            json("""{"code":200,"data":[{"id":"10001","url":null,"freeTrialInfo":{"start":0,"end":30}}]}""")
        }
        // 标准档起步→降档分支不进（br==QUALITY_STANDARD 即不再重试）
        h.settings.setAudioQuality(SettingsRepository.QUALITY_STANDARD)
        val e1 = assertFailsWith<DownloadUnplayableException> {
            h.resolver.audioUrl("10001", null)
        }
        assertEquals("TRIAL_ONLY", e1.reason)

        // 无凭据无可播 → UNLOCK_FAILED
        h.api.neteaseHandler = { _, _ ->
            json("""{"code":200,"data":[{"id":"10002","url":null,"unlockFailed":true}]}""")
        }
        val e2 = assertFailsWith<DownloadUnplayableException> {
            h.resolver.audioUrl("10002", null)
        }
        assertEquals("UNLOCK_FAILED", e2.reason)
    }

    @Test
    fun `audioUrl - 时长启发式残片同归 TRIAL_ONLY（F-02 共享 isTrialLike）`() = runTest {
        // R1-F-02 复现面：unlock 失败清链但上游残留 time≤60s && fee>0 且
        // freeTrialInfo==null——试听腿 isTrialLike 归 TRIAL_ONLY，下载腿
        // 旧半截判据（仅 freeTrialInfo）归 UNLOCK_FAILED；共享谓词后同归
        val h = newHarness()
        h.settings.setAudioQuality(SettingsRepository.QUALITY_STANDARD)   // 免降档重试
        h.api.neteaseHandler = { _, _ ->
            json(
                """{"code":200,"data":[{"id":"10001","url":null,"time":30000,"fee":1,""" +
                    """"unlockFailed":true}]}""",
            )
        }
        val e = assertFailsWith<DownloadUnplayableException> {
            h.resolver.audioUrl("10001", null)
        }
        assertEquals("TRIAL_ONLY", e.reason)
    }

    @Test
    fun `audioUrl - 网易 id 查无结果 NOT_FOUND`() = runTest {
        val h = newHarness()
        h.api.neteaseHandler = { _, _ -> json("""{"code":200,"data":[]}""") }
        val e = assertFailsWith<DownloadUnplayableException> {
            h.resolver.audioUrl("99999", null)
        }
        assertEquals("NOT_FOUND", e.reason)
    }

    // ── F-03/R1 单快照：br 与 base 顶层各取一次贯穿全链 ──

    @Test
    fun `audioUrl - 单快照：song_url 期间切档不混搭 prefer`() = runTest {
        // 快照 br=192000（STANDARD）；song_url 应答途中用户切 HIGH——
        // 旧实现 qqStreamUrl 现场重读 audioQuality 会搭 prefer=best 混档；
        // 单快照下回退端点仍按摘头时 br 产参（同试听腿 preferBest(br)）。
        // handler 非挂起——runBlocking 直落内存 DataStore（updateData 内联
        // 完成不进调度器，确定性成立）
        val h = newHarness()
        h.settings.setAudioQuality(SettingsRepository.QUALITY_STANDARD)
        h.api.neteaseHandler = { _, _ ->
            runBlocking { h.settings.setAudioQuality(SettingsRepository.QUALITY_HIGH) }
            json("""{"code":200,"data":[{"id":"12345","url":null,"unlockFailed":true}]}""")
        }
        val track = Track(id = "12345", qq = QqMeta(mid = "midX"))
        assertEquals(
            "http://srv.local/qq/stream?mid=midX",          // 无 prefer=best
            h.resolver.audioUrl("12345", track).url,
        )
    }

    @Test
    fun `audioUrl - 单快照：song_url 期间切服回退端点仍指旧 base`() = runTest {
        // 快照 base=old.local；song_url 应答途中换服——旧实现 providerFallback
        // 现场重取 base() 会把回退端点指向新服（song_url 却打在旧服）；
        // 单快照下整链同一 base（同试听腿 S3-1「解析中途切服不写错键」口径）
        val api = FakeMeowSyncApi()
        val provider = FakeServerUrlProvider("http://old.local/")
        val resolver = ApiDownloadPlanResolver(
            api = api,
            music = MusicRepository(api, JsonUtil.json),
            serverUrlProvider = provider,
            settings = testSettingsRepository(),
            json = JsonUtil.json,
            prober = testArtifactProber(api, provider),
        )
        api.neteaseHandler = { _, _ ->
            provider.url = "http://new.local/"
            json("""{"code":200,"data":[{"id":"12345","url":null,"unlockFailed":true}]}""")
        }
        val track = Track(id = "12345", bilibili = BilibiliMeta(bvid = "BVfb", page = 2))
        assertEquals(
            "http://old.local/bilibili/stream?bvid=BVfb&p=2&kind=audio",
            resolver.audioUrl("12345", track).url,
        )
    }

    // ── lyricsArtifact 级联与端点 ──

    @Test
    fun `lyricsArtifact - file_ 走 kind-lyrics 工件端点`() = runTest {
        val h = newHarness()
        val a = h.resolver.lyricsArtifact("file_ab12", null) as RemoteArtifact.Url
        assertEquals(
            "http://srv.local/downloads/songs/file_ab12/file?playlistId=local_uploads&kind=lyrics",
            a.url,
        )
    }

    @Test
    fun `lyricsArtifact - qq_ 走动态代理 qq-lyric 文本且豁免 UI 直等档`() = runTest {
        val h = newHarness()
        h.api.neteaseHandler = { name, params ->
            assertEquals("qq/lyric", name)
            assertEquals("001abc", params["mid"])
            json("""{"code":200,"lyric":"[00:00] 词"}""")
        }
        val a = h.resolver.lyricsArtifact("qq_001abc", null)
        assertEquals("[00:00] 词", (a as RemoteArtifact.Text).content)
        // 下载侧非 UI 直等——钉 exemptUiRequestTimeout 置位（豁免 §6.4b 20s 硬顶，
        // 复原裸 OkHttp 基线无总时限口径）；UI 侧 qqBundle 不置位保持 20s 档
        assertEquals(listOf(true), h.api.neteaseExemptFlags)
    }

    @Test
    fun `lyricsArtifact - qq_ 缺 base 抛 NO_SERVER_URL`() = runTest {
        val api = FakeMeowSyncApi()
        val resolver = ApiDownloadPlanResolver(
            api = api,
            music = MusicRepository(api, JsonUtil.json),
            serverUrlProvider = FakeServerUrlProvider(null),   // base 缺失 → base() 抛
            settings = testSettingsRepository(),
            json = JsonUtil.json,
            prober = testArtifactProber(api, FakeServerUrlProvider(null)),
        )
        // 基线裸 OkHttp 径 `base()` 首句同语义——mid 解析在前、base 校验在后
        val e = assertFailsWith<DownloadUnplayableException> {
            resolver.lyricsArtifact("qq_001abc", null)
        }
        assertEquals("NO_SERVER_URL", e.reason)
    }

    @Test
    fun `lyricsArtifact - 网易 lyric-lyric_new-external 级联`() = runTest {
        val h = newHarness()
        val track = Track(id = "12345", name = "歌名", dt = 200_000)
        // 第一级命中即短路
        h.api.neteaseHandler = { name, _ ->
            when (name) {
                "lyric" -> json("""{"code":200,"lrc":{"lyric":"primary"}}""")
                else -> error("unexpected $name")
            }
        }
        assertEquals("primary", (h.resolver.lyricsArtifact("12345", track) as RemoteArtifact.Text).content)

        // 第一级空 → lyric_new 命中
        h.api.neteaseHandler = { name, _ ->
            when (name) {
                "lyric" -> json("""{"code":200,"lrc":{"lyric":""}}""")
                "lyric_new" -> json("""{"code":200,"lrc":{"lyric":"alt"}}""")
                else -> error("unexpected $name")
            }
        }
        assertEquals("alt", (h.resolver.lyricsArtifact("12345", track) as RemoteArtifact.Text).content)

        // 两级皆空 → external
        h.api.neteaseHandler = { name, _ ->
            when (name) {
                "lyric", "lyric_new" -> json("""{"code":200,"lrc":{"lyric":""}}""")
                else -> error("unexpected $name")
            }
        }
        h.api.externalLyricHandler = { id, title, _, dur ->
            assertEquals("12345", id); assertEquals("歌名", title); assertEquals(200, dur)
            ExternalLyricResponse(code = 200, lrc = "ext")
        }
        assertEquals("ext", (h.resolver.lyricsArtifact("12345", track) as RemoteArtifact.Text).content)

        // 三级皆空 → null
        h.api.externalLyricHandler = { _, _, _, _ -> ExternalLyricResponse(code = 200) }
        assertNull(h.resolver.lyricsArtifact("12345", track))
    }

    @Test
    fun `lyricsArtifact - bv_ 仅 external 链且 track 缺失跳过`() = runTest {
        val h = newHarness()
        assertNull(h.resolver.lyricsArtifact("bv_BV1ab", null))   // 无 track → null
        h.api.externalLyricHandler = { _, _, _, _ ->
            ExternalLyricResponse(code = 200, plain = "ext")
        }
        val track = Track(id = "bv_BV1ab", name = "b 曲")
        assertEquals("ext", (h.resolver.lyricsArtifact("bv_BV1ab", track) as RemoteArtifact.Text).content)
        // 名字空白 → external 也不打（与 android 同口径）
        assertNull(h.resolver.lyricsArtifact("bv_BV1ab", track.copy(name = "")))
    }

    // ── coverArtifact ──

    @Test
    fun `coverArtifact - file_ kind-cover 端点与 hasCover 门`() = runTest {
        val h = newHarness()
        val track = Track(id = "file_ab12", file = FileMeta(hasCover = true, coverV = 7))
        val a = h.resolver.coverArtifact(track) as RemoteArtifact.Url
        assertEquals(
            "http://srv.local/downloads/songs/file_ab12/file?playlistId=local_uploads&kind=cover&v=7",
            a.url,
        )
        assertNull(h.resolver.coverArtifact(track.copy(file = FileMeta(hasCover = false))))
        assertNull(h.resolver.coverArtifact(null))
    }

    @Test
    fun `coverArtifact - 外部原图 http 升级 https 后过 img-proxy 白名单门`() = runTest {
        val h = newHarness()
        // 白名单图床（ytimg）：http→https 升级后走 <base>/img-proxy?url=<编码后原图>
        // （proxiedCoverUrl 代取口径——直连白名单图床在客户端环境会裂图）
        val a = h.resolver.coverArtifact(
            Track(id = "12345", picUrl = "http://i.ytimg.com/vi/x/hqdefault.jpg"),
        ) as RemoteArtifact.Url
        assertEquals(
            "http://srv.local/img-proxy?url=https%3A%2F%2Fi.ytimg.com%2Fvi%2Fx%2Fhqdefault.jpg",
            a.url,
        )
        // 白名单外 host → fail-closed 归 null（封面侧车跳过，不放设备直连源站）
        assertNull(
            h.resolver.coverArtifact(Track(id = "12345", picUrl = "https://img.cdn/y.jpg")),
        )
        assertNull(h.resolver.coverArtifact(Track(id = "12345")))
    }
}
