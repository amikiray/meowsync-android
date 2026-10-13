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
    fun `netease 已带 param 改写其值而非追加`() {
        // 重复键 first-wins——不替换则上游旧值压住请求的 sizePx
        assertEquals(
            "https://p1.music.126.net/al.jpg?param=960y960",
            coverThumbUrl("https://p1.music.126.net/al.jpg?param=140y140", 960),
        )
        assertEquals(
            "https://p1.music.126.net/al.jpg?x=1&param=960y960",
            coverThumbUrl("https://p1.music.126.net/al.jpg?x=1&param=140y140", 960),
        )
    }

    @Test
    fun `B站 hdslb 封面改 @w_h 缩略`() {
        val t = Track(id = "1", picUrl = "https://i0.hdslb.com/bfs/xx.jpg")
        assertEquals("https://i0.hdslb.com/bfs/xx.jpg@96w_96h_1c.jpg", t.coverUrl(null, 96))
    }

    @Test
    fun `hdslb 带 query——@WxH 后缀插在 query 前`() {
        assertEquals(
            "https://i0.hdslb.com/bfs/x.jpg@96w_96h_1c.jpg?foo=1",
            coverThumbUrl("https://i0.hdslb.com/bfs/x.jpg?foo=1", 96),
        )
    }

    @Test
    fun `hdslb 已带尺寸后缀原样放行`() {
        val sized = "https://i0.hdslb.com/bfs/x.jpg@800w_800h_1c.jpg"
        assertEquals(sized, coverThumbUrl(sized, 96))
    }

    @Test
    fun `ytimg 封面改 mqdefault`() {
        val t = Track(id = "1", picUrl = "https://i.ytimg.com/vi/abc/maxresdefault.jpg")
        assertEquals("https://i.ytimg.com/vi/abc/mqdefault.jpg", t.coverUrl(null, 96))
    }

    @Test
    fun `ytimg 封面 sizePx 分档——≤320 取 mq、更大取 hq`() {
        val t = Track(id = "1", picUrl = "https://i.ytimg.com/vi/abc/maxresdefault.jpg")
        assertEquals("https://i.ytimg.com/vi/abc/mqdefault.jpg", t.coverUrl(null, 320))
        assertEquals("https://i.ytimg.com/vi/abc/hqdefault.jpg", t.coverUrl(null, 720))
        // sd/maxres 在非高清源上 404——请求再大也不升档过 hq
        assertEquals("https://i.ytimg.com/vi/abc/hqdefault.jpg", t.coverUrl(null, 1600))
    }

    @Test
    fun `ytimg 已是目标档位输入幂等`() {
        assertEquals(
            "https://i.ytimg.com/vi/abc/mqdefault.jpg",
            coverThumbUrl("https://i.ytimg.com/vi/abc/mqdefault.jpg", 96),
        )
        assertEquals(
            "https://i.ytimg.com/vi/abc/hqdefault.jpg",
            coverThumbUrl("https://i.ytimg.com/vi/abc/hqdefault.jpg", 720),
        )
    }

    @Test
    fun `coverThumbUrl 字符串源同口径——空值归 null、http 升 https`() {
        assertNull(coverThumbUrl(null, 96))
        assertNull(coverThumbUrl("  ", 96))
        assertEquals(
            "https://i.ytimg.com/vi/abc/hqdefault.jpg",
            coverThumbUrl("http://i.ytimg.com/vi/abc/default.jpg", 720),
        )
    }

    @Test
    fun `scheme host 大小写不敏感——仍按 netease 改写`() {
        assertEquals(
            "https://P1.MUSIC.126.NET/x.jpg?param=96y96",
            coverThumbUrl("HTTPS://P1.MUSIC.126.NET/x.jpg", 96),
        )
    }

    @Test
    fun `协议相对 url 补 https 后按 host 改写`() {
        assertEquals(
            "https://i0.hdslb.com/bfs/x.jpg@96w_96h_1c.jpg",
            coverThumbUrl("//i0.hdslb.com/bfs/x.jpg", 96),
        )
        // web coverSizeUrl('//p1.MUSIC.126.NET/x.jpg', 80) 同口径
        assertEquals(
            "https://p1.MUSIC.126.NET/x.jpg?param=80y80",
            coverThumbUrl("//p1.MUSIC.126.NET/x.jpg", 80),
        )
    }

    @Test
    fun `大尺寸请求按 sizePx 透传 CDN 参数`() {
        assertEquals(
            "https://p1.music.126.net/a/b.jpg?param=1080y1080",
            coverThumbUrl("https://p1.music.126.net/a/b.jpg", 1080),
        )
        assertEquals(
            "https://i0.hdslb.com/bfs/xx.jpg@1080w_1080h_1c.jpg",
            coverThumbUrl("https://i0.hdslb.com/bfs/xx.jpg", 1080),
        )
        assertEquals(
            "https://y.gtimg.cn/music/photo_new/T002R1080x1080M000abc.jpg",
            coverThumbUrl("https://y.gtimg.cn/music/photo_new/T002R300x300M000abc.jpg", 1080),
        )
        // 非 CDN host 原样（已升 https）透传
        assertEquals("https://example.com/x.jpg", coverThumbUrl("http://example.com/x.jpg", 1080))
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
