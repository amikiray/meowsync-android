package io.github.aimkiray.meowsync.core.util

import io.github.aimkiray.meowsync.core.model.FileMeta
import io.github.aimkiray.meowsync.core.model.Track
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** §8.7 封面 URL 归一 + CDN 缩略 */
class CoverUrlsTest {
    private val base = "http://192.168.1.5:3101".toHttpUrl()

    // commonMain（ServerUrlProvider?）与 androidMain（HttpUrl?）两族同名
    // overload 并存——null base 须显式定型，本测试钉的是 HttpUrl 面
    private val httpUrlNull: HttpUrl? = null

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
            coverThumbUrl("https://p1.music.126.net/al.jpg?param=140y140", 960, httpUrlNull),
        )
        assertEquals(
            "https://p1.music.126.net/al.jpg?x=1&param=960y960",
            coverThumbUrl("https://p1.music.126.net/al.jpg?x=1&param=140y140", 960, httpUrlNull),
        )
    }

    @Test
    fun `B站 hdslb 封面改 -at-w_h 缩略`() {
        val t = Track(id = "1", picUrl = "https://i0.hdslb.com/bfs/xx.jpg")
        assertEquals("https://i0.hdslb.com/bfs/xx.jpg@96w_96h_1c.jpg", t.coverUrl(null, 96))
    }

    @Test
    fun `hdslb 带 query——-at-WxH 后缀插在 query 前`() {
        assertEquals(
            "https://i0.hdslb.com/bfs/x.jpg@96w_96h_1c.jpg?foo=1",
            coverThumbUrl("https://i0.hdslb.com/bfs/x.jpg?foo=1", 96, httpUrlNull),
        )
    }

    @Test
    fun `hdslb 已带尺寸后缀原样放行`() {
        val sized = "https://i0.hdslb.com/bfs/x.jpg@800w_800h_1c.jpg"
        assertEquals(sized, coverThumbUrl(sized, 96, httpUrlNull))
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
            coverThumbUrl("https://i.ytimg.com/vi/abc/mqdefault.jpg", 96, httpUrlNull),
        )
        assertEquals(
            "https://i.ytimg.com/vi/abc/hqdefault.jpg",
            coverThumbUrl("https://i.ytimg.com/vi/abc/hqdefault.jpg", 720, httpUrlNull),
        )
    }

    @Test
    fun `coverThumbUrl 字符串源同口径——空值归 null、http 升 https`() {
        assertNull(coverThumbUrl(null, 96, httpUrlNull))
        assertNull(coverThumbUrl("  ", 96, httpUrlNull))
        assertEquals(
            "https://i.ytimg.com/vi/abc/hqdefault.jpg",
            coverThumbUrl("http://i.ytimg.com/vi/abc/default.jpg", 720, httpUrlNull),
        )
    }

    @Test
    fun `scheme host 大小写不敏感——仍按 netease 改写`() {
        assertEquals(
            "https://P1.MUSIC.126.NET/x.jpg?param=96y96",
            coverThumbUrl("HTTPS://P1.MUSIC.126.NET/x.jpg", 96, httpUrlNull),
        )
    }

    @Test
    fun `协议相对 url 补 https 后按 host 改写`() {
        assertEquals(
            "https://i0.hdslb.com/bfs/x.jpg@96w_96h_1c.jpg",
            coverThumbUrl("//i0.hdslb.com/bfs/x.jpg", 96, httpUrlNull),
        )
        // web coverSizeUrl('//p1.MUSIC.126.NET/x.jpg', 80) 同口径
        assertEquals(
            "https://p1.MUSIC.126.NET/x.jpg?param=80y80",
            coverThumbUrl("//p1.MUSIC.126.NET/x.jpg", 80, httpUrlNull),
        )
    }

    @Test
    fun `大尺寸请求按 sizePx 透传 CDN 参数`() {
        assertEquals(
            "https://p1.music.126.net/a/b.jpg?param=1080y1080",
            coverThumbUrl("https://p1.music.126.net/a/b.jpg", 1080, httpUrlNull),
        )
        assertEquals(
            "https://i0.hdslb.com/bfs/xx.jpg@1080w_1080h_1c.jpg",
            coverThumbUrl("https://i0.hdslb.com/bfs/xx.jpg", 1080, httpUrlNull),
        )
        // qq gtimg 尺寸段只认离散桶——1080 向上吸附钳到最大桶 800（非透传）
        assertEquals(
            "https://y.gtimg.cn/music/photo_new/T002R800x800M000abc.jpg",
            coverThumbUrl("https://y.gtimg.cn/music/photo_new/T002R300x300M000abc.jpg", 1080, httpUrlNull),
        )
        // 非 CDN host 原样（已升 https）透传
        assertEquals("https://example.com/x.jpg", coverThumbUrl("http://example.com/x.jpg", 1080, httpUrlNull))
    }

    @Test
    fun `qq gtimg 封面改 T002R 尺寸——px 向上吸附离散桶`() {
        // 上游只认 68/90/150/180/300/500/800 离散桶，任意 px（如 96）直写
        // 会 404——对齐服务端 song.js:qqCoverBucket 向上吸附口径
        val t = Track(id = "1", picUrl = "https://y.gtimg.cn/music/photo_new/T002R300x300M000abc.jpg")
        assertEquals("https://y.gtimg.cn/music/photo_new/T002R150x150M000abc.jpg", t.coverUrl(null, 96))
    }

    @Test
    fun `qq gtimg T002R 桶吸附边界——96→150、320→500、超界钳 800、小位归 68`() {
        val url = "https://y.gtimg.cn/music/photo_new/T002R300x300M000abc.jpg"
        assertEquals(
            "https://y.gtimg.cn/music/photo_new/T002R150x150M000abc.jpg",
            coverThumbUrl(url, 96, httpUrlNull),
        )
        assertEquals(
            "https://y.gtimg.cn/music/photo_new/T002R500x500M000abc.jpg",
            coverThumbUrl(url, 320, httpUrlNull),
        )
        // 桶值本身幂等（300/800 原样落桶）；>800 钳最大桶
        assertEquals(
            "https://y.gtimg.cn/music/photo_new/T002R300x300M000abc.jpg",
            coverThumbUrl(url, 300, httpUrlNull),
        )
        assertEquals(
            "https://y.gtimg.cn/music/photo_new/T002R800x800M000abc.jpg",
            coverThumbUrl(url, 801, httpUrlNull),
        )
        // ≤最小桶（含负值脏入参）归 68——任意入参都产合法桶值
        assertEquals(
            "https://y.gtimg.cn/music/photo_new/T002R68x68M000abc.jpg",
            coverThumbUrl(url, 30, httpUrlNull),
        )
        assertEquals(
            "https://y.gtimg.cn/music/photo_new/T002R68x68M000abc.jpg",
            coverThumbUrl(url, -5, httpUrlNull),
        )
        // 非 T002R 形态的 gtimg URL 不改写（replace 无命中原样）
        assertEquals(
            "https://y.gtimg.cn/other/x.jpg",
            coverThumbUrl("https://y.gtimg.cn/other/x.jpg", 96, httpUrlNull),
        )
    }

    @Test
    fun `al 专辑对象取 picUrl 兜底`() {
        val t = json_AlTrack()
        assertEquals("https://p2.music.126.net/al.jpg?param=192y192", t.coverUrl(null))
    }

    // ---- /img-proxy 包装（与 web song.js:proxiedCoverUrl 同口径） ----

    @Test
    fun `白名单图床域各一例包 img-proxy——与 img-proxy-hosts-js 同表`() {
        // 与 src/shared/img-proxy-hosts.js 逐字对齐的九域——改表须双端同改
        val cases = listOf(
            "https://i.ytimg.com/vi/x/hqdefault.jpg",
            "https://yt3.ggpht.com/a/b/c=s88",
            "https://i0.hdslb.com/bfs/x.jpg",
            "https://p1.music.126.net/a/b.jpg",
            "https://y.gtimg.cn/music/photo_new/T002R300x300M000abc.jpg",
            "https://p.qpic.cn/music_cover/x/123.jpg",
            // QQ 歌单封面实测宿主（imgurl/diss_cover/logo 落点，http 明文侧同名单）
            "https://music-file.y.qq.com/imgurl/x.jpg",
            "https://qpic.y.qq.com/diss_cover/x.jpg",
            "https://img.kuwo.cn/star/x.jpg",
        )
        for (target in cases) {
            val u = proxiedCoverUrl(target, base)!!.toHttpUrl()
            assertEquals(base.host, u.host)
            assertEquals("/img-proxy", u.encodedPath)
            // 内嵌串编码可回读——url= 值是 parsed.href 形（ASCII 输入即原串）
            assertEquals(target, u.queryParameter("url"))
        }
        assertEquals(
            "http://192.168.1.5:3101/img-proxy?url=https%3A%2F%2Fi.ytimg.com%2Fvi%2Fx%2Fhqdefault.jpg",
            proxiedCoverUrl("https://i.ytimg.com/vi/x/hqdefault.jpg", base),
        )
    }

    @Test
    fun `内嵌 query 的 param 与中文编码可回读`() {
        val target = "https://p1.music.126.net/a/b.jpg?param=720y720&x=歌词"
        val u = proxiedCoverUrl(target, base)!!.toHttpUrl()
        // 内嵌 '&' 必须编码进 url 值——否则拆键截断；回读得 parsed.href 编码形
        //（web 同——url= 值本就是 encodeURIComponent(href)）
        assertEquals(target.toHttpUrl().toString(), u.queryParameter("url"))
        assertEquals(1, u.querySize)
    }

    @Test
    fun `已代理形与本服务链与相对链直通`() {
        // 本服务前缀绝对代理形——幂等不双包
        val proxied = "http://192.168.1.5:3101/img-proxy?url=https%3A%2F%2Fi.ytimg.com%2Fx.jpg"
        assertEquals(proxied, proxiedCoverUrl(proxied, base))
        // 裸相对代理形（同源相对引用）
        assertEquals("/img-proxy?url=x", proxiedCoverUrl("/img-proxy?url=x", base))
        // 本服务工件（file_ 封面等）
        assertEquals(
            "http://192.168.1.5:3101/downloads/songs/f/file?kind=cover",
            proxiedCoverUrl("http://192.168.1.5:3101/downloads/songs/f/file?kind=cover", base),
        )
        // 单斜杠相对链与非 http(s) scheme
        assertEquals("/covers/x.jpg", proxiedCoverUrl("/covers/x.jpg", base))
        assertEquals("data:image/png;base64,AA", proxiedCoverUrl("data:image/png;base64,AA", base))
    }

    @Test
    fun `非标端口与凭据与非白名单域 fail-closed 归 null`() {
        // 「页面不对外部源站发被动请求」不变式镜像——不放设备直连
        assertNull(proxiedCoverUrl("https://i.ytimg.com:8443/vi/x/hq.jpg", base))
        assertNull(proxiedCoverUrl("http://i.ytimg.com:8080/vi/x/hq.jpg", base))
        assertNull(proxiedCoverUrl("https://user:pw@i.ytimg.com/vi/x/hq.jpg", base))
        assertNull(proxiedCoverUrl("https://evil.example.com/x.jpg", base))
        // 同形伪装不享幂等直通——按非白名单归 null
        assertNull(proxiedCoverUrl("https://evil.example.com/img-proxy?url=x", base))
        assertNull(proxiedCoverUrl("//evil.example.com/img-proxy?url=x", base))
        // 蹭名/尾挂不命中白名单
        assertNull(proxiedCoverUrl("https://xytimg.com/x.jpg", base))
        assertNull(proxiedCoverUrl("https://ytimg.com.evil.com/x.jpg", base))
    }

    @Test
    fun `proxiedCoverUrl 无 base 原样透传`() {
        // 服务未配置无代理可发——维持现状直连
        val s = "https://i.ytimg.com/vi/x/hqdefault.jpg"
        assertEquals(s, proxiedCoverUrl(s, httpUrlNull))
        assertNull(proxiedCoverUrl(null, base))
        assertNull(proxiedCoverUrl("   ", base))
    }

    @Test
    fun `ytimg 候选链大位 maxres 到 hq 降档且各包代理`() {
        val raw = "https://i.ytimg.com/vi/abc/mqdefault.jpg"
        val out = coverThumbUrlCandidates(raw, 1500, base)
        assertEquals(
            listOf(
                "https://i.ytimg.com/vi/abc/maxresdefault.jpg",
                "https://i.ytimg.com/vi/abc/sddefault.jpg",
                "https://i.ytimg.com/vi/abc/hqdefault.jpg",
            ),
            out.map { it.toHttpUrl().queryParameter("url") },
        )
        // 小位只给 mq 单档
        assertEquals(
            listOf("https://i.ytimg.com/vi/abc/mqdefault.jpg"),
            coverThumbUrlCandidates(raw, 192, base).map { it.toHttpUrl().queryParameter("url") },
        )
    }

    @Test
    fun `netease 代理包装在 CDN 改写之外——url 内是缩放形`() {
        // 契约：先改写后包装——url= 内嵌的必须是缩放形 URL（param 已改 720y720）
        val u = coverThumbUrl("https://p1.music.126.net/al.jpg?param=140y140", 720, base)!!.toHttpUrl()
        assertEquals("/img-proxy", u.encodedPath)
        assertEquals("https://p1.music.126.net/al.jpg?param=720y720", u.queryParameter("url"))
        // 已代理形前置闸原样返回——126 param 改写不啃 url= 内嵌串
        val proxied = "http://192.168.1.5:3101/img-proxy?url=https%3A%2F%2Fp1.music.126.net%2Fx.jpg%3Fparam%3D140y140"
        assertEquals(proxied, coverThumbUrl(proxied, 720, base))
    }

    @Test
    fun `file_ 曲封面 base 前缀直通不包代理`() {
        val t = Track(id = "file_up/a.mp3", file = FileMeta(hasCover = true, coverV = 3))
        assertEquals(
            "http://192.168.1.5:3101/downloads/songs/file_up%2Fa.mp3/file?playlistId=local_uploads&kind=cover&v=3",
            t.coverUrl(base),
        )
    }

    @Test
    fun `coverUrl proxied false 直连——true 包代理`() {
        val t = Track(id = "1", picUrl = "https://i.ytimg.com/vi/abc/maxresdefault.jpg")
        // Media3 通知图等无凭据通道走直连（改写仍在）
        assertEquals(
            "https://i.ytimg.com/vi/abc/mqdefault.jpg",
            t.coverUrl(base, 96, proxied = false),
        )
        assertEquals(
            "http://192.168.1.5:3101/img-proxy?url=https%3A%2F%2Fi.ytimg.com%2Fvi%2Fabc%2Fmqdefault.jpg",
            t.coverUrl(base, 96),
        )
        // 非白名单 host 有 base 即 fail-closed
        assertNull(Track(id = "1", picUrl = "https://evil.example.com/x.jpg").coverUrl(base, 96))
    }

    @Test
    fun `coverUrls file_ 单元素与远程候选链`() {
        val f = Track(id = "file_up/a.mp3", file = FileMeta(hasCover = true, coverV = 3))
        assertEquals(
            listOf("http://192.168.1.5:3101/downloads/songs/file_up%2Fa.mp3/file?playlistId=local_uploads&kind=cover&v=3"),
            f.coverUrls(base),
        )
        assertEquals(emptyList<String>(), Track(id = "file_x", file = FileMeta(hasCover = false)).coverUrls(base))
        val yt = Track(id = "1", picUrl = "https://i.ytimg.com/vi/abc/mqdefault.jpg")
        assertEquals(3, yt.coverUrls(base, 1500).size)
        // proxied=false 候选链直连不包代理
        assertEquals(
            "https://i.ytimg.com/vi/abc/maxresdefault.jpg",
            yt.coverUrls(base, 1500, proxied = false).first(),
        )
    }

    @Test
    fun `已代理 URL 再过 coverThumbUrlCandidates——单元素原样幂等`() {
        // 前置闸命中即 listOf(s) 逐字节返回——不双包、不被档位链改写触碰
        val proxied = "http://192.168.1.5:3101/img-proxy?url=https%3A%2F%2Fi.ytimg.com%2Fvi%2Fx%2Fhqdefault.jpg"
        assertEquals(listOf(proxied), coverThumbUrlCandidates(proxied, 1500, base))
    }

    @Test
    fun `ytimg 非 default 尾段与 webp 尾段行为钉死`() {
        // 0.jpg：尾段正则 '/[\w-]*default[^/]*$' 无匹配——三档映射坍缩成原串，
        // distinct 归单元素（与 web 微差注记：web 候选链同走 replace 未匹配即
        // 原样，单元素属同口径而非新增路径）
        assertEquals(
            listOf("https://i.ytimg.com/vi/abc/0.jpg"),
            coverThumbUrlCandidates("https://i.ytimg.com/vi/abc/0.jpg", 1500, httpUrlNull),
        )
        // vi_webp/maxresdefault.webp：尾段含 'default' 命中正则——.webp 扩展名
        // 被吞、统一改写成 .jpg 档位链（web 微差：web 未专门测此形，此处按实现
        // 实际行为断言钉死——replace 吞扩展名形）
        assertEquals(
            listOf(
                "https://i.ytimg.com/vi_webp/abc/maxresdefault.jpg",
                "https://i.ytimg.com/vi_webp/abc/sddefault.jpg",
                "https://i.ytimg.com/vi_webp/abc/hqdefault.jpg",
            ),
            coverThumbUrlCandidates("https://i.ytimg.com/vi_webp/abc/maxresdefault.webp", 1500, httpUrlNull),
        )
    }

    @Test
    fun `ytimg 候选链 sizePx 边界——320 取 mq 单档、321 起降档链`() {
        val raw = "https://i.ytimg.com/vi/abc/maxresdefault.jpg"
        // 320 不触发大位链（判定是 >320）——走 coverThumbUrl 小位口径 mq
        assertEquals(
            listOf("https://i.ytimg.com/vi/abc/mqdefault.jpg"),
            coverThumbUrlCandidates(raw, 320, base).map { it.toHttpUrl().queryParameter("url") },
        )
        // 321 起 maxres→sd→hq 降档链，各包代理
        assertEquals(
            listOf(
                "https://i.ytimg.com/vi/abc/maxresdefault.jpg",
                "https://i.ytimg.com/vi/abc/sddefault.jpg",
                "https://i.ytimg.com/vi/abc/hqdefault.jpg",
            ),
            coverThumbUrlCandidates(raw, 321, base).map { it.toHttpUrl().queryParameter("url") },
        )
    }

    @Test
    fun `coverThumbUrlCandidates base 为 null——已代理输入原样透传`() {
        // isProxiedImg 幂等闸依赖 base 比对；base=null 时无代理可发——已代理串
        // 经 CDN 改写无命中（host 非图床）原样透传，维持旧直连行为
        val proxied = "https://192.168.1.5:3101/img-proxy?url=https%3A%2F%2Fi.ytimg.com%2Fx.jpg"
        assertEquals(listOf(proxied), coverThumbUrlCandidates(proxied, 192, httpUrlNull))
    }

    private fun json_AlTrack(): Track = JsonUtil.json.decodeFromString(
        Track.serializer(),
        """{"id":"1","al":{"id":9,"name":"A","picUrl":"http://p2.music.126.net/al.jpg"}}""",
    )
}
