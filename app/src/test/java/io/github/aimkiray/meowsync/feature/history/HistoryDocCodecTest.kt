package io.github.aimkiray.meowsync.feature.history

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `doc:meowsync-play-*` 文档解码测试——play-history = slimTrack[]，
 * playlist-history = {id,name,coverImgUrl,trackCount}[]；脏行滤除与 Web 同口径。
 */
class HistoryDocCodecTest {

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun `tracks parses slimTrack array and drops entries without id`() {
        val value = """
            [{"id":"111","name":"A","ar":[{"name":"x"}],"dt":1000},
             {"name":"无id坏行"},
             {"id":222,"name":"B"}]
        """.trimIndent()
        val tracks = HistoryDocCodec.tracks(value, json)
        assertEquals(listOf("111", "222"), tracks.map { it.id })
        assertEquals("A", tracks[0].name)
        assertEquals("x", tracks[0].artistsText)
        assertEquals(1000L, tracks[0].durationMs)
    }

    @Test
    fun `tracks returns empty for blank, non-array and malformed json`() {
        assertTrue(HistoryDocCodec.tracks(null, json).isEmpty())
        assertTrue(HistoryDocCodec.tracks("", json).isEmpty())
        assertTrue(HistoryDocCodec.tracks("{}", json).isEmpty())
        assertTrue(HistoryDocCodec.tracks("{oops", json).isEmpty())
        assertTrue(HistoryDocCodec.tracks("null", json).isEmpty())
    }

    @Test
    fun `playlists parses entry fields and drops dirty rows`() {
        val value = """
            [{"id":"local_pl_1","name":"收藏","coverImgUrl":"https://p/c.jpg","trackCount":9},
             {"id":33894312,"name":"数字id歌单"},
             {"name":"无id"},
             "stray"]
        """.trimIndent()
        val pls = HistoryDocCodec.playlists(value, json)
        assertEquals(2, pls.size)
        assertEquals("local_pl_1", pls[0].id)
        assertEquals("收藏", pls[0].name)
        assertEquals("https://p/c.jpg", pls[0].coverImgUrl)
        assertEquals(9, pls[0].trackCount)
        assertEquals("33894312", pls[1].id)
    }

    @Test
    fun `playlists falls back to picUrl when coverImgUrl missing`() {
        val pls = HistoryDocCodec.playlists(
            """[{"id":"x","name":"n","picUrl":"https://p/f.jpg"}]""",
            json,
        )
        assertEquals("https://p/f.jpg", pls.single().coverImgUrl)
    }

    @Test
    fun `doc key constants are the two play history doc keys`() {
        // §13.6 `doc:meowsync-play-*` 家族的两份历史文档（playlist-history
        // 字面不在 play- 前缀下——规格 glob 是松口径，逐键点名更稳）
        assertEquals("doc:meowsync-play-history", HistoryDocCodec.DOC_PLAY_HISTORY)
        assertEquals("doc:meowsync-playlist-history", HistoryDocCodec.DOC_PLAYLIST_HISTORY)
    }
}
