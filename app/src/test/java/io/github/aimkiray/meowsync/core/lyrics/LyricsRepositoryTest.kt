package io.github.aimkiray.meowsync.core.lyrics

import io.github.aimkiray.meowsync.core.data.LocalFileLocator
import io.github.aimkiray.meowsync.core.model.AiLyricTranslateResponse
import io.github.aimkiray.meowsync.core.model.AiStatusResponse
import io.github.aimkiray.meowsync.core.model.Artist
import io.github.aimkiray.meowsync.core.model.BilibiliMeta
import io.github.aimkiray.meowsync.core.model.ExternalLyricResponse
import io.github.aimkiray.meowsync.core.model.LyricCandidate
import io.github.aimkiray.meowsync.core.model.LyricCandidatesResponse
import io.github.aimkiray.meowsync.core.model.LyricManualHitResponse
import io.github.aimkiray.meowsync.core.model.LyricManualPickBody
import io.github.aimkiray.meowsync.core.model.ManualLyricHit
import io.github.aimkiray.meowsync.core.model.MatchedSong
import io.github.aimkiray.meowsync.core.model.MatchStateResponse
import io.github.aimkiray.meowsync.core.model.OkResponse
import io.github.aimkiray.meowsync.core.model.QqMeta
import io.github.aimkiray.meowsync.core.model.RetryMatchBody
import io.github.aimkiray.meowsync.core.model.RetryMatchData
import io.github.aimkiray.meowsync.core.model.RetryMatchResponse
import io.github.aimkiray.meowsync.core.model.SongMetaBody
import io.github.aimkiray.meowsync.core.model.SongMetaResponse
import io.github.aimkiray.meowsync.core.model.Track
import io.github.aimkiray.meowsync.core.model.YoutubeMeta
import io.github.aimkiray.meowsync.core.network.ApiException
import io.github.aimkiray.meowsync.core.network.MusicRepository
import io.github.aimkiray.meowsync.core.playback.FakeLocalFileLocator
import io.github.aimkiray.meowsync.core.playback.FakeMeowSyncApi
import io.github.aimkiray.meowsync.core.util.JsonUtil
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** §10.3 取词链：local 工件 → /qq/lyric → /lyric（+tlyric/romalrc）→ /lyric/external 级联 */
class LyricsRepositoryTest {

    @get:Rule val tmp = TemporaryFolder()

    private lateinit var api: FakeMeowSyncApi
    private lateinit var downloads: FakeLocalFileLocator
    private lateinit var repo: LyricsRepository

    private fun lrcJson(lyric: String? = null, tlyric: String? = null, romalrc: String? = null): JsonObject =
        JsonUtil.json.parseToJsonElement(
            buildString {
                append("""{"code":200""")
                if (lyric != null) append(""","lrc":{"lyric":${JsonUtil.json.encodeToString(lyric)}}""")
                if (tlyric != null) append(""","tlyric":{"lyric":${JsonUtil.json.encodeToString(tlyric)}}""")
                if (romalrc != null) append(""","romalrc":{"lyric":${JsonUtil.json.encodeToString(romalrc)}}""")
                append("}")
            },
        ).jsonObject

    private fun qqJson(lyric: String? = null, trans: String? = null): JsonObject =
        JsonUtil.json.parseToJsonElement(
            buildString {
                append("""{"code":200""")
                if (lyric != null) append(""","lyric":${JsonUtil.json.encodeToString(lyric)}""")
                if (trans != null) append(""","trans":${JsonUtil.json.encodeToString(trans)}""")
                append("}")
            },
        ).jsonObject

    @Before
    fun setUp() {
        api = FakeMeowSyncApi()
        downloads = FakeLocalFileLocator()
        repo = LyricsRepository(api, MusicRepository(api, JsonUtil.json), downloads, JsonUtil.json)
        api.neteaseHandler = { name, _ -> error("unexpected $name") }
        api.externalLyricHandler = { _, _, _, _ -> ExternalLyricResponse(404) }
    }

    // ── file_：本地下载歌词工件 ──

    @Test
    fun `file_ 曲读本地 lrc 工件`() = runTest {
        val f = tmp.newFile("file_x.lrc").apply {
            writeText("[00:01.00]本地词\n[00:02.00]第二行")
        }
        downloads.lyricFiles["file_x"] = f
        val r = repo.fetch(Track(id = "file_x"))
        assertTrue(r.synced)
        assertEquals(LyricsRepository.SOURCE_LOCAL, r.source)
        assertEquals(listOf(1000L, 2000L), r.lines.map { it.timeMs })
        assertEquals("本地词", r.lines[0].text)
    }

    @Test
    fun `file_ 曲无工件返回 Empty 且不落外链`() = runTest {
        val r = repo.fetch(Track(id = "file_none"))
        assertTrue(r.lines.isEmpty())
        // 仅服务端歌词工件兜底一跳（默认 handler 抛错归一 Empty）——不级联外链
        assertTrue(api.calls.none { it.startsWith("neteaseApi") })
        assertTrue(api.calls.none { it.startsWith("externalLyric") })
        assertEquals(1, api.calls.count { it.startsWith("fileSongArtifact") })
    }

    @Test
    fun `file_ 无本地工件 - 服务端 lyrics 工件兜底`() = runTest {
        api.fileArtifactHandler = { id, playlistId, kind ->
            assertEquals("file_srv", id)
            assertEquals("local_uploads", playlistId)
            assertEquals("lyrics", kind)
            "[00:01.00]远端词\n[00:02.00]第二行"
        }
        val r = repo.fetch(Track(id = "file_srv"))
        assertTrue(r.synced)
        assertEquals(LyricsRepository.SOURCE_LOCAL, r.source)
        assertEquals(listOf(1000L, 2000L), r.lines.map { it.timeMs })
        assertEquals("远端词", r.lines[0].text)
        // 远端工件原文即 rawLrc（file_ 词源即工件本身）
        assertEquals("[00:01.00]远端词\n[00:02.00]第二行", repo.rawLrc(Track(id = "file_srv")))
        // 非空结果已落 bundleCache：rawLrc + 二次 fetch 零追加 fileSongArtifact 调用
        val r2 = repo.fetch(Track(id = "file_srv"))
        assertEquals(r, r2)
        assertEquals(1, api.calls.count { it.startsWith("fileSongArtifact") })
    }

    @Test
    fun `file_ 本地命中不打网络`() = runTest {
        val f = tmp.newFile("file_hit.lrc").apply { writeText("[00:01.00]本地词") }
        downloads.lyricFiles["file_hit"] = f
        api.fileArtifactHandler = { _, _, _ -> error("unexpected") }
        val r = repo.fetch(Track(id = "file_hit"))
        assertTrue(r.synced)
        assertEquals("本地词", r.lines[0].text)
        assertTrue(api.calls.none { it.startsWith("fileSongArtifact") })
    }

    @Test
    fun `file_ 服务端 404-异常 - 空词`() = runTest {
        api.fileArtifactHandler = { _, _, _ -> error("boom 404") }
        val r = repo.fetch(Track(id = "file_404"))
        assertTrue(r.lines.isEmpty())
        assertFalse(r.synced)
        assertEquals(1, api.calls.count { it.startsWith("fileSongArtifact") })
        // 空行结果不落 bundleCache——重查重打服务端兜底跳
        repo.fetch(Track(id = "file_404"))
        assertEquals(2, api.calls.count { it.startsWith("fileSongArtifact") })
    }

    @Test
    fun `file_ 服务端纯文本 - 非同步词`() = runTest {
        api.fileArtifactHandler = { _, _, _ -> "纯文本一行\n纯文本二行" }
        val r = repo.fetch(Track(id = "file_txt"))
        assertFalse(r.synced)
        assertEquals(LyricsRepository.SOURCE_LOCAL, r.source)
        assertEquals(2, r.lines.size)
        assertTrue(r.lines.all { it.timeMs == -1L })
    }

    @Test
    fun `file_ 曲纯文本工件回退 synced=false`() = runTest {
        val f = tmp.newFile("file_p.lrc").apply { writeText("第一行\n第二行") }
        downloads.lyricFiles["file_p"] = f
        val r = repo.fetch(Track(id = "file_p"))
        assertFalse(r.synced)
        assertEquals(2, r.lines.size)
        assertTrue(r.lines.all { it.timeMs == -1L })
    }

    // ── S8 本地优先：非 file_ 已下载曲 .lrc 工件先于一切网络分支 ──

    @Test
    fun `netease 曲本地 lrc 工件优先 - 不打网络`() = runTest {
        val f = tmp.newFile("33894312.lrc").apply {
            writeText("[00:01.00]本地词\n[00:02.00]第二行")
        }
        downloads.lyricFiles["33894312"] = f
        api.neteaseHandler = { name, _ -> error("unexpected $name") }
        api.externalLyricHandler = { _, _, _, _ -> error("unexpected external") }
        val r = repo.fetch(
            Track(id = "33894312", name = "晴天", ar = listOf(Artist(name = "周杰伦"))),
        )
        assertTrue(r.synced)
        assertEquals(LyricsRepository.SOURCE_LOCAL, r.source)
        assertEquals(listOf(1000L, 2000L), r.lines.map { it.timeMs })
        assertEquals("本地词", r.lines[0].text)
        // manual 覆盖层读口置顶是链顶唯一合法调用（未绑归 null 落本地支）
        assertTrue(api.calls.all { it.startsWith("manualLyric") })
    }

    @Test
    fun `netease 曲本地 lrc 命中 - rawLrc 携工件原文`() = runTest {
        val f = tmp.newFile("33894313.lrc").apply {
            writeText("[00:01.00]本地词\n[00:01.00]译文行")
        }
        downloads.lyricFiles["33894313"] = f
        val track = Track(id = "33894313")
        val r = repo.fetch(track)
        assertTrue(r.synced)
        // LocalHit/Bundle(local.result, raw=local.text) 直钉——raw 是工件原文
        // verbatim（合并形态落盘材料），不是剥戳后的行集
        assertEquals("[00:01.00]本地词\n[00:01.00]译文行", repo.rawLrc(track))
    }

    @Test
    fun `qq 曲本地 lrc 工件优先 - 不打 qq lyric`() = runTest {
        val f = tmp.newFile("qq_m1.lrc").apply { writeText("[00:01.00]本地词") }
        downloads.lyricFiles["qq_m1"] = f
        api.neteaseHandler = { name, _ -> error("unexpected $name") }
        val r = repo.fetch(Track(id = "qq_m1", qq = QqMeta(mid = "m1")))
        assertTrue(r.synced)
        assertEquals(LyricsRepository.SOURCE_LOCAL, r.source)
        assertEquals("本地词", r.lines[0].text)
        assertTrue(api.calls.all { it.startsWith("manualLyric") })
    }

    @Test
    fun `netease 曲本地纯文本工件 - 非同步词不打网络`() = runTest {
        val f = tmp.newFile("88.lrc").apply { writeText("第一行\n第二行") }
        downloads.lyricFiles["88"] = f
        api.neteaseHandler = { name, _ -> error("unexpected $name") }
        val r = repo.fetch(Track(id = "88"))
        assertFalse(r.synced)
        assertEquals(LyricsRepository.SOURCE_LOCAL, r.source)
        assertEquals(2, r.lines.size)
        assertTrue(r.lines.all { it.timeMs == -1L })
        assertTrue(api.calls.all { it.startsWith("manualLyric") })   // 仅 manual 闸读口
    }

    @Test
    fun `netease 曲本地工件退化空白 - 落回在线链`() = runTest {
        // 空白/无词行工件不算命中——落回 /lyric 在线链（与 file_ 兜底同口径）
        val f = tmp.newFile("77.lrc").apply { writeText("   \n\n") }
        downloads.lyricFiles["77"] = f
        api.neteaseHandler = { name, _ ->
            assertEquals("lyric", name)
            lrcJson(lyric = "[00:01.00]在线词")
        }
        val r = repo.fetch(Track(id = "77"))
        assertTrue(r.synced)
        assertEquals(LyricsRepository.SOURCE_NETEASE, r.source)
        assertEquals("在线词", r.lines[0].text)
        assertEquals(1, api.calls.count { it.startsWith("neteaseApi") })
    }

    @Test
    fun `netease 曲无本地工件 - 在线链行为不变`() = runTest {
        api.neteaseHandler = { name, _ ->
            assertEquals("lyric", name)
            lrcJson(lyric = "[00:01.00]在线词")
        }
        val r = repo.fetch(Track(id = "78"))
        assertTrue(r.synced)
        assertEquals(LyricsRepository.SOURCE_NETEASE, r.source)
        assertEquals("在线词", r.lines[0].text)
    }

    // ── QQ：/qq/lyric 两段路径 ──

    @Test
    fun `qq 曲走 qq-lyric lyric+trans 合并`() = runTest {
        api.neteaseHandler = { name, params ->
            assertEquals("qq/lyric", name)
            assertEquals("mid9", params["mid"])
            qqJson(lyric = "[00:01.00]主词", trans = "[00:01.20]译词")
        }
        val r = repo.fetch(Track(id = "qq_mid9"))
        assertTrue(r.synced)
        assertEquals(LyricsRepository.SOURCE_QQ, r.source)
        assertEquals(1, r.lines.size)
        assertEquals("主词", r.lines[0].text)
        assertEquals("译词", r.lines[0].translation)
        // rawLrc 返回未合并主词原文
        val raw = repo.rawLrc(Track(id = "qq_mid9"))
        assertEquals("[00:01.00]主词", raw)
    }

    // ── 网易云：/lyric + tlyric 合并 ──

    @Test
    fun `网易云 lrc+tlyric 合并 - tlyric 用主词 offset 兜底`() = runTest {
        api.neteaseHandler = { name, _ ->
            assertEquals("lyric", name)
            lrcJson(
                lyric = "[offset:+1000]\n[00:11.00]主词",
                tlyric = "[00:11.10]译词",
            )
        }
        val r = repo.fetch(Track(id = "123"))
        assertTrue(r.synced)
        assertEquals(LyricsRepository.SOURCE_NETEASE, r.source)
        assertEquals(1, r.lines.size)
        assertEquals(10000L, r.lines[0].timeMs)       // 11000-1000
        // 译词经主词 offset 兜底 → 10100ms，距主行 100ms < 500ms → 附着
        assertEquals("译词", r.lines[0].translation)
    }

    @Test
    fun `网易云 lrc 空 - 级联 externalLyric`() = runTest {
        api.neteaseHandler = { _, _ -> lrcJson() }              // lrc=null → primary 空
        api.externalLyricHandler = { id, title, artist, dur ->
            assertEquals("555", id)
            ExternalLyricResponse(
                code = 200,
                lrc = "[00:03.00]外部词",
                source = "musicxmatch",
                extId = "mx-1",
            )
        }
        val r = repo.fetch(Track(id = "555", name = "歌", dt = 200_000))
        assertTrue(r.synced)
        assertEquals("musicxmatch", r.source)
        assertEquals("mx-1", r.extId)
        assertEquals("外部词", r.lines[0].text)
    }

    @Test
    fun `external synced=false 时走 plain 分行`() = runTest {
        api.neteaseHandler = { _, _ -> lrcJson() }
        api.externalLyricHandler = { _, _, _, _ ->
            ExternalLyricResponse(
                code = 200, synced = false,
                plain = "纯文本第一行\n纯文本第二行", source = "lrclib",
            )
        }
        val r = repo.fetch(Track(id = "556"))
        assertFalse(r.synced)
        assertEquals(2, r.lines.size)
        assertTrue(r.lines.all { it.timeMs == -1L })
    }

    @Test
    fun `external lrc 无轴有字 - plain 缺席拿 lrc 兜底非空词稿`() = runTest {
        api.neteaseHandler = { _, _ -> lrcJson() }
        api.externalLyricHandler = { _, _, _, _ ->
            // synced 未声明 + lrc 文无有效时间戳（extParsed 空）、plain 缺席——
            // web `plainLyricLines(plain || lrc)` 同口径拿 lrc 取字兜底：有字无轴仍可读
            ExternalLyricResponse(
                code = 200,
                lrc = "无时间戳第一行\n无时间戳第二行",
                source = "lrclib", extId = "lrclib_9",
            )
        }
        val r = repo.fetch(Track(id = "557"))
        assertFalse(r.synced)
        assertEquals(listOf("无时间戳第一行", "无时间戳第二行"), r.lines.map { it.text })
        assertTrue(r.lines.all { it.timeMs == -1L })
        assertEquals("lrclib_9", r.extId)
    }

    @Test
    fun `全链路失败归一 Empty`() = runTest {
        api.neteaseHandler = { _, _ -> error("lyric boom") }
        api.externalLyricHandler = { _, _, _, _ -> ExternalLyricResponse(404) }
        val r = repo.fetch(Track(id = "999"))
        assertTrue(r.lines.isEmpty())
        assertNull(r.source)
    }

    // ── A1：非网易云数字 id 跳过必败 /lyric 直走 external ──

    @Test
    fun `yt_ 曲跳过 lyric 直走 external - 不打 neteaseApi`() = runTest {
        api.externalLyricHandler = { id, _, _, _ ->
            assertEquals("yt_abcdefg", id)
            ExternalLyricResponse(200, lrc = "[00:03.00]外部词", source = "ytm", extId = "ytm_x1")
        }
        val r = repo.fetch(Track(id = "yt_abcdefg"))
        assertTrue(r.synced)
        assertEquals("外部词", r.lines[0].text)
        assertEquals("ytm_x1", r.extId)
        assertTrue(api.calls.none { it.startsWith("neteaseApi") })
        assertEquals(1, api.calls.count { it.startsWith("externalLyric") })
    }

    @Test
    fun `bv_ 曲同样跳过 lyric 直走 external`() = runTest {
        api.externalLyricHandler = { _, _, _, _ ->
            ExternalLyricResponse(200, lrc = "[00:03.00]外部词", source = "lrclib")
        }
        val r = repo.fetch(Track(id = "bv_BV1abc"))
        assertTrue(r.synced)
        assertTrue(api.calls.none { it.startsWith("neteaseApi") })
    }

    @Test
    fun `非数字 id 打 neteaseApi 则断言失败`() = runTest {
        // 显式断言失败 handler——若 yt_ id 误打 /lyric 而 runCatching 吞掉，
        // calls 记录仍是强证据；双保险
        api.neteaseHandler = { name, _ -> error("unexpected $name") }
        api.externalLyricHandler = { _, _, _, _ -> ExternalLyricResponse(404) }
        repo.fetch(Track(id = "yt_abcdefg"))
        assertTrue(api.calls.none { it.startsWith("neteaseApi") })
    }

    // ── A2：bundle 级缓存 ──

    @Test
    fun `命中缓存二次 fetch 与 rawLrc 零网络调用`() = runTest {
        api.neteaseHandler = { _, _ -> lrcJson(lyric = "[00:01.00]主词") }
        val r1 = repo.fetch(Track(id = "777"))
        assertTrue(r1.synced)
        val callsAfterFirst = api.calls.size
        val r2 = repo.fetch(Track(id = "777"))
        assertEquals(r1, r2)
        assertEquals("[00:01.00]主词", repo.rawLrc(Track(id = "777")))
        assertEquals(callsAfterFirst, api.calls.size)     // 缓存命中 + rawLrc 同享 → 零新请求
    }

    @Test
    fun `Empty 结果不缓存 - 重查重走外链`() = runTest {
        api.neteaseHandler = { _, _ -> lrcJson() }        // lrc 空 → external 级联
        api.externalLyricHandler = { _, _, _, _ -> ExternalLyricResponse(404) }
        val r1 = repo.fetch(Track(id = "888"))
        assertTrue(r1.lines.isEmpty())
        val callsAfterEmpty = api.calls.size
        repo.fetch(Track(id = "888"))
        assertTrue(api.calls.size > callsAfterEmpty)      // Empty 不缓存 → 重打（服务端负缓存兜底）
    }

    @Test
    fun `external synced=false 空行退化结果不缓存 - 重查重打`() = runTest {
        api.neteaseHandler = { _, _ -> lrcJson() }
        var n = 0
        api.externalLyricHandler = { _, _, _, _ ->
            n++
            // synced=false 但 plain 全空白 → lines 空、source/extId 非空 → ≠ Empty
            ExternalLyricResponse(
                code = 200, synced = false,
                plain = "  ", source = "lrclib", extId = "lrclib_1",
            )
        }
        val r1 = repo.fetch(Track(id = "889"))
        assertFalse(r1.synced)
        assertTrue(r1.lines.isEmpty())
        repo.fetch(Track(id = "889"))
        assertEquals(2, n)                                 // 退化空行同样不落 LRU
    }

    @Test
    fun `local 空白工件退化空行结果不缓存`() = runTest {
        val f = tmp.newFile("file_blank.lrc").apply { writeText("   \n\t  ") }
        var probes = 0
        val counting = object : LocalFileLocator by FakeLocalFileLocator() {
            override suspend fun lyricsFile(trackId: String): File? {
                probes++
                return f
            }
        }
        val localRepo = LyricsRepository(
            api, MusicRepository(api, JsonUtil.json), counting, JsonUtil.json,
        )
        val r1 = localRepo.fetch(Track(id = "file_blank"))
        assertFalse(r1.synced)
        assertTrue(r1.lines.isEmpty())                     // 空行 + source=local → ≠ Empty
        localRepo.fetch(Track(id = "file_blank"))
        assertEquals(2, probes)                            // 不缓存 → 重读工件
    }

    // ── A2：bundleInflight 在途去重 / follower 重试 ──

    @Test
    fun `bundleInflight 并发去重 - 两并发 fetch 共享在途请求`() = runTest {
        val f = tmp.newFile("file_c.lrc").apply { writeText("[00:01.00]词") }
        val gate = CompletableDeferred<Unit>()
        var probes = 0
        val gated = object : LocalFileLocator by FakeLocalFileLocator() {
            override suspend fun lyricsFile(trackId: String): File? {
                probes++
                gate.await()
                return f
            }
        }
        val localRepo = LyricsRepository(
            api, MusicRepository(api, JsonUtil.json), gated, JsonUtil.json,
        )
        val d1 = async { localRepo.fetch(Track(id = "file_c")) }
        val d2 = async { localRepo.fetch(Track(id = "file_c")) }
        runCurrent()                                       // d1 挂 gate；d2 await 同一 deferred
        assertEquals(1, probes)
        gate.complete(Unit)
        assertEquals("词", d1.await().lines[0].text)
        assertEquals(d1.await(), d2.await())
        assertEquals(1, probes)                            // 底层只取一次
    }

    @Test
    fun `bundleInflight leader 失败 follower 不传染 - 自领重试成功`() = runTest {
        val f = tmp.newFile("file_f.lrc").apply { writeText("[00:01.00]词") }
        val gate = CompletableDeferred<Unit>()
        var calls = 0
        val flaky = object : LocalFileLocator by FakeLocalFileLocator() {
            override suspend fun lyricsFile(trackId: String): File? {
                calls++
                gate.await()
                if (calls == 1) error("boom")              // 首飞（leader）炸
                return f
            }
        }
        val localRepo = LyricsRepository(
            api, MusicRepository(api, JsonUtil.json), flaky, JsonUtil.json,
        )
        // runCatching 进 async：deferred 携普通 Result——失败子协程异常不走 scope 上报
        val d1 = async { runCatching { localRepo.fetch(Track(id = "file_f")) } }
        val d2 = async { runCatching { localRepo.fetch(Track(id = "file_f")) } }
        runCurrent()                                       // d1 挂 gate；d2 await d1 deferred
        gate.complete(Unit)
        assertTrue(d1.await().isFailure)                   // leader 异常原样外抛
        assertEquals("词", d2.await().getOrThrow().lines[0].text) // follower 摘牌重试自领成功
        assertEquals(2, calls)
    }

    // ── A3：AI 译文 ──

    @Test
    fun `translatableLyricId - extId 前缀优先`() {
        val result = LyricsResult(
            lines = listOf(LyricLine(1000, "x")),
            synced = true,
            extId = "ytm_abc",
        )
        assertEquals("ytm_abc", repo.translatableLyricId(Track(id = "yt_abcdefg"), result))
        assertEquals(
            "lrclib_9",
            repo.translatableLyricId(Track(id = "999"), result.copy(extId = "lrclib_9")),
        )
        assertEquals(
            "kugou_2",
            repo.translatableLyricId(Track(id = "999"), result.copy(extId = "kugou_2")),
        )
    }

    @Test
    fun `translatableLyricId - extId 不匹配回退 trackId 数字与 qq`() {
        val result = LyricsResult(listOf(LyricLine(1000, "x")), synced = true, extId = "mx-1")
        assertEquals("555", repo.translatableLyricId(Track(id = "555"), result))
        assertEquals("qq_mid9", repo.translatableLyricId(Track(id = "qq_mid9"), result))
        assertNull(repo.translatableLyricId(Track(id = "yt_abcdefg"), result))
        assertNull(repo.translatableLyricId(Track(id = "bv_BV1x"), result.copy(extId = null)))
        assertNull(repo.translatableLyricId(Track(id = "file_x"), result.copy(extId = null)))
    }

    @Test
    fun `translatableLyricId - 数字 id 携 qq 凭据走 qq_mid 而非数字`() {
        val result = LyricsResult(listOf(LyricLine(1000, "x")), synced = true)
        // 数字 id 但 qq != null → bundle 实际走 /qq/lyric → lyric id 必须 qq_<mid>
        assertEquals(
            "qq_m9",
            repo.translatableLyricId(Track(id = "555", qq = QqMeta(mid = "m9")), result),
        )
        // extId 仍最高优先（词源是 external 而非 qq）
        assertEquals(
            "lrclib_9",
            repo.translatableLyricId(
                Track(id = "555", qq = QqMeta(mid = "m9")),
                result.copy(extId = "lrclib_9"),
            ),
        )
    }

    @Test
    fun `lyricTranslation - 会话缓存含 null 负结果 异常不落缓存`() = runTest {
        var n = 0
        api.aiLyricTranslateHandler = { AiLyricTranslateResponse(200, tlyric = null).also { n++ } }
        assertNull(repo.lyricTranslation("ytm_x"))        // skip 语义 null
        assertNull(repo.lyricTranslation("ytm_x"))
        assertEquals(1, n)                                 // 负结果缓存 → 只打一次

        api.aiLyricTranslateHandler = { error("boom") }
        assertNull(repo.lyricTranslation("ytm_y"))         // 异常不缓存
        api.aiLyricTranslateHandler = {
            AiLyricTranslateResponse(200, tlyric = "[00:01.00]译").also { n++ }
        }
        assertEquals("[00:01.00]译", repo.lyricTranslation("ytm_y"))
    }

    @Test
    fun `aiEnabled - 成功才记忆 失败下轮重探`() = runTest {
        var n = 0
        api.aiStatusHandler = { error("down") }
        assertFalse(repo.aiEnabled())                      // 失败不记忆
        api.aiStatusHandler = { AiStatusResponse(200, enabled = true).also { n++ } }
        assertTrue(repo.aiEnabled())                       // 下轮重探成功
        assertTrue(repo.aiEnabled())
        assertEquals(1, n)                                 // 成功态被记忆 → 不再探
    }

    @Test
    fun `aiEnabled=false 成功响应同样记忆 - 只探一次`() = runTest {
        var n = 0
        api.aiStatusHandler = { AiStatusResponse(200, enabled = false).also { n++ } }
        assertFalse(repo.aiEnabled())
        assertFalse(repo.aiEnabled())
        assertEquals(1, n)                                 // 200 响应的 false 也落记忆
    }

    // ── UGC 检索喂料：provider 原标题/频道名（ar 空时绝不用 "未知艺术家" 哨兵）──

    @Test
    fun `yt_ 曲 external 喂料走 provider 原标题与频道名`() = runTest {
        api.externalLyricHandler = { id, title, artist, dur ->
            assertEquals("yt_abcdefg", id)
            assertEquals("原标题", title)      // youtube.title 优先于 track.name（匹配名）
            assertEquals("频道A", artist)      // youtube.author——绝非 "未知艺术家" 哨兵
            assertEquals(200L, dur)
            ExternalLyricResponse(200, lrc = "[00:03.00]外部词", source = "ytm", extId = "ytm_1")
        }
        val r = repo.fetch(
            Track(
                id = "yt_abcdefg", name = "匹配名X", dt = 200_000,
                youtube = YoutubeMeta(videoId = "abcdefg", title = "原标题", author = "频道A"),
            ),
        )
        assertEquals("外部词", r.lines[0].text)
        assertEquals(1, api.calls.count { it.startsWith("externalLyric") })
    }

    @Test
    fun `裸 yt_ id ar 空 - external artist 为空串`() = runTest {
        api.externalLyricHandler = { _, title, artist, dur ->
            assertEquals("歌名", title)        // provider 缺席 → 回退 track.name
            assertEquals("", artist)           // ar.mapNotNull joinToString → 空串，非哨兵
            assertEquals(185L, dur)
            ExternalLyricResponse(200, lrc = "[00:01.00]词")
        }
        repo.fetch(Track(id = "yt_abcdefg", name = "歌名", dt = 185_000))
        assertEquals(1, api.calls.count { it.startsWith("externalLyric") })
    }

    @Test
    fun `yt_ 曲无 provider author - artist 回退 ar 斜杠拼接`() = runTest {
        var seenArtist: String? = null
        api.externalLyricHandler = { _, _, artist, _ ->
            seenArtist = artist
            ExternalLyricResponse(200, lrc = "[00:01.00]词")
        }
        repo.fetch(
            Track(
                id = "yt_abcdefg",
                ar = listOf(Artist(name = "甲"), Artist(name = "乙")),
                youtube = YoutubeMeta(videoId = "abcdefg", title = "T"),   // author 缺席
            ),
        )
        assertEquals("甲/乙", seenArtist)
    }

    @Test
    fun `bv_ 曲过水合 - external 喂料走 bilibili provider 字段`() = runTest {
        var matchQueries = 0
        api.matchStateHandler = { trackId ->
            matchQueries++
            assertEquals("bv_BV1abc", trackId)
            MatchStateResponse(200)                                    // match=null
        }
        api.externalLyricHandler = { _, title, artist, _ ->
            assertEquals("B站标题", title)
            assertEquals("UP主名", artist)
            ExternalLyricResponse(200, lrc = "[00:01.00]词", source = "lrclib")
        }
        val r = repo.fetch(
            Track(
                id = "bv_BV1abc", name = "匹配名",
                bilibili = BilibiliMeta(bvid = "BV1abc", title = "B站标题", author = "UP主名"),
            ),
        )
        assertTrue(r.synced)
        assertEquals(1, matchQueries)                                 // UGC 形闸 → 先水合
        assertTrue(api.calls.none { it.startsWith("neteaseApi") })    // 未绑不打 /lyric
    }

    // ── UGC 词源绑定：持久 neteaseId + /match/state 水合 ──

    @Test
    fun `yt_ 曲持久 neteaseId - lyric 收绑定 id 且不查 matchState`() = runTest {
        api.neteaseHandler = { name, params ->
            assertEquals("lyric", name)
            assertEquals("777", params["id"])
            lrcJson(lyric = "[00:01.00]官方词")
        }
        val r = repo.fetch(Track(id = "yt_abcdefg", neteaseId = "777"))
        assertEquals("官方词", r.lines[0].text)
        assertEquals(LyricsRepository.SOURCE_NETEASE, r.source)
        assertEquals("777", r.ownerId)
        assertTrue(api.calls.none { it.startsWith("matchState") })   // 已绑 → 水合早退
    }

    @Test
    fun `yt_ 曲 neteaseId 空词 - 级联 external`() = runTest {
        api.neteaseHandler = { _, params ->
            assertEquals("777", params["id"])
            lrcJson()                                               // lrc 空 → 级联
        }
        api.externalLyricHandler = { _, _, _, _ ->
            ExternalLyricResponse(200, lrc = "[00:03.00]外部词", source = "ytm", extId = "ytm_1")
        }
        val r = repo.fetch(Track(id = "yt_abcdefg", neteaseId = "777"))
        assertEquals("外部词", r.lines[0].text)
        assertEquals("ytm_1", r.ownerId)
    }

    @Test
    fun `未绑 yt_ - matchState 查一次命中走 lyric 绑定 id`() = runTest {
        api.matchStateHandler = { trackId ->
            assertEquals("yt_abcdefg", trackId)
            MatchStateResponse(200, match = MatchedSong(id = "777", name = "绑定曲"))
        }
        api.neteaseHandler = { name, params ->
            assertEquals("lyric", name)
            assertEquals("777", params["id"])
            lrcJson(lyric = "[00:01.00]官方词")
        }
        val track = Track(id = "yt_abcdefg", youtube = YoutubeMeta(videoId = "abcdefg"))
        val r = repo.fetch(track)
        assertEquals("官方词", r.lines[0].text)
        assertEquals(LyricsRepository.SOURCE_NETEASE, r.source)
        assertEquals("777", r.ownerId)                              // /lyric 命中 → ownerId=词源 id
        assertEquals(1, api.calls.count { it.startsWith("matchState") })
        assertTrue(api.calls.none { it.startsWith("externalLyric") })
        // 绑定词源译文键 = 绑定 id（web lyricId 同口径）
        assertEquals("777", repo.translatableLyricId(track, LyricsResult(emptyList(), synced = false)))
    }

    @Test
    fun `matchState match=null 记账保留 - 重查不重打读口`() = runTest {
        var n = 0
        api.matchStateHandler = { MatchStateResponse(200).also { n++ } }
        api.externalLyricHandler = { _, _, _, _ -> ExternalLyricResponse(404) }
        repo.fetch(Track(id = "yt_abcdefg"))
        repo.fetch(Track(id = "yt_abcdefg"))                        // Empty 不缓存 → bundle 重跑
        assertEquals(1, n)                                          // 但读口记账保留只查一次
        assertEquals(2, api.calls.count { it.startsWith("externalLyric") })
    }

    @Test
    fun `matchState 业务码 429 释槽 - 下次 fetch 重查水合`() = runTest {
        var n = 0
        api.matchStateHandler = {
            n++
            if (n == 1) MatchStateResponse(429)
            else MatchStateResponse(200, match = MatchedSong(id = "777"))
        }
        api.neteaseHandler = { _, params ->
            assertEquals("777", params["id"])
            lrcJson(lyric = "[00:01.00]官方词")
        }
        api.externalLyricHandler = { _, _, _, _ -> ExternalLyricResponse(404) }
        val r1 = repo.fetch(Track(id = "yt_abcdefg"))
        assertTrue(r1.lines.isEmpty())                              // 429 → 未绑 → external 404 → Empty
        val r2 = repo.fetch(Track(id = "yt_abcdefg"))
        assertEquals(2, n)                                          // 释槽 → 重查 → 命中
        assertEquals("官方词", r2.lines[0].text)
        assertEquals("777", r2.ownerId)
    }

    @Test
    fun `matchState 抛 ApiException 429 同样释槽 非 429 错误保留记账`() = runTest {
        var n = 0
        api.matchStateHandler = {
            n++
            if (n == 1) throw ApiException(429, "rate limited", httpStatus = 429)
            MatchStateResponse(200)
        }
        api.externalLyricHandler = { _, _, _, _ -> ExternalLyricResponse(404) }
        repo.fetch(Track(id = "yt_abcdefg"))
        repo.fetch(Track(id = "yt_abcdefg"))
        assertEquals(2, n)                                          // 429 释槽 → 第二次重查

        api.matchStateHandler = { n++; throw ApiException(500, "boom", httpStatus = 500) }
        repo.fetch(Track(id = "yt_error9"))                          // 新曲（yt_ 形 ≥6 位）
        repo.fetch(Track(id = "yt_error9"))
        assertEquals(3, n)                                          // 500 保留记账 → 不重打
    }

    @Test
    fun `matchState 在途被 CE 取消释槽 - 下次 fetch 重查水合`() = runTest {
        val gate = CompletableDeferred<Unit>()
        var n = 0
        api.matchStateHandler = {
            n++
            gate.await()                                    // 模拟在途请求挂起
            MatchStateResponse(200)
        }
        val track = Track(id = "yt_abcdefg")
        val d = async { repo.fetch(track) }
        runCurrent()                                        // matchState 挂 gate（在途）
        assertEquals(1, n)
        d.cancel()                                          // 切歌打断：CE 外抛且须释槽
        runCurrent()                                        // 取消链落定（finally 摘牌）

        api.matchStateHandler = {
            n++
            MatchStateResponse(200, match = MatchedSong(id = "777"))
        }
        api.neteaseHandler = { _, params ->
            assertEquals("777", params["id"])
            lrcJson(lyric = "[00:01.00]官方词")
        }
        val r = repo.fetch(track)
        assertEquals(2, n)                                  // 释槽 → 重查 → 命中绑定词源
        assertEquals("官方词", r.lines[0].text)
        assertEquals("777", r.ownerId)
    }

    // ── rematchUnbound：外源全灭后的自动首配（每曲每会话一次）──

    @Test
    fun `rematchUnbound 命中 - 绑定落账 bundle 作废 bindingEvents 发`() = runTest {
        val track = Track(
            id = "yt_abcdefg", dt = 200_000,
            youtube = YoutubeMeta(
                videoId = "abcdefg", title = "原T", author = "频道A", authorClean = "频道AC",
            ),
        )
        // 先取词：未绑 → external 命中（非空结果落 bundleCache）
        api.matchStateHandler = { MatchStateResponse(200) }
        api.externalLyricHandler = { _, _, _, _ ->
            ExternalLyricResponse(200, lrc = "[00:03.00]外部词", source = "ytm", extId = "ytm_1")
        }
        assertEquals("ytm_1", repo.fetch(track).ownerId)

        val events = mutableListOf<String>()
        val job = launch { repo.bindingEvents.collect { events += it } }
        runCurrent()

        var seen: RetryMatchBody? = null
        api.retryMatchHandler = { body ->
            seen = body
            RetryMatchResponse(200, data = RetryMatchData(matched = MatchedSong(id = "888")))
        }
        api.neteaseHandler = { _, params ->
            assertEquals("888", params["id"])
            lrcJson(lyric = "[00:01.00]官方词")
        }
        repo.rematchUnbound(track)
        runCurrent()
        assertEquals(listOf("yt_abcdefg"), events)
        val b = seen!!
        assertEquals("yt_abcdefg", b.trackId)
        assertEquals("原T", b.title)                                // provider 原标题
        assertEquals("频道A", b.author)
        assertEquals(listOf("频道A", "频道AC"), b.artists)          // author + authorClean
        assertEquals(200L, b.durationSec)

        // bundle 作废 → 重取走绑定词源；hydrateTried 记账保留 → 读口不重查
        val r2 = repo.fetch(track)
        assertEquals("官方词", r2.lines[0].text)
        assertEquals("888", r2.ownerId)
        assertEquals(1, api.calls.count { it.startsWith("matchState") })
        job.cancel()
    }

    @Test
    fun `rematchUnbound 429 释槽 - 下轮重试可命中`() = runTest {
        val track = Track(id = "yt_abcdefg", youtube = YoutubeMeta(videoId = "abcdefg"))
        var n = 0
        api.retryMatchHandler = {
            n++
            if (n == 1) {
                RetryMatchResponse(429)                             // code=429 → 内部 ApiException → 释槽
            } else {
                RetryMatchResponse(200, matched = MatchedSong(id = "888"))  // 顶层 matched 兜底
            }
        }
        repo.rematchUnbound(track)
        assertNull(repo.translatableLyricId(track, LyricsResult(emptyList(), synced = false)))
        repo.rematchUnbound(track)                                  // 释槽 → 允许重试
        assertEquals(2, n)
        assertEquals("888", repo.translatableLyricId(track, LyricsResult(emptyList(), synced = false)))
    }

    @Test
    fun `rematchUnbound 在途被 CE 取消释槽 - 下轮重试可命中`() = runTest {
        val track = Track(id = "yt_abcdefg", youtube = YoutubeMeta(videoId = "abcdefg"))
        val gate = CompletableDeferred<Unit>()
        var n = 0
        api.retryMatchHandler = {
            n++
            gate.await()                                    // 模拟在途首配请求挂起
            RetryMatchResponse(200)
        }
        val job = launch { repo.rematchUnbound(track) }
        runCurrent()                                        // retryMatch 挂 gate（在途）
        assertEquals(1, n)
        job.cancel()                                        // 切歌打断：CE 外抛且须释槽
        runCurrent()

        api.retryMatchHandler = {
            n++
            RetryMatchResponse(200, matched = MatchedSong(id = "888"))
        }
        repo.rematchUnbound(track)                          // 释槽 → 允许重试
        assertEquals(2, n)
        assertEquals("888", repo.translatableLyricId(track, LyricsResult(emptyList(), synced = false)))
    }

    @Test
    fun `rematchUnbound matched=null 记账保留 - 不再重试`() = runTest {
        val track = Track(id = "yt_abcdefg", youtube = YoutubeMeta(videoId = "abcdefg"))
        var n = 0
        api.retryMatchHandler = { RetryMatchResponse(200).also { n++ } }   // matched=null
        repo.rematchUnbound(track)
        repo.rematchUnbound(track)
        assertEquals(1, n)
        assertNull(repo.translatableLyricId(track, LyricsResult(emptyList(), synced = false)))
    }

    @Test
    fun `rematchUnbound 非 UGC 与已绑曲早退 - 不打写口`() = runTest {
        repo.rematchUnbound(Track(id = "123"))                              // 非 UGC
        repo.rematchUnbound(Track(id = "yt_abcdefg", neteaseId = "777"))    // 已绑
        assertTrue(api.calls.none { it.startsWith("retryMatch") })
    }

    // ── §15 纯逻辑：preOwnerKey / isUgcTrack / lyricSearchFeedOf ──

    @Test
    fun `preOwnerKey 各支 - file_ qq 数字 UGC else`() {
        assertEquals("file_x", repo.preOwnerKey(Track(id = "file_x")))
        assertEquals("qq_mid9", repo.preOwnerKey(Track(id = "qq_mid9")))
        // 数字 id 携 qq 凭据：词源实际走 /qq/lyric → 键挂 qq_<mid>（与 qqBundle 一致）
        assertEquals("qq_m9", repo.preOwnerKey(Track(id = "555", qq = QqMeta(mid = "m9"))))
        // qq 凭据在但 mid 缺席 → 组不出 qq_ 键回退裸 id
        assertEquals("555", repo.preOwnerKey(Track(id = "555", qq = QqMeta())))
        assertEquals("555", repo.preOwnerKey(Track(id = "555")))
        // UGC 词源须经绑定水合/首配才知 → null 令调用方延到取词后按 ownerId 定稿
        assertNull(repo.preOwnerKey(Track(id = "yt_abcdefg")))
        assertNull(repo.preOwnerKey(Track(id = "bv_BV1abc")))
        assertNull(repo.preOwnerKey(Track(id = "misc_1", youtube = YoutubeMeta(videoId = "v"))))
        // else 支（非 file_/qq/数字/UGC 形态）：数字 neteaseId 优先，其次裸 id
        assertEquals("777", repo.preOwnerKey(Track(id = "misc_1", neteaseId = "777")))
        assertEquals("misc_1", repo.preOwnerKey(Track(id = "misc_1", neteaseId = "yt_x")))
        assertEquals("misc_1", repo.preOwnerKey(Track(id = "misc_1")))
    }

    @Test
    fun `isUgcTrack - provider 对象或裸前缀 id 命中 数字-qq-file 否定`() {
        assertTrue(isUgcTrack(Track(id = "misc_1", youtube = YoutubeMeta(videoId = "v"))))
        assertTrue(isUgcTrack(Track(id = "misc_1", bilibili = BilibiliMeta(bvid = "BV1"))))
        assertTrue(isUgcTrack(Track(id = "yt_abcdefg")))
        assertTrue(isUgcTrack(Track(id = "bv_BV1abc")))
        assertFalse(isUgcTrack(Track(id = "123")))
        assertFalse(isUgcTrack(Track(id = "qq_mid9")))
        assertFalse(isUgcTrack(Track(id = "file_x")))
        assertFalse(isUgcTrack(Track(id = "misc_1")))
    }

    @Test
    fun `lyricSearchFeedOf - title-author 空白回退链与 durationSec 取整`() {
        // youtube.title 空白/空串 → takeIf isNotBlank 回退 bilibili.title → track.name
        assertEquals(
            "B标题",
            lyricSearchFeedOf(
                Track(
                    id = "yt_abcdefg", name = "匹配名",
                    youtube = YoutubeMeta(videoId = "v", title = "  "),
                    bilibili = BilibiliMeta(bvid = "b", title = "B标题"),
                ),
            ).title,
        )
        assertEquals(
            "匹配名",
            lyricSearchFeedOf(
                Track(
                    id = "yt_abcdefg", name = "匹配名",
                    youtube = YoutubeMeta(videoId = "v", title = ""),
                ),
            ).title,
        )
        // youtube.title 非空 → 压 bilibili.title 与 track.name
        assertEquals(
            "Y标题",
            lyricSearchFeedOf(
                Track(
                    id = "misc_1", name = "N",
                    youtube = YoutubeMeta(title = "Y标题"),
                    bilibili = BilibiliMeta(title = "B标题"),
                ),
            ).title,
        )
        // artist 链同构：author 空白 → ar 斜杠拼（绝不用 "未知艺术家" 哨兵）
        assertEquals(
            "甲/乙",
            lyricSearchFeedOf(
                Track(
                    id = "yt_abcdefg",
                    ar = listOf(Artist(name = "甲"), Artist(name = "乙")),
                    youtube = YoutubeMeta(videoId = "v", author = " "),
                ),
            ).artist,
        )
        // durationSec：web `Math.round(durationMs/1000)` 同口径——亚秒四舍五入非截断
        assertEquals(186L, lyricSearchFeedOf(Track(id = "misc_1", dt = 185_500)).durationSec)
        assertEquals(185L, lyricSearchFeedOf(Track(id = "misc_1", dt = 185_499)).durationSec)
        assertEquals(0L, lyricSearchFeedOf(Track(id = "misc_1")).durationSec)
    }

    // ── song-meta 偏移校准（§4.10）──

    @Test
    fun `song-meta offset 读写`() = runTest {
        api.songMetaHandler = { SongMetaResponse(200, it, 1500) }
        assertEquals(1500, repo.lyricOffsetMs("s1"))
        api.songMetaHandler = { SongMetaResponse(500, it, 0) }
        assertEquals(0, repo.lyricOffsetMs("s1"))      // code!=200 → 0
        var captured: SongMetaBody? = null
        api.putSongMetaHandler = { id, body -> captured = body; SongMetaResponse(200, id, body.offsetMs) }
        assertTrue(repo.setLyricOffsetMs("s1", 999_999))   // 越界夹取 ±300000
        assertEquals(300_000, captured?.offsetMs)
    }

    // ── 手选词源绑定：manual 覆盖层置顶（压过全部自动词源，web loadLyrics 手动支同口径）──

    private fun manualHit(
        lrc: String? = null,
        plain: String? = null,
        source: String? = "lrclib",
        extId: String? = "lrclib_9",
        synced: Boolean = true,
    ) = LyricManualHitResponse(200, hit = ManualLyricHit(lrc, plain, source, extId, synced))

    @Test
    fun `manual 绑定命中压过本地工件与 lyric 链`() = runTest {
        // 本地 .lrc 在库也照压——手选词是终态
        val f = tmp.newFile("7788.lrc").apply { writeText("[00:01.00]本地词") }
        downloads.lyricFiles["7788"] = f
        api.manualLyricHandler = { id ->
            assertEquals("7788", id)
            manualHit(lrc = "[00:05.00]手选词")
        }
        api.neteaseHandler = { name, _ -> error("不应落自动链 $name") }
        api.externalLyricHandler = { _, _, _, _ -> error("不应落自动链") }
        val r = repo.fetch(Track(id = "7788"))
        assertTrue(r.synced)
        assertEquals("手选词", r.lines[0].text)
        assertEquals(5000L, r.lines[0].timeMs)
        assertEquals("lrclib", r.source)
        assertEquals("lrclib_9", r.extId)
        assertEquals("lrclib_9", r.ownerId)                      // extId 挂属主键（web 同口径）
        assertTrue(api.calls.none { it.startsWith("neteaseApi") || it.startsWith("externalLyric") })
        assertEquals("lrclib_9", repo.preOwnerKey(Track(id = "7788")))   // 提示账已落
    }

    @Test
    fun `manual 绑定压过 file_ 本地上传词`() = runTest {
        val f = tmp.newFile("file_m1.lrc").apply { writeText("[00:01.00]上传词") }
        downloads.lyricFiles["file_m1"] = f
        api.fileArtifactHandler = { _, _, _ -> error("不应兜底") }
        api.manualLyricHandler = {
            manualHit(lrc = "[00:02.00]手选词", extId = "ytm_v1", source = "ytm")
        }
        val r = repo.fetch(Track(id = "file_m1"))
        assertEquals("手选词", r.lines[0].text)
        assertEquals("ytm_v1", r.ownerId)
    }

    @Test
    fun `manual 未绑 404 与异常同归落自动链`() = runTest {
        api.manualLyricHandler = { throw ApiException(404, "未绑定手选词源", httpStatus = 404) }
        api.neteaseHandler = { _, _ -> lrcJson(lyric = "[00:01.00]在线词") }
        val r1 = repo.fetch(Track(id = "7799"))
        assertEquals("在线词", r1.lines[0].text)
        assertEquals(LyricsRepository.SOURCE_NETEASE, r1.source)
        // DB 抖动/网络错同口径放行——覆盖层永不锁死主链
        api.manualLyricHandler = { throw ApiException(500, "db boom", httpStatus = 500) }
        val r2 = repo.fetch(Track(id = "7801"))
        assertEquals("在线词", r2.lines[0].text)
        // 体 code 非 200（含漂移 404）同归
        api.manualLyricHandler = { LyricManualHitResponse(404) }
        val r3 = repo.fetch(Track(id = "7802"))
        assertEquals("在线词", r3.lines[0].text)
    }

    @Test
    fun `manual hit 两槽皆空按无绑落自动链`() = runTest {
        api.manualLyricHandler = {
            manualHit(lrc = "  ", plain = "", extId = "lrclib_1")
        }
        api.neteaseHandler = { _, _ -> lrcJson(lyric = "[00:01.00]在线词") }
        val r = repo.fetch(Track(id = "7803"))
        assertEquals("在线词", r.lines[0].text)
    }

    @Test
    fun `manual synced=false 走 plain 分行 UGC 曲不再水合-external`() = runTest {
        api.manualLyricHandler = {
            manualHit(plain = "纯文甲\n纯文乙", source = "kugou", extId = "kugou_7", synced = false)
        }
        api.matchStateHandler = { error("绑定曲不查 matchState") }
        api.externalLyricHandler = { _, _, _, _ -> error("绑定曲不级联") }
        val r = repo.fetch(Track(id = "yt_abcdefg"))
        assertFalse(r.synced)
        assertEquals(listOf("纯文甲", "纯文乙"), r.lines.map { it.text })
        assertTrue(r.lines.all { it.timeMs == -1L })
        assertEquals("kugou_7", r.ownerId)
        assertEquals("kugou_7", r.extId)
        assertTrue(api.calls.none { it.startsWith("matchState") || it.startsWith("externalLyric") })
    }

    @Test
    fun `manual synced 词无轴时拿 plain-lrc 兜底非空词稿`() = runTest {
        api.manualLyricHandler = {
            manualHit(lrc = "无戳甲\n无戳乙", source = "lrclib", extId = "lrclib_8", synced = true)
        }
        val r = repo.fetch(Track(id = "7804"))
        assertFalse(r.synced)                                   // 剥戳解空 → synced 归 false
        assertEquals(listOf("无戳甲", "无戳乙"), r.lines.map { it.text })
        assertEquals("lrclib_8", r.ownerId)
    }

    @Test
    fun `manualLyricBinding - 404 归 null 命中回 hit`() = runTest {
        api.manualLyricHandler = { throw ApiException(404, "x", httpStatus = 404) }
        assertNull(repo.manualLyricBinding(Track(id = "7808")))
        api.manualLyricHandler = { LyricManualHitResponse(404) }
        assertNull(repo.manualLyricBinding(Track(id = "7808")))
        api.manualLyricHandler = { manualHit(lrc = "[00:01.00]x", extId = "lrclib_5") }
        val hit = repo.manualLyricBinding(Track(id = "7808"))
        assertEquals("lrclib_5", hit?.extId)
        assertEquals("[00:01.00]x", hit?.lrc)
        // 命中即落属主提示
        assertEquals("lrclib_5", repo.preOwnerKey(Track(id = "7808")))
    }

    @Test
    fun `manualLyricCandidates - 组参同 lyricSearchFeedOf 口径 失败归 emptyList`() = runTest {
        // 参数断言放 handler 外——handler 内断言失败会被「失败归 emptyList」吞掉成假绿盲区
        val seenArgs = mutableListOf<List<Any?>>()
        api.lyricCandidatesHandler = { id, title, artist, dur ->
            seenArgs += listOf(id, title, artist, dur)
            LyricCandidatesResponse(
                200,
                listOf(
                    LyricCandidate(
                        extId = "lrclib_1", source = "lrclib", title = "T",
                        durationSec = 199.5, synced = true, preview = "首行",
                    ),
                ),
            )
        }
        val track = Track(
            id = "yt_abcdefg", name = "匹配名", dt = 200_000,
            youtube = YoutubeMeta(videoId = "abcdefg", title = "原标题", author = "频道A"),
        )
        val list = repo.manualLyricCandidates(track)
        // provider 原标题/频道名压匹配名（匹配名是污染不是用户意图）；durationMs/1000 四舍五入
        assertEquals(listOf("yt_abcdefg", "原标题", "频道A", 200L), seenArgs[0])
        assertEquals(1, list.size)
        assertEquals("lrclib_1", list[0].extId)
        assertEquals(199.5, list[0].durationSec!!, 0.001)
        assertEquals("首行", list[0].preview)

        // 无时长元数据 → duration 参不捎（null——服务端对缺省归一 null）
        repo.manualLyricCandidates(Track(id = "yt_abcdefg"))
        assertEquals(listOf("yt_abcdefg", "", "", null), seenArgs[1])

        // 失败面：异常与业务码同归 emptyList
        api.lyricCandidatesHandler = { _, _, _, _ -> throw ApiException(502, "boom", httpStatus = 502) }
        assertTrue(repo.manualLyricCandidates(track).isEmpty())
        api.lyricCandidatesHandler = { _, _, _, _ -> LyricCandidatesResponse(429) }
        assertTrue(repo.manualLyricCandidates(track).isEmpty())
    }

    @Test
    fun `pickManualLyric 成功 - token 原样回传 bundle 作废 bindingEvents 发射`() = runTest {
        val track = Track(id = "7805", name = "歌", dt = 200_000)
        api.manualLyricHandler = { LyricManualHitResponse(404) }
        api.neteaseHandler = { _, _ -> lrcJson(lyric = "[00:01.00]自动词") }
        assertEquals("自动词", repo.fetch(track).lines[0].text)   // 自动词落 bundleCache

        val events = mutableListOf<String>()
        val job = launch { repo.bindingEvents.collect { events += it } }
        runCurrent()

        var seen: LyricManualPickBody? = null
        api.bindManualLyricHandler = { body ->
            seen = body
            manualHit(lrc = "[00:02.00]手选词", extId = "kugou_9", source = "kugou")
        }
        val cand = LyricCandidate(extId = "kugou_9", source = "kugou", title = "歌", token = "ak-1")
        assertTrue(repo.pickManualLyric(track, cand))
        assertEquals("7805", seen?.id)
        assertEquals("kugou_9", seen?.extId)
        assertEquals("ak-1", seen?.token)                        // kugou accesskey 原样回传
        runCurrent()
        assertEquals(listOf("7805"), events)

        // bundle 作废 → 重取命中手选词；属主提示经 POST hit 落账
        api.manualLyricHandler = {
            manualHit(lrc = "[00:02.00]手选词", extId = "kugou_9", source = "kugou")
        }
        api.neteaseHandler = { _, _ -> error("绑定后不落自动链") }
        val r2 = repo.fetch(track)
        assertEquals("手选词", r2.lines[0].text)
        assertEquals("kugou_9", r2.ownerId)
        assertEquals("kugou_9", repo.preOwnerKey(track))
        job.cancel()
    }

    @Test
    fun `pickManualLyric 失败归 false - 不作废缓存不发事件`() = runTest {
        val track = Track(id = "7806")
        api.manualLyricHandler = { LyricManualHitResponse(404) }
        api.neteaseHandler = { _, _ -> lrcJson(lyric = "[00:01.00]自动词") }
        repo.fetch(track)
        api.manualLyricHandler = { error("count only") }
        api.bindManualLyricHandler = { LyricManualHitResponse(404) }        // 词源失效
        assertFalse(repo.pickManualLyric(track, LyricCandidate(extId = "lrclib_1")))
        api.bindManualLyricHandler = { throw ApiException(429, "频繁", httpStatus = 429) }
        assertFalse(repo.pickManualLyric(track, LyricCandidate(extId = "lrclib_1")))
        // 缓存未作废——重取仍命中旧自动词（manual 读口照常顶查一次）
        val r = repo.fetch(track)
        assertEquals("自动词", r.lines[0].text)
        assertEquals(1, api.calls.count { it.startsWith("neteaseApi") })    // 只打过首取一次
    }

    @Test
    fun `unbindManualLyric 幂等 - 作废缓存发事件恢复自动链`() = runTest {
        val track = Track(id = "7807")
        api.manualLyricHandler = {
            manualHit(lrc = "[00:03.00]手选词", extId = "lrclib_3")
        }
        assertEquals("手选词", repo.fetch(track).lines[0].text)
        assertEquals("lrclib_3", repo.preOwnerKey(track))

        val events = mutableListOf<String>()
        val job = launch { repo.bindingEvents.collect { events += it } }
        runCurrent()
        api.unbindManualLyricHandler = { id -> assertEquals("7807", id); OkResponse(200) }
        assertTrue(repo.unbindManualLyric(track))
        runCurrent()
        assertEquals(listOf("7807"), events)
        assertEquals("7807", repo.preOwnerKey(track))              // 提示账除账回常轨

        api.manualLyricHandler = { LyricManualHitResponse(404) }
        api.neteaseHandler = { _, _ -> lrcJson(lyric = "[00:01.00]自动词") }
        val r2 = repo.fetch(track)
        assertEquals("自动词", r2.lines[0].text)
        job.cancel()

        // 失败不发作废/事件
        val events2 = mutableListOf<String>()
        val job2 = launch { repo.bindingEvents.collect { events2 += it } }
        runCurrent()
        api.unbindManualLyricHandler = { throw ApiException(500, "x", httpStatus = 500) }
        assertFalse(repo.unbindManualLyric(track))
        runCurrent()
        assertTrue(events2.isEmpty())
        job2.cancel()
    }

    // ── 写口 vs 在途 fetch 竞态（bundleInflight 摘牌）──

    @Test
    fun `pickManualLyric 摘牌在途 fetch - 陈果不固化 follower 转自领见手选词`() = runTest {
        val track = Track(id = "yt_abcdefg", youtube = YoutubeMeta(videoId = "abcdefg"))
        var boundHit: ManualLyricHit? = null
        api.manualLyricHandler = {
            boundHit?.let { LyricManualHitResponse(200, hit = it) }
                ?: throw ApiException(404, "no bind", 404)
        }
        val gate = CompletableDeferred<Unit>()
        api.matchStateHandler = {
            gate.await()                                    // 水合挂起 = fetch leader 在飞（外源级联 80s 窗同型）
            MatchStateResponse(200)
        }
        api.externalLyricHandler = { _, _, _, _ ->
            ExternalLyricResponse(200, lrc = "[00:03.00]自动词", source = "ytm", extId = "ytm_1")
        }
        val leader = async { repo.fetch(track) }
        val follower = async { repo.fetch(track) }
        runCurrent()                                        // leader 挂 gate 在飞；follower await 同一 deferred

        api.bindManualLyricHandler = {
            boundHit = ManualLyricHit(lrc = "[00:02.00]手选词", source = "lrclib", extId = "lrclib_9")
            LyricManualHitResponse(200, hit = boundHit)
        }
        assertTrue(repo.pickManualLyric(track, LyricCandidate(extId = "lrclib_9", source = "lrclib")))
        gate.complete(Unit)
        runCurrent()

        // 被摘牌 leader 本趟结果仍回其调用方（请求时刻语义），但陈果不固化进缓存
        assertEquals("自动词", leader.await().lines[0].text)
        // follower 不吃陈果——摘牌信号转自领重查 → manual 覆盖层命中手选词
        assertEquals("手选词", follower.await().lines[0].text)
        // 后续 fetch 命中 follower 重查落的正确 bundle——「绑定整会话不生效」回归点
        val r = repo.fetch(track)
        assertEquals("手选词", r.lines[0].text)
        assertEquals("lrclib_9", r.ownerId)
        assertEquals("lrclib_9", repo.preOwnerKey(track))
    }

    @Test
    fun `unbindManualLyric 摘牌在途 fetch - 后续 fetch 回自动链`() = runTest {
        val track = Track(id = "7811")
        var bound = true
        val gate = CompletableDeferred<Unit>()
        api.manualLyricHandler = {
            gate.await()                                    // manual 读口挂起 = fetch leader 在飞
            if (bound) {
                LyricManualHitResponse(
                    200,
                    hit = ManualLyricHit(
                        lrc = "[00:03.00]手选词", source = "lrclib", extId = "lrclib_3",
                    ),
                )
            } else {
                throw ApiException(404, "no bind", 404)
            }
        }
        api.neteaseHandler = { _, _ -> lrcJson(lyric = "[00:01.00]自动词") }
        val inflight = async { repo.fetch(track) }
        runCurrent()                                        // leader 挂 gate 在飞

        api.unbindManualLyricHandler = { id -> assertEquals("7811", id); OkResponse(200) }
        assertTrue(repo.unbindManualLyric(track))           // 摘牌在途 leader + 摘缓存
        gate.complete(Unit)
        runCurrent()

        // 在途 fetch 收尾读到的是跨作废窗的 hit（请求时刻语义）——结果回其
        // 调用方，但摘牌闸挡下陈果固化（manualOwners 被这趟读口回填的提示账
        // 由下次确定性读口自清）
        assertEquals("手选词", inflight.await().lines[0].text)
        bound = false                                       // 之后读口确证无绑
        assertEquals("自动词", repo.fetch(track).lines[0].text)
        assertEquals("7811", repo.preOwnerKey(track))       // 提示账经 404 读口归常轨
    }
}
