package app.meowsync.core.lyrics

import app.meowsync.core.data.LocalFileLocator
import app.meowsync.core.model.AiLyricTranslateResponse
import app.meowsync.core.model.AiStatusResponse
import app.meowsync.core.model.ExternalLyricResponse
import app.meowsync.core.model.QqMeta
import app.meowsync.core.model.SongMetaBody
import app.meowsync.core.model.SongMetaResponse
import app.meowsync.core.model.Track
import app.meowsync.core.network.MusicRepository
import app.meowsync.core.playback.FakeLocalFileLocator
import app.meowsync.core.playback.FakeMeowSyncApi
import app.meowsync.core.util.JsonUtil
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import okhttp3.ResponseBody.Companion.toResponseBody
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
            "[00:01.00]远端词\n[00:02.00]第二行".toResponseBody()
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
        api.fileArtifactHandler = { _, _, _ -> "纯文本一行\n纯文本二行".toResponseBody() }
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
}
