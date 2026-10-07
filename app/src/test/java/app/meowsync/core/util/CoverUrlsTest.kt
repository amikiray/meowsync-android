package app.meowsync.core.util

import app.meowsync.core.model.FileMeta
import app.meowsync.core.model.Track
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** §8.7 封面 URL 归一 + CDN 缩略 */
class CoverUrlsTest {
    private val base = "http://192.168.1.5:3101".toHttpUrl()

    @Test
    fun `file_ 曲封面拼服务端 downloads 路径`() {
        val t = Track(id = "file_up/a.mp3", file = FileMeta(hasCover = true, coverV = 3))
        assertEquals(
            "http://192.168.1.5:3101/downloads/songs/file_up%2Fa.mp3/file?playlistId=local_uploads&kind=cover&v=3",
            t.coverUrl(base),
        )
    }

    @Test
    fun `file_ 曲无 hasCover 或无 base 返回 null`() {
        assertNull(Track(id = "file_x", file = FileMeta(hasCover = false)).coverUrl(base))
        assertNull(Track(id = "file_x").coverUrl(base))
        assertNull(Track(id = "file_x", file = FileMeta(hasCover = true)).coverUrl(null))
    }

    @Test
    fun `网易云封面 http 升 https + param 缩略`() {
        val t = Track(id = "1", picUrl = "http://p1.music.126.net/a/b.jpg")
        assertEquals("https://p1.music.126.net/a/b.jpg?param=96y96", t.coverUrl(null, 96))
    }

    @Test
    fun `B站 hdslb 封面改 @w_h 缩略`() {
        val t = Track(id = "1", picUrl = "https://i0.hdslb.com/bfs/xx.jpg")
        assertEquals("https://i0.hdslb.com/bfs/xx.jpg@96w_96h_1c.jpg", t.coverUrl(null, 96))
    }

    @Test
    fun `ytimg 封面改 mqdefault`() {
        val t = Track(id = "1", picUrl = "https://i.ytimg.com/vi/abc/maxresdefault.jpg")
        assertEquals("https://i.ytimg.com/vi/abc/mqdefault.jpg", t.coverUrl(null, 96))
    }

    @Test
    fun `qq gtimg 封面改 T002R 尺寸`() {
        val t = Track(id = "1", picUrl = "https://y.gtimg.cn/music/photo_new/T002R300x300M000abc.jpg")
        assertEquals("https://y.gtimg.cn/music/photo_new/T002R96x96M000abc.jpg", t.coverUrl(null, 96))
    }

    @Test
    fun `al 专辑对象取 picUrl 兜底`() {
        val t = json_AlTrack()
        assertEquals("https://p2.music.126.net/al.jpg?param=192y192", t.coverUrl(null))
    }

    private fun json_AlTrack(): Track = JsonUtil.json.decodeFromString(
        Track.serializer(),
        """{"id":"1","al":{"id":9,"name":"A","picUrl":"http://p2.music.126.net/al.jpg"}}""",
    )
}
