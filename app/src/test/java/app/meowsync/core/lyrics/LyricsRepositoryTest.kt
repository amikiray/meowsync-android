package app.meowsync.core.lyrics

import app.meowsync.core.model.ExternalLyricResponse
import app.meowsync.core.model.SongMetaBody
import app.meowsync.core.model.SongMetaResponse
import app.meowsync.core.model.Track
import app.meowsync.core.network.MusicRepository
import app.meowsync.core.playback.FakeLocalFileLocator
import app.meowsync.core.playback.FakeMeowSyncApi
import app.meowsync.core.util.JsonUtil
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
        assertTrue(api.calls.isEmpty())    // file_ 不打网络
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
