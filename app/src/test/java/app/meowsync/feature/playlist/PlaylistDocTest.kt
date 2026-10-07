package app.meowsync.feature.playlist

import app.meowsync.core.model.Track
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * `synced_playlist.rawJson` 合并链测试——与 Web `usePlaylistLibrary` 的
 * tracks − removedTrackIds + addedTracks → trackOverrides → trackOrder 同口径。
 */
class PlaylistDocTest {

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun `parse returns null for blank or non-object json`() {
        assertNull(PlaylistDoc.parse(null, json))
        assertNull(PlaylistDoc.parse("", json))
        assertNull(PlaylistDoc.parse("[1,2]", json))
        assertNull(PlaylistDoc.parse("{broken", json))
    }

    @Test
    fun `plain doc renders tracks plus header fields`() {
        val doc = """
            {"name":"我的歌单","coverImgUrl":"https://p/c.jpg","description":"d",
             "tracks":[{"id":"1","name":"A"},{"id":"2","name":"B"}]}
        """.trimIndent()
        val parsed = PlaylistDoc.parse(doc, json)!!
        assertEquals("我的歌单", parsed.name)
        assertEquals("https://p/c.jpg", parsed.coverImgUrl)
        assertEquals("d", parsed.description)
        assertEquals(listOf("1", "2"), parsed.tracks.map { it.id })
    }

    @Test
    fun `removedTrackIds tombstones hide base and added tracks`() {
        val doc = """
            {"name":"p",
             "tracks":[{"id":"1"},{"id":"2"},{"id":"3"}],
             "addedTracks":[{"id":"9"}],
             "removedTrackIds":["2","9"]}
        """.trimIndent()
        val parsed = PlaylistDoc.parse(doc, json)!!
        assertEquals(listOf("1", "3"), parsed.tracks.map { it.id })
    }

    @Test
    fun `addedTracks append after base and ids colliding with fetched are dropped`() {
        val doc = """
            {"name":"p",
             "tracks":[{"id":"1","name":"远端曲"},{"id":"2"}],
             "addedTracks":[{"id":"2","name":"本地重复"},{"id":"5","name":"本地追加"}]}
        """.trimIndent()
        val parsed = PlaylistDoc.parse(doc, json)!!
        assertEquals(listOf("1", "2", "5"), parsed.tracks.map { it.id })
        // 撞 id 的追加曲丢弃（远端为准）——id=2 仍是远端名
        assertEquals("远端曲", parsed.tracks[0].name)
    }

    @Test
    fun `trackOverrides apply to base members per field != null`() {
        val doc = """
            {"name":"p","tracks":[{"id":"1","name":"原名","al":{"name":"旧专辑","picUrl":"p.jpg"}}],
             "trackOverrides":{"1":{"name":"新名","artist":"某人","album":"新专辑",
                                    "durationMs":123000,"coverUrl":"https://x/c.jpg"}}}
        """.trimIndent()
        val t = PlaylistDoc.parse(doc, json)!!.tracks.single()
        assertEquals("新名", t.name)
        assertEquals("某人", t.artistsText)
        assertEquals("新专辑", t.albumName)
        assertEquals(123000L, t.durationMs)
        assertEquals("https://x/c.jpg", t.picUrl)
    }

    @Test
    fun `trackOrder pins listed members first, unlisted keep relative order`() {
        val doc = """
            {"name":"p",
             "tracks":[{"id":"a"},{"id":"b"},{"id":"c"},{"id":"d"}],
             "trackOrder":["c","a"]}
        """.trimIndent()
        val parsed = PlaylistDoc.parse(doc, json)!!
        assertEquals(listOf("c", "a", "b", "d"), parsed.tracks.map { it.id })
    }

    @Test
    fun `trackOrder duplicate ids resolve at first registration`() {
        val doc = """
            {"name":"p","tracks":[{"id":"a"},{"id":"b"}],
             "trackOrder":["b","b","a"]}
        """.trimIndent()
        val parsed = PlaylistDoc.parse(doc, json)!!
        assertEquals(listOf("b", "a"), parsed.tracks.map { it.id })
    }

    @Test
    fun `applyTrackOrder with empty or stale order returns list unchanged`() {
        val list = listOf(Track(id = "a"), Track(id = "b"))
        assertEquals(list, PlaylistDoc.applyTrackOrder(list, null))
        assertEquals(list, PlaylistDoc.applyTrackOrder(list, emptyList()))
        // order 里的陈旧 id（墓碑/已删）不命中——列表侧原样
        assertEquals(list, PlaylistDoc.applyTrackOrder(list, listOf("zzz")))
    }

    @Test
    fun `malformed track elements are skipped not fatal`() {
        val doc = """
            {"name":"p","tracks":[{"id":"1"},{"noId":true},42,{"id":"2"}]}
        """.trimIndent()
        val parsed = PlaylistDoc.parse(doc, json)!!
        assertEquals(listOf("1", "2"), parsed.tracks.map { it.id })
    }

    @Test
    fun `numeric track ids decode as strings and order matches`() {
        val doc = """
            {"name":"p","tracks":[{"id":123,"name":"n"}],"trackOrder":[123]}
        """.trimIndent()
        val parsed = PlaylistDoc.parse(doc, json)!!
        assertEquals(listOf("123"), parsed.tracks.map { it.id })
    }
}
