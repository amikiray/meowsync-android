package io.github.aimkiray.meowsync.core.util

import io.github.aimkiray.meowsync.core.model.UnlockSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * spec §3.3 `mediaLinkParse` 全表钉测——正则以服务端
 * `src/shared/predicates.js`（BVID_IN_TEXT_RE/YT_ID_RE/YT_URL_RES）
 * 与 web `SourcePicker.vue` 直绑支为逐字同形锚：
 * - BVID 文本内命中即 bilibili（大小写 /i 宽松进、`BV` 前缀归一出、后 9 位编码串不动）；
 * - YT 六类 URL 形态 + 裸 11 位含非数字 → youtube；
 * - av 号 / b23.tv 短链 / 纯数字 11 位 / 形残 BV / 空串 → null；
 * - 判定序 B 先于 Y（yt 形态串内含 BV 形子串也先判 bilibili——服务端同序）。
 *
 * 注意：非锚定 `BVID_IN_TEXT_RE.find` 是子串捕——`BV1` + >9 位尾随字母数字
 * 仍以前 12 位命中（服务端同形），规格验收表「BV1xxxxxxxxxx→null」行与
 * 该语义相左，本测试钉代码真值（见 `BV 形残与超长` 用例注释）。
 */
class MediaLinkParseTest {

    // ── BV 支 ──

    @Test
    fun `BV 裸串与 bilibili URL`() {
        assertEquals(
            MediaLinkRef(UnlockSource.BILIBILI, "BV1xx411c7mD"),
            mediaLinkParse("BV1xx411c7mD"),
        )
        assertEquals(
            MediaLinkRef(UnlockSource.BILIBILI, "BV1xx411c7mD"),
            mediaLinkParse("https://www.bilibili.com/video/BV1xx411c7mD?p=2"),
        )
        assertEquals(
            MediaLinkRef(UnlockSource.BILIBILI, "BV1xx411c7mD"),
            mediaLinkParse("bilibili.com/video/BV1xx411c7mD"),
        )
    }

    @Test
    fun `BV 文本内小写前缀归一 - 后 9 位编码串不动`() {
        // 小写 bv 命中 /i 宽松形，mediaId 前缀恒归一 BV（B 站接口大小写敏感）
        assertEquals(
            MediaLinkRef(UnlockSource.BILIBILI, "BV1xx411c7md"),
            mediaLinkParse("看 bv1xx411c7md 这个"),
        )
        assertEquals(
            MediaLinkRef(UnlockSource.BILIBILI, "BV1xx411c7md"),
            mediaLinkParse("bv1xx411c7md"),
        )
        // 混合大小写前缀同归一；尾随大小写敏感串逐字保留
        assertEquals(
            MediaLinkRef(UnlockSource.BILIBILI, "BV1Ab2Cd3Ef4"),
            mediaLinkParse("bV1Ab2Cd3Ef4"),
        )
    }

    // ── YouTube 支 ──

    @Test
    fun `yt watch 与短链与 music-nocookie 变体`() {
        assertEquals(
            MediaLinkRef(UnlockSource.YOUTUBE, "dQw4w9WgXcQ"),
            mediaLinkParse("https://www.youtube.com/watch?v=dQw4w9WgXcQ"),
        )
        assertEquals(
            MediaLinkRef(UnlockSource.YOUTUBE, "dQw4w9WgXcQ"),
            mediaLinkParse("youtu.be/dQw4w9WgXcQ"),
        )
        assertEquals(
            MediaLinkRef(UnlockSource.YOUTUBE, "dQw4w9WgXcQ"),
            mediaLinkParse("https://youtu.be/dQw4w9WgXcQ?t=42"),
        )
        // watch?v= 非首参（v= 前允许其它参数段）；music.youtube.com 与 -nocookie 域同表
        assertEquals(
            MediaLinkRef(UnlockSource.YOUTUBE, "dQw4w9WgXcQ"),
            mediaLinkParse("https://www.youtube.com/watch?foo=1&v=dQw4w9WgXcQ&t=10"),
        )
        assertEquals(
            MediaLinkRef(UnlockSource.YOUTUBE, "dQw4w9WgXcQ"),
            mediaLinkParse("https://music.youtube.com/watch?v=dQw4w9WgXcQ"),
        )
        assertEquals(
            MediaLinkRef(UnlockSource.YOUTUBE, "dQw4w9WgXcQ"),
            mediaLinkParse("https://www.youtube-nocookie.com/embed/dQw4w9WgXcQ"),
        )
    }

    @Test
    fun `yt shorts embed live v 四路径形态`() {
        for (url in listOf(
            "https://www.youtube.com/shorts/dQw4w9WgXcQ",
            "youtube.com/shorts/dQw4w9WgXcQ",
            "https://www.youtube.com/embed/dQw4w9WgXcQ",
            "https://www.youtube.com/live/dQw4w9WgXcQ",
            "https://www.youtube.com/v/dQw4w9WgXcQ",
        )) {
            assertEquals(MediaLinkRef(UnlockSource.YOUTUBE, "dQw4w9WgXcQ"), mediaLinkParse(url), url)
        }
    }

    @Test
    fun `yt 参数形态与裸 11 位`() {
        // ?yt=/&yt= 第三表——本站还原链形态
        assertEquals(
            MediaLinkRef(UnlockSource.YOUTUBE, "dQw4w9WgXcQ"),
            mediaLinkParse("?yt=dQw4w9WgXcQ"),
        )
        assertEquals(
            MediaLinkRef(UnlockSource.YOUTUBE, "dQw4w9WgXcQ"),
            mediaLinkParse("https://meowsync.local/?x=1&yt=dQw4w9WgXcQ"),
        )
        // 裸 11 位须含非数字——下划线/连字符属合法字符
        assertEquals(
            MediaLinkRef(UnlockSource.YOUTUBE, "dQw4w9WgXcQ"),
            mediaLinkParse("dQw4w9WgXcQ"),
        )
        assertEquals(
            MediaLinkRef(UnlockSource.YOUTUBE, "aBc_09-xYz1"),
            mediaLinkParse("aBc_09-xYz1"),
        )
        // 只含一个非数字也够闸（10 数字 + 1 字母 = YT id 非网易 id）
        assertEquals(
            MediaLinkRef(UnlockSource.YOUTUBE, "1234567890a"),
            mediaLinkParse("1234567890a"),
        )
        // 首尾空白先 trim
        assertEquals(
            MediaLinkRef(UnlockSource.YOUTUBE, "dQw4w9WgXcQ"),
            mediaLinkParse("  dQw4w9WgXcQ  "),
        )
    }

    // ── 判定序：B 先于 Y ──

    @Test
    fun `BV 先于 yt 判定 - yt 形态串内 BV 子串也先判 bilibili`() {
        // 文本同含 yt 链与 BV 串 → BV 胜（BVID_IN_TEXT_RE 先行，服务端同序）
        assertEquals(
            MediaLinkRef(UnlockSource.BILIBILI, "BV1xx411c7mD"),
            mediaLinkParse("对比 BV1xx411c7mD 和 https://youtu.be/dQw4w9WgXcQ"),
        )
        // 极端：v= 值本身呈 BV 形（BV1+9 位恰 12 字符子串）→ 仍判 bilibili
        assertEquals(
            MediaLinkRef(UnlockSource.BILIBILI, "BV1xx411c7mD"),
            mediaLinkParse("https://www.youtube.com/watch?v=BV1xx411c7mD"),
        )
    }

    // ── 拒收面 ──

    @Test
    fun `av 号与 b23 短链与纯数字 11 位拒收`() {
        // av 号/b23.tv 短链本地不解析（D7 远端解析支接管——VM 侧
        // isBiliDirectBindInput 谓词收单后交 GET /unlock/resolve-media；
        // 本解析器维持纯正则零出站不变）
        assertNull(mediaLinkParse("av170001"))
        assertNull(mediaLinkParse("b23.tv/abc123"))
        assertNull(mediaLinkParse("https://b23.tv/abc123"))
        // 纯数字 11 位与网易云 id 撞型——裸分支「含非数字」闸拒收
        assertNull(mediaLinkParse("12345678901"))
        // 12 位以上纯形态更不收（YT_ID_RE 恒 11 位整串匹配）
        assertNull(mediaLinkParse("abcdefghijkl"))
        assertNull(mediaLinkParse("dQw4w9WgXcQx"))
    }

    @Test
    fun `远端解析支接管形态同钉本地拒收`() {
        // D7 二级流前置闸：以下服务端 isBiliDirectBindInput 收单形态在本地
        // mediaLinkParse 恒 miss——交远端归一，本地解析器语义不动
        assertNull(mediaLinkParse("AV170001"))
        assertNull(mediaLinkParse("bili2233.cn/xYz9"))
        assertNull(mediaLinkParse("https://bili2233.cn/xYz9"))
        // 包裹分享文本——短链域名内嵌于文本，本地无短链支仍 null
        assertNull(mediaLinkParse("【视频标题】 https://b23.tv/abc123 复制打开"))
        // bilibili.com 非 BV 路径（medialist 收藏夹等）——本地拒收远端按 kind 分诊
        assertNull(mediaLinkParse("bilibili.com/medialist/play/ml123456"))
    }

    @Test
    fun `BV 形残与超长 - 非锚定子串捕真值`() {
        // <12 位：BV1 后不足 9 位不命中
        assertNull(mediaLinkParse("BV1xxx"))
        // 规格验收表列「BV1xxxxxxxxxx（>12 位）→null」，但 BVID_IN_TEXT_RE
        // 非锚定（服务端同形）——13 位串前 12 位子串命中，钉代码真值：
        // 解析产物为前 12 位 BV 串而非 null（规格表此行与 §3.3 代码块相左，
        // 以代码块/服务端同形为准，偏离已报 CTO）
        assertEquals(
            MediaLinkRef(UnlockSource.BILIBILI, "BV1xxxxxxxxx"),
            mediaLinkParse("BV1xxxxxxxxxx"),
        )
    }

    @Test
    fun `空串空白与 qq 形态`() {
        assertNull(mediaLinkParse(""))
        assertNull(mediaLinkParse("   "))
        assertNull(mediaLinkParse("qq:0034abc"))
        // qq.com 域普通文本无 BV/yt 形态 → null
        assertNull(mediaLinkParse("https://y.qq.com/n/ryqq/songDetail/0022a1Xb"))
        // §3.3 明示：isBilibiliInput 的 qq 域排除是给歌单导入链的，本解析器不做
        // 域排——换源直绑输入极短，BVID 命中即绑（qq 域文本含 BV 形 token 仍判
        // bilibili，若实测误伤再补域排）
        assertEquals(
            MediaLinkRef(UnlockSource.BILIBILI, "BV1xx411c7mD"),
            mediaLinkParse("https://y.qq.com/x/BV1xx411c7mD"),
        )
    }
}
