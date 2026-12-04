package io.github.aimkiray.meowsync.core.util

import io.github.aimkiray.meowsync.core.model.Track
import io.github.aimkiray.meowsync.core.network.ServerUrlProvider
import io.github.aimkiray.meowsync.core.playback.FakeServerUrlProvider
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * commonMain `CoverThumbs.kt`（ServerUrlProvider 面）钉测——与 androidMain
 * `CoverUrlsTest`（okhttp HttpUrl 面）同一口径的双端共享路径：
 * - QQ gtimg `T002R{w}x{h}` 尺寸段离散桶吸附（[QQ_COVER_SIZE_BUCKETS]/
 *   [qqCoverBucket] 单源在 commonMain，android 变体同包复用）；
 * - img-proxy 白名单含 QQ 歌单封面双宿主（music-file/qpic.y.qq.com——
 *   与 src/shared/img-proxy-hosts.js 同表逐字对齐）。
 */
class CoverThumbsTest {

    private val base = FakeServerUrlProvider("http://192.168.1.5:3101/")

    /**
     * android 单测编译面同时可见 commonMain（ServerUrlProvider?）与
     * androidMain（HttpUrl?）两族同名 overload——裸 null/缺省实参歧义，
     * 显式定型 `ServerUrlProvider?` 锚定本测试钉的 commonMain 面（同
     * CoverUrlsTest `httpUrlNull` 手法的对侧）。
     */
    private val noBase: ServerUrlProvider? = null

    @Test
    fun `qq gtimg T002R 尺寸向上吸附离散桶`() {
        val url = "https://y.gtimg.cn/music/photo_new/T002R300x300M000abc.jpg"
        // 96/320 非桶值——向上吸附最近 ≥px 桶（宁大勿小，任意值直写会 404）
        assertEquals(
            "https://y.gtimg.cn/music/photo_new/T002R150x150M000abc.jpg",
            coverThumbUrl(url, 96, noBase),
        )
        assertEquals(
            "https://y.gtimg.cn/music/photo_new/T002R500x500M000abc.jpg",
            coverThumbUrl(url, 320, noBase),
        )
        // 桶值幂等；>800 钳最大桶；≤68（含负值）归最小桶
        assertEquals(
            "https://y.gtimg.cn/music/photo_new/T002R300x300M000abc.jpg",
            coverThumbUrl(url, 300, noBase),
        )
        assertEquals(
            "https://y.gtimg.cn/music/photo_new/T002R800x800M000abc.jpg",
            coverThumbUrl(url, 1080, noBase),
        )
        assertEquals(
            "https://y.gtimg.cn/music/photo_new/T002R68x68M000abc.jpg",
            coverThumbUrl(url, 30, noBase),
        )
        // 非 gtimg 宿主不触 T002R 段（即使路径串形似也不改写 host 外规则）
        assertEquals(
            "https://example.com/T002R300x300.jpg?param=96y96",
            coverThumbUrl("https://example.com/T002R300x300.jpg?param=96y96", 96, noBase),
        )
    }

    @Test
    fun `img-proxy 白名单放行 qq 双宿主`() {
        for (target in listOf(
            "https://music-file.y.qq.com/imgurl/x.jpg",
            "https://qpic.y.qq.com/diss_cover/x.jpg",
        )) {
            val u = proxiedCoverUrl(target, base)
            assertEquals(
                "http://192.168.1.5:3101/img-proxy?url=" +
                    target.replace(":", "%3A").replace("/", "%2F"),
                u,
            )
        }
        // 收窄语义钉死：其它 y.qq.com 子域（u./c./shc 等 JSON 端点域）仍拒
        assertNull(proxiedCoverUrl("https://u.y.qq.com/cgi-bin/x", base))
    }

    @Test
    fun `netease track 无顶层 picUrl 时回退 al picUrl`() {
        // Netease tracks NEVER carry top-level picUrl — artwork lives
        // exclusively in al.picUrl. The canonical chain must resolve it;
        // picUrl-only resolution is the permanent-placeholder bug being fixed.
        val alUrl = "https://p1.music.126.net/album.jpg"
        val track = Track(
            id = "33894312",
            al = buildJsonObject { put("picUrl", alUrl) },
        )
        assertEquals(null, track.picUrl)
        assertEquals(alUrl, track.albumOrNull?.picUrl)
        assertEquals(
            coverThumbUrl(alUrl, 160, noBase),
            coverUrl(track, noBase, 160),
        )
        assertEquals(
            listOf(coverThumbUrl(alUrl, 160, noBase)),
            coverUrls(track, noBase, 160),
        )
        // Top-level picUrl wins when both exist (chain priority unchanged).
        val topUrl = "https://p1.music.126.net/top.jpg"
        val both = Track(
            id = "1",
            picUrl = topUrl,
            al = buildJsonObject { put("picUrl", alUrl) },
        )
        assertEquals(coverThumbUrl(topUrl, 160, noBase), coverUrl(both, noBase, 160))
        // No artwork anywhere: chain yields nothing, never a bogus URL.
        assertEquals(null, coverUrl(Track(id = "2"), noBase, 160))
        assertEquals(emptyList(), coverUrls(Track(id = "2"), noBase, 160))
    }
}
