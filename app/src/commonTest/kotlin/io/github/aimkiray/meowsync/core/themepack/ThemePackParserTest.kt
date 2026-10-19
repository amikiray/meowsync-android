package io.github.aimkiray.meowsync.core.themepack

import androidx.compose.ui.graphics.Color
import kotlin.math.pow
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import okio.ByteString
import okio.ByteString.Companion.encodeUtf8
import okio.FileSystem
import okio.Path

/**
 * §9.2 Parser 钉测——断言粒度 = 逐槽精确 ARGB Long（映射唯一正确性载体）。
 * `fixture-6048` 用规格 §2 实录键值 → 断言 visual-v3 §1 终表走查值逐字对齐。
 */
class ThemePackParserTest {
    private val fs = FileSystem.SYSTEM
    private lateinit var dir: Path
    private lateinit var scratch: Path

    @BeforeTest
    fun setup() {
        dir = newTempDir("parser")
        scratch = dir / "scratch"
    }

    @AfterTest
    fun teardown() {
        runCatching { fs.deleteRecursively(dir) }
    }

    // ── 夹具 ──

    /** §2 实录 28 键（库洛米 6048 值系——键名/色值是事实数据，非版权资产） */
    private fun config6048() = TestZipBuilder.configTxt(
        "back_color" to "#000000",
        "theme_type" to "2",
        "lightskin" to "#000000",
        "skin_text_main_color" to "#5b3e77",
        "skin_text_sub_color" to "#805b3e77",
        "skin_text_gray_color" to "#295b3e77",
        "skin_text_guide_color" to "#4d5b3e77",
        "skin_highlight_color" to "#c498e0",
        "skin_highlight_disabled_color" to "#80c498e0",
        "skin_highlight_selected_color" to "#cba7e3",
        "skin_divider_color" to "#0d5b3e77",
        "skin_button_text_color" to "#e9e4ef",
        "skin_mask_color" to "#1f5b3e77",
        "skin_sub_mask_color" to "#1f5b3e77",
        "skin_main_search_text_color" to "#4d5b3e77",
        "skin_floor_color" to "#e9e4ef",
        "skin_search_content_color" to "#1f5b3e77",
        "skin_banner_tips_color" to "#c498e0",
        "skin_button_border_color" to "#335b3e77",
        "skin_text_songlistheader_color" to "#5b3e77",
        "skin_progress_left_color" to "#ffffff",
        "skin_progress_load_color" to "#ffffff",
        "skin_progress_right_color" to "#1affffff",
        "skin_mutil_minibg_color" to "#00000000",
        "skin_topbar_bg_color" to "#00000000",
        "skin_common_tab_color" to "#00000000",
        "skin_common_listitem_bg_color" to "#005b3e77",
        "skin_list_header_bg_color" to "#26000000",
    )

    private fun writeOuter(bytes: ByteString, name: String = "pack.zip"): Path =
        (dir / name).writeBytes(fs, bytes)

    private fun parseOk(path: Path, hint: String? = null): ThemePackDraft {
        val r = ThemePackParser.parse(fs, path, scratch, hint)
        assertIs<ThemePackParseResult.Ok>(r, "expected Ok: $r")
        return r.draft
    }

    private fun parseErr(path: Path, hint: String? = null): ThemePackParseResult.Err {
        val r = ThemePackParser.parse(fs, path, scratch, hint)
        assertIs<ThemePackParseResult.Err>(r, "expected Err: $r")
        return r
    }

    /** WCAG 对比度 (L浅+0.05)/(L深+0.05)——Parser 私有闸同款公式，v4 地板断言用 */
    private fun contrastOf(a: Color, b: Color): Double {
        fun lum(c: Color): Double {
            fun ch(v: Float): Double =
                if (v <= 0.04045f) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4)
            return 0.2126 * ch(c.red) + 0.7152 * ch(c.green) + 0.0722 * ch(c.blue)
        }
        val la = lum(a); val lb = lum(b)
        return (maxOf(la, lb) + 0.05) / (minOf(la, lb) + 0.05)
    }

    // ── v3 §1 终表样例走查：15 槽逐断言 ──

    @Test
    fun `fixture-6048 全键 - 15 槽逐断言对齐 v3-1 走查值`() {
        val pack = writeOuter(TestZipBuilder.qqPack(config6048()), "10006048.zip")
        val d = parseOk(pack, "10006048.zip")

        // v3 §1 终表逐行核
        assertEquals(Color(0xFFE9E4EF), d.colors.pxBg)          // floor 优先（back 哨兵被越过）
        assertEquals(Color(0xFFE9E4EF), d.colors.pxSurface)     // floor
        assertEquals(Color(0xFFD8D0E0), d.colors.pxSurfaceHi)   // over(#1F5B3E77, surface)
        assertEquals(Color(0xFFC498E0), d.colors.pxPrimary)     // highlight
        assertEquals(Color(0x80C498E0), d.colors.pxPrimaryDim)  // highlight_disabled
        assertEquals(Color(0xFFE9E4EF), d.colors.pxOnPrimary)   // button_text
        assertEquals(Color(0xFF5B3E77), d.colors.pxText)        // text_main
        assertEquals(Color(0x805B3E77), d.colors.pxTextDim)     // text_sub
        // v4 #12：over(#0D5B3E77)=#E2DCE9 对 surface 对比 ~1.06 败地板闸 →
        // mix(pxText, pxSurface, .35)=#8D78A1（keyHit 两源或，matched 计数不变）
        assertEquals(Color(0xFF8D78A1), d.colors.pxBorder)
        assertEquals(Color(0xFFCBA7E3), d.colors.pxBorderHi)    // highlight_selected
        assertEquals(Color(0xFFB3261E), d.colors.pxError)       // builtin 亮系（panelIsDark=false）
        assertEquals(Color(0xFFC498E0), d.colors.pxWarn)        // banner_tips
        // 白 progress 败闸（1.25<1.8）→ highlight 过闸取用（vs pxSurface 实测
        // 1.88≥1.8；规格走查记 #926BAC 系按 pxSurfaceHi 口径约 1.5 所推——
        // §1 公式明确 vs pxSurface，以公式为准）
        assertEquals(Color(0xFFC498E0), d.colors.pxInfo)
        assertEquals(Color(0x605B3E77), d.colors.pxScrim)       // mask→minA 0x60
        assertEquals(Color(0x4D1B1324), d.colors.pxShadow)      // 亮包软影 mix(#000,#5B3E77,.30)@.30

        assertTrue(!d.isDark)                                   // §1 走查锚：floor 浅底 → 亮包
        assertTrue(!d.panelIsDark)
        assertEquals(14, d.matchedKeyCount)                     // 仅 pxError 走 builtin
        assertEquals("qq10006048", d.packId)
        assertEquals("10006048", d.qqPackId)
        assertEquals("QQ 皮肤 #10006048", d.displayName)        // 全数字 stem → 二级 fallback
        assertTrue(d.rawConfig.containsKey("theme_type"))       // 裸数字键入原文
        assertEquals("2", d.rawConfig["theme_type"])
        assertEquals(28, d.rawConfig.size)
        assertEquals(40, d.contentHashHex.length)               // sha1 hex
    }

    // ── §3.4 composite 边界矩阵：α 六档 ──

    @Test
    fun `composite α 边界 - 0x00 与 0x07 判缺-0x08 叠色-0xFF 直取`() {
        fun slotFor(alpha: Int): Long {
            // 单层嵌套包：floor 必给（面板锚），list_header 变 α 受检
            val cfg = TestZipBuilder.configTxt(
                "back_color" to "#000000",
                "skin_floor_color" to "#e9e4ef",
                "skin_list_header_bg_color" to "#${alpha.toString(16).padStart(2, '0')}112233",
                "skin_highlight_color" to "#c498e0",
            )
            val p = writeOuter(TestZipBuilder.qqPack(cfg), "m$alpha.zip")
            val d = parseOk(p, "m$alpha.zip")
            return d.colorSlots.getValue("pxSurfaceHi")
        }
        // α=0x00/0x07 → 候选判缺 → shade(pxSurface, 0.08) 派生
        val derived = slotFor(0x00)
        assertEquals(derived, slotFor(0x07))
        // shade(#E9E4EF, 0.08)：luma=230≥128 → mix toward 黑 = 逐道 (1-0.08)*v
        // r:233*0.92=214.36→214=0xD6; g:228*0.92=209.76→210=0xD2; b:239*0.92=219.88→220=0xDC
        assertEquals(0xFFD6D2DCL, derived)
        // α=0x08 → 叠色 over(#08112233, #E9E4EF)：a=8/255
        // r: 0x11*0.0314+233*0.9686 = 0.533+225.69=226.2→226=0xE2
        // g: 0x22*0.0314+228*0.9686 = 1.066+220.84=221.9→222=0xDE
        // b: 0x33*0.0314+239*0.9686 = 1.60+231.49=233.1→233=0xE9
        assertEquals(0xFFE2DEE9L, slotFor(0x08))
        // α=0xFF → over 输出等于不透明直取 rgb
        assertEquals(0xFF112233L, slotFor(0xFF))
    }

    @Test
    fun `文字族 α 规则 - 主文字低 α 抬 opaque-次文字 minA 0x60`() {
        val cfg = TestZipBuilder.configTxt(
            "back_color" to "#000000",
            "skin_floor_color" to "#e9e4ef",
            "skin_text_main_color" to "#205b3e77",   // α=0x20 <0x40 → opaque
            "skin_text_sub_color" to "#405b3e77",    // α=0x40 → minA(0x60)→0x60
            "skin_highlight_color" to "#c498e0",
        )
        val d = parseOk(writeOuter(TestZipBuilder.qqPack(cfg)))
        assertEquals(Color(0xFF5B3E77), d.colors.pxText)
        assertEquals(Color(0x605B3E77), d.colors.pxTextDim)
    }

    // ── 缺键矩阵（代表性链路） ──

    @Test
    fun `缺键 - floor 缺席走 listitem-at-pxBg 染层`() {
        val cfg = TestZipBuilder.configTxt(
            "back_color" to "#000000",
            "skin_common_listitem_bg_color" to "#805b3e77",  // α=0x80 over 黑底
            "skin_highlight_color" to "#c498e0",
        )
        val d = parseOk(writeOuter(TestZipBuilder.qqPack(cfg)))
        // over(#805B3E77, #FF000000)：a=0.502 → r=0.5*91=45.7→46=0x2E g=31 b=60(0x3C)→rgb=#2E1F3C
        assertEquals(Color(0xFF2E1F3C), d.colors.pxSurface)
    }

    @Test
    fun `缺键 - floor 与 back 皆缺席 lightskin 兜底 pxBg`() {
        val cfg = TestZipBuilder.configTxt(
            "lightskin" to "#102030",
            "skin_highlight_color" to "#c498e0",
        )
        val d = parseOk(writeOuter(TestZipBuilder.qqPack(cfg)))
        assertEquals(Color(0xFF102030), d.colors.pxBg)
        assertTrue(d.isDark)
    }

    @Test
    fun `缺键 - 全暗包双轴同暗退化为单轴（S8-8）`() {
        val cfg = TestZipBuilder.configTxt(
            "back_color" to "#000000",
            "skin_floor_color" to "#101010",          // 面板亦暗 → panelIsDark=true
            "skin_highlight_color" to "#c498e0",
        )
        val d = parseOk(writeOuter(TestZipBuilder.qqPack(cfg)))
        assertTrue(d.isDark); assertTrue(d.panelIsDark)
        assertEquals(Color(0xFFFF5D5D), d.colors.pxError)   // 暗系 builtin
    }

    // ── visual-v3 §1 终表链修正 ──

    @Test
    fun `pxBg 链 v3 - floor 优先 back 哨兵越过-无 floor back 兜底-全缺黑`() {
        // §6-1 三态：floor+back(#000000 哨兵) 同供 → floor 胜、isDark 自愈
        var cfg = TestZipBuilder.configTxt(
            "back_color" to "#000000",
            "skin_floor_color" to "#e9e4ef",
            "skin_highlight_color" to "#c498e0",
        )
        var d = parseOk(writeOuter(TestZipBuilder.qqPack(cfg), "a.zip"))
        assertEquals(Color(0xFFE9E4EF), d.colors.pxBg)
        assertTrue(!d.isDark)

        // floor 缺席 → back_color 兜底
        cfg = TestZipBuilder.configTxt(
            "back_color" to "#102030",
            "skin_highlight_color" to "#c498e0",
        )
        d = parseOk(writeOuter(TestZipBuilder.qqPack(cfg), "b.zip"))
        assertEquals(Color(0xFF102030), d.colors.pxBg)
        assertTrue(d.isDark)

        // floor/back/lightskin 全缺（floor α=0 判缺）→ #FF000000
        cfg = TestZipBuilder.configTxt(
            "skin_floor_color" to "#00000000",
            "skin_highlight_color" to "#c498e0",
        )
        d = parseOk(writeOuter(TestZipBuilder.qqPack(cfg), "c.zip"))
        assertEquals(Color(0xFF000000), d.colors.pxBg)
        assertTrue(d.isDark)
    }

    @Test
    fun `floor 半透明防御 v3 - pxBg α 门掉走 back-pxSurface 按 over 叠染`() {
        // §1 评审增补（F2）：半透明 floor（α<0xC0）不配作基板——#08FFFFFF+
        // back=#111111 旧链把 pxBg 直取丢 α 判亮翻转 isDark；新链 pxBg 落
        // back 兜底，pxSurface 槽 floor 无门槛按 over(pxBg) 合成（叠染=面板色）
        var cfg = TestZipBuilder.configTxt(
            "back_color" to "#111111",
            "skin_floor_color" to "#08FFFFFF",
            "skin_highlight_color" to "#c498e0",
        )
        var d = parseOk(writeOuter(TestZipBuilder.qqPack(cfg), "a.zip"))
        assertEquals(Color(0xFF111111), d.colors.pxBg)          // floor 被 α 门掉 → back 兜底
        assertTrue(d.isDark)
        // over(#08FFFFFF, #FF111111)：a=8/255；逐道 255·8/255+0x11·247/255≈8+16.47=24.47→0x18
        assertEquals(Color(0xFF181818), d.colors.pxSurface)     // 叠染合成（非 opaque 白）
        assertTrue(d.panelIsDark)

        // 门槛边界：α=0xC0 恰达线 → pxBg 取 floor（opaque 化）；pxSurface 槽
        // floor α<0xFF 走 over(it, pxBg)——fg/bg 同 rgb（pxBg 即该 floor opaque
        // 化），合成回 floor 本色
        cfg = TestZipBuilder.configTxt(
            "back_color" to "#111111",
            "skin_floor_color" to "#C0223344",
            "skin_highlight_color" to "#c498e0",
        )
        d = parseOk(writeOuter(TestZipBuilder.qqPack(cfg), "b.zip"))
        assertEquals(Color(0xFF223344), d.colors.pxBg)
        assertEquals(Color(0xFF223344), d.colors.pxSurface)     // over(#C0223344, #FF223344)=自身
        assertTrue(d.isDark)
    }

    @Test
    fun `pxSurfaceHi 链 v3 - search_content 优先-缺则 list_header-再缺 shade`() {
        // §6-2：双供 → search_content 胜（6048 走查值 #D8D0E0）
        var cfg = TestZipBuilder.configTxt(
            "skin_floor_color" to "#e9e4ef",
            "skin_search_content_color" to "#1f5b3e77",
            "skin_list_header_bg_color" to "#26000000",
            "skin_highlight_color" to "#c498e0",
        )
        var d = parseOk(writeOuter(TestZipBuilder.qqPack(cfg), "a.zip"))
        assertEquals(Color(0xFFD8D0E0), d.colors.pxSurfaceHi)

        // search 缺席 → list_header 叠 surface（v2 旧链的 6048 值 #C6C2CB 即此支）
        cfg = TestZipBuilder.configTxt(
            "skin_floor_color" to "#e9e4ef",
            "skin_list_header_bg_color" to "#26000000",
            "skin_highlight_color" to "#c498e0",
        )
        d = parseOk(writeOuter(TestZipBuilder.qqPack(cfg), "b.zip"))
        assertEquals(Color(0xFFC6C2CB), d.colors.pxSurfaceHi)

        // 双缺 → shade(pxSurface, 0.08) 派生（α 边界矩阵用例已钉 #D6D2DC）
        cfg = TestZipBuilder.configTxt(
            "skin_floor_color" to "#e9e4ef",
            "skin_highlight_color" to "#c498e0",
        )
        d = parseOk(writeOuter(TestZipBuilder.qqPack(cfg), "c.zip"))
        assertEquals(Color(0xFFD6D2DC), d.colors.pxSurfaceHi)
    }

    @Test
    fun `pxInfo 对比度闸 v3 - 白字浅面败闸-highlight 过闸取用-再败落 mix`() {
        // §6-3：白 progress + 浅 floor + 浅 highlight（vs 浅面亦败闸）
        // → mix(pxPrimary, pxText, .5) = #A092B4（非白非 primary 本值）
        var cfg = TestZipBuilder.configTxt(
            "skin_floor_color" to "#e9e4ef",
            "skin_progress_left_color" to "#ffffff",
            "skin_highlight_color" to "#e5e5f0",
            "skin_text_main_color" to "#5b3e77",
        )
        var d = parseOk(writeOuter(TestZipBuilder.qqPack(cfg), "a.zip"))
        assertEquals(Color(0xFFA092B4), d.colors.pxInfo)
        assertTrue(d.colors.pxInfo != Color(0xFFFFFFFF))
        assertTrue(d.colors.pxInfo != d.colors.pxPrimary)

        // 白 progress 败闸但 highlight 达标（6048 实录：#C498E0 vs #E9E4EF ≈1.88）
        cfg = TestZipBuilder.configTxt(
            "skin_floor_color" to "#e9e4ef",
            "skin_progress_left_color" to "#ffffff",
            "skin_highlight_color" to "#c498e0",
            "skin_text_main_color" to "#5b3e77",
        )
        d = parseOk(writeOuter(TestZipBuilder.qqPack(cfg), "b.zip"))
        assertEquals(Color(0xFFC498E0), d.colors.pxInfo)

        // progress 本色即达标（#AA33CC ≈4.0）→ 闸不触发原值保留
        cfg = TestZipBuilder.configTxt(
            "skin_floor_color" to "#e9e4ef",
            "skin_progress_left_color" to "#aa33cc",
            "skin_highlight_color" to "#c498e0",
        )
        d = parseOk(writeOuter(TestZipBuilder.qqPack(cfg), "c.zip"))
        assertEquals(Color(0xFFAA33CC), d.colors.pxInfo)
    }

    @Test
    fun `pxBorder 对比度地板 v4 - 5α divider 败闸取 mix-达标 divider 保链值`() {
        // §1（v4 #12）：skin_divider_color=#0D5B3E77（5%α）over pxSurface 后
        // ≈面板本色（对比 ~1.06<1.15）→ 未选 Radio/关态 Switch/卡边隐形；
        // 败闸 pxBorder 改取 mix(pxText, pxSurface, 0.35)=#8D78A1
        var cfg = TestZipBuilder.configTxt(
            "skin_floor_color" to "#e9e4ef",
            "skin_divider_color" to "#0D5B3E77",
            "skin_highlight_color" to "#c498e0",
            "skin_text_main_color" to "#5b3e77",
        )
        var d = parseOk(writeOuter(TestZipBuilder.qqPack(cfg), "a.zip"))
        assertEquals(Color(0xFF8D78A1), d.colors.pxBorder)      // 地板产出
        assertTrue(d.colors.pxBorder != Color(0xFFE2DCE9))      // 闸触发证据：非直出链值
        assertTrue(contrastOf(d.colors.pxBorder, d.colors.pxSurface) >= 1.15)

        // divider 达标（α=0x80 over 后对比 ~2.3≥1.15）→ 闸不触发保链直出值
        cfg = TestZipBuilder.configTxt(
            "skin_floor_color" to "#e9e4ef",
            "skin_divider_color" to "#805B3E77",
            "skin_highlight_color" to "#c498e0",
        )
        d = parseOk(writeOuter(TestZipBuilder.qqPack(cfg), "b.zip"))
        // over(#805B3E77, #E9E4EF)：a=128/255≈0.502
        // r:91*.502+233*.498=161.7→0xA2  g:62*.502+228*.498=144.7→0x91
        // b:119*.502+239*.498=178.8→0xB3
        assertEquals(Color(0xFFA291B3), d.colors.pxBorder)
        assertTrue(contrastOf(d.colors.pxBorder, d.colors.pxSurface) >= 1.15)
    }

    // ── 装饰白名单 v2（decor-v2 §3 终表） ──

    /** 全键夹具源件（v4 满配 17 键 + 各链落选件 + 非白名单件） */
    private fun fullDecorEntries(): Map<String, ByteString> = mapOf(
        "res/drawable-xhdpi/main_bg.png" to "MAIN".encodeUtf8(),
        "res/drawable-xhdpi/player_theme_bg.jpg" to "PLAYER".encodeUtf8(),
        "res/drawable-xhdpi/navigation_bg.9.png" to "NAV9".encodeUtf8(),
        "res/drawable-xhdpi/skin_minibar_bg.9.png" to "MINIBAR9".encodeUtf8(),
        "res/drawable/skin_common_tab_img.png" to "COMMONTAB".encodeUtf8(),
        "res/drawable-xhdpi/skin_mini_player_bg.9.png" to "MINI9".encodeUtf8(),
        "res/drawable-xhdpi/minibar_bg.9.png" to "FLATBAR9".encodeUtf8(),
        "res/drawable-hdpi/minibar_album_default.png" to "ALBUM".encodeUtf8(),
        // v4 §1 新槽源件：pendant 直取；play/seek/cover 双供钉链序落选；
        // pause/next 单供；prev 双供（pre 胜 prev_normal）。
        // player_albumcover_default 原系 mini_cover 链落选件，v4 起同时是
        // player_cover_default 链首胜出件（同件双键各发一份，emitted 去重）
        "res/drawable-xhdpi/player_albumcover_default.png" to "COVER".encodeUtf8(),
        "res/drawable-xhdpi/player_albumcover_bg.png" to "COVERBG".encodeUtf8(),
        "res/drawable-xhdpi/skin_mini_player_pendant.png" to "PENDANT".encodeUtf8(),
        "res/drawable-xhdpi/player_btn_play.png" to "PLAY".encodeUtf8(),
        "res/drawable-xhdpi/player_btn_play_normal.png" to "PLAY-N".encodeUtf8(),
        "res/drawable-xhdpi/player_btn_pause_normal.png" to "PAUSE-N".encodeUtf8(),
        "res/drawable-xhdpi/player_btn_pre.png" to "PRE".encodeUtf8(),
        "res/drawable-xhdpi/player_btn_prev_normal.png" to "PREV-N".encodeUtf8(),
        "res/drawable-xhdpi/player_btn_next.png" to "NEXT".encodeUtf8(),
        "res/drawable-xhdpi/player_seekbar_playback_thumb.png" to "THUMB".encodeUtf8(),
        "res/drawable-xhdpi/player_seekbar_thumb.png" to "THUMB-FB".encodeUtf8(),
        // tab_library 链全供（mine→home→5→1）：mine 胜，余为链落选件
        "res/drawable-xhdpi/skin_tab_mine_normal.png" to "MINE-N".encodeUtf8(),
        "res/drawable-xhdpi/skin_tab_mine_selected.png" to "MINE-S".encodeUtf8(),
        "res/drawable-xhdpi/skin_tab_home_normal.png" to "HOME-N".encodeUtf8(),
        "res/drawable-xhdpi/skin_tab_home_selected.png" to "HOME-S".encodeUtf8(),
        "res/drawable-xhdpi/skin_tab_5_normal.png" to "T5-N".encodeUtf8(),
        "res/drawable-xhdpi/skin_tab_5_selected.png" to "T5-S".encodeUtf8(),
        "res/drawable-xhdpi/skin_tab_1_normal.png" to "T1-N".encodeUtf8(),
        "res/drawable-xhdpi/skin_tab_1_selected.png" to "T1-S".encodeUtf8(),
        // tab_archive 链全供（2→3→4→putoo→live→radio→video）：tab_2 胜
        "res/drawable-xhdpi/skin_tab_2_normal.png" to "T2-N".encodeUtf8(),
        "res/drawable-xhdpi/skin_tab_2_selected.png" to "T2-S".encodeUtf8(),
        "res/drawable-xhdpi/skin_tab_3_normal.png" to "T3-N".encodeUtf8(),
        "res/drawable-xhdpi/skin_tab_3_selected.png" to "T3-S".encodeUtf8(),
        "res/drawable-xhdpi/skin_tab_4_normal.png" to "T4-N".encodeUtf8(),
        "res/drawable-xhdpi/skin_tab_4_selected.png" to "T4-S".encodeUtf8(),
        "res/drawable-xhdpi/skin_tab_putoo_normal.png" to "PUTOO-N".encodeUtf8(),
        "res/drawable-xhdpi/skin_tab_putoo_selected.png" to "PUTOO-S".encodeUtf8(),
        "res/drawable-xhdpi/skin_tab_live_normal.png" to "LIVE-N".encodeUtf8(),
        "res/drawable-xhdpi/skin_tab_live_selected.png" to "LIVE-S".encodeUtf8(),
        "res/drawable-xhdpi/skin_tab_radio_normal.png" to "RADIO-N".encodeUtf8(),
        "res/drawable-xhdpi/skin_tab_radio_selected.png" to "RADIO-S".encodeUtf8(),
        "res/drawable-xhdpi/skin_tab_video_normal.png" to "VIDEO-N".encodeUtf8(),
        "res/drawable-xhdpi/skin_tab_video_selected.png" to "VIDEO-S".encodeUtf8(),
        // 非白名单件（E8：扁平小图标不入链；pag/mp4 恒 skipped）
        "res/drawable-xhdpi/skin_tab_2_click.pag" to "PAG".encodeUtf8(),
        "res/drawable-xhdpi/main_bg_video.mp4" to "MP4".encodeUtf8(),
        "res/drawable-xhdpi/my_music_downloaded.png" to "DOWNLOADED".encodeUtf8(),
    )

    @Test
    fun `decor v2 全键夹具 - 17 键齐发-链首命中-落选件全记账`() {
        val d = parseOk(writeOuter(TestZipBuilder.qqPack(config6048(), fullDecorEntries())))

        // 17 键齐备（v4 §1 满配：单件 13 + 成对 4——player_theme_bg 与
        // player_albumcover_default 各同件双键），逐键核源
        assertEquals(
            setOf(
                "main_bg", "player_theme_bg", "lyrics_bg", "nav_bg", "mini_player_bg",
                "mini_cover", "mini_pendant",
                "player_play", "player_pause", "player_prev", "player_next",
                "seek_thumb", "player_cover_default",
                "tab_library_normal", "tab_library_selected",
                "tab_archive_normal", "tab_archive_selected",
            ),
            d.decor.keys,
        )
        assertEquals("MAIN", d.decor.getValue("main_bg").bytes.utf8())
        assertEquals("PLAYER", d.decor.getValue("player_theme_bg").bytes.utf8())
        assertEquals("PLAYER", d.decor.getValue("lyrics_bg").bytes.utf8())
        assertEquals("MINIBAR9", d.decor.getValue("nav_bg").bytes.utf8())   // v3 §2 链序：minibar 蕾丝带优先
        assertEquals("MINI9", d.decor.getValue("mini_player_bg").bytes.utf8())
        assertEquals("ALBUM", d.decor.getValue("mini_cover").bytes.utf8())
        assertEquals("PENDANT", d.decor.getValue("mini_pendant").bytes.utf8())
        // v4 §1 新槽核源：链首命中件逐键钉
        assertEquals("PLAY", d.decor.getValue("player_play").bytes.utf8())       // 裸名胜 _normal
        assertEquals("PAUSE-N", d.decor.getValue("player_pause").bytes.utf8())   // 仅 _normal 供
        assertEquals("PRE", d.decor.getValue("player_prev").bytes.utf8())        // pre 胜 prev_normal
        assertEquals("NEXT", d.decor.getValue("player_next").bytes.utf8())
        assertEquals("THUMB", d.decor.getValue("seek_thumb").bytes.utf8())       // playback 胜 thumb
        assertEquals("COVER", d.decor.getValue("player_cover_default").bytes.utf8())
        assertEquals("MINE-N", d.decor.getValue("tab_library_normal").bytes.utf8())
        assertEquals("MINE-S", d.decor.getValue("tab_library_selected").bytes.utf8())
        assertEquals("T2-N", d.decor.getValue("tab_archive_normal").bytes.utf8())
        assertEquals("T2-S", d.decor.getValue("tab_archive_selected").bytes.utf8())

        // 落选件全记账：链落选 stem + 非白名单件；胜出件不在列。
        //（player_albumcover_default v4 起升 player_cover_default 胜出件，不再入列）
        val skipped = d.skippedAssets.toSet()
        for (loser in listOf(
            "res/drawable-xhdpi/navigation_bg.9.png",
            "res/drawable/skin_common_tab_img.png",
            "res/drawable-xhdpi/minibar_bg.9.png",
            "res/drawable-xhdpi/player_albumcover_bg.png",
            "res/drawable-xhdpi/player_btn_play_normal.png",
            "res/drawable-xhdpi/player_btn_prev_normal.png",
            "res/drawable-xhdpi/player_seekbar_thumb.png",
            "res/drawable-xhdpi/skin_tab_home_normal.png",
            "res/drawable-xhdpi/skin_tab_home_selected.png",
            "res/drawable-xhdpi/skin_tab_5_normal.png",
            "res/drawable-xhdpi/skin_tab_5_selected.png",
            "res/drawable-xhdpi/skin_tab_1_normal.png",
            "res/drawable-xhdpi/skin_tab_1_selected.png",
            "res/drawable-xhdpi/skin_tab_3_normal.png",
            "res/drawable-xhdpi/skin_tab_3_selected.png",
            "res/drawable-xhdpi/skin_tab_4_normal.png",
            "res/drawable-xhdpi/skin_tab_4_selected.png",
            "res/drawable-xhdpi/skin_tab_putoo_normal.png",
            "res/drawable-xhdpi/skin_tab_putoo_selected.png",
            "res/drawable-xhdpi/skin_tab_live_normal.png",
            "res/drawable-xhdpi/skin_tab_live_selected.png",
            "res/drawable-xhdpi/skin_tab_radio_normal.png",
            "res/drawable-xhdpi/skin_tab_radio_selected.png",
            "res/drawable-xhdpi/skin_tab_video_normal.png",
            "res/drawable-xhdpi/skin_tab_video_selected.png",
            "res/drawable-xhdpi/skin_tab_2_click.pag",
            "res/drawable-xhdpi/main_bg_video.mp4",
            "res/drawable-xhdpi/my_music_downloaded.png",
        )) {
            assertTrue(loser in skipped, "missing skipped: $loser")
        }
        assertTrue(skipped.none { it.contains("skin_tab_mine") || it.contains("skin_tab_2_") && it.endsWith(".png") })
        assertTrue(skipped.none { it.contains("skin_minibar_bg") })       // nav_bg 胜出件不记账
    }

    @Test
    fun `nav_bg 链序 v3 - skin_minibar_bg 蕾丝带优先-缺则 navigation_bg`() {
        // §6-4：三件齐备 → skin_minibar_bg 胜（§2 #7：QQ 原生迷你条+底栏整带）
        var inner = mapOf(
            "res/drawable-xhdpi/skin_minibar_bg.9.png" to "MINIBAR9".encodeUtf8(),
            "res/drawable-xhdpi/navigation_bg.9.png" to "NAV9".encodeUtf8(),
            "res/drawable/skin_common_tab_img.png" to "COMMONTAB".encodeUtf8(),
        )
        var d = parseOk(writeOuter(TestZipBuilder.qqPack(config6048(), inner), "a.zip"))
        assertEquals("MINIBAR9", d.decor.getValue("nav_bg").bytes.utf8())
        assertEquals("nav_bg.9.png", d.decor.getValue("nav_bg").fileName)
        assertTrue("res/drawable-xhdpi/navigation_bg.9.png" in d.skippedAssets)
        assertTrue("res/drawable/skin_common_tab_img.png" in d.skippedAssets)

        // 无 minibar → navigation_bg 兜底胜出（common_tab_img 仍落选）
        inner = mapOf(
            "res/drawable-xhdpi/navigation_bg.9.png" to "NAV9".encodeUtf8(),
            "res/drawable/skin_common_tab_img.png" to "COMMONTAB".encodeUtf8(),
        )
        d = parseOk(writeOuter(TestZipBuilder.qqPack(config6048(), inner), "b.zip"))
        assertEquals("NAV9", d.decor.getValue("nav_bg").bytes.utf8())
        assertTrue("res/drawable/skin_common_tab_img.png" in d.skippedAssets)
    }

    @Test
    fun `decor v3 新槽 - lyrics_bg 链尾兜底 mini_pendant 抽取与落盘名`() {
        // §6-5：lyric_bg 链首命中（6048 实有 player_theme_lyric_bg.jpg）；
        // pendant 直取（6190 实有 skin_mini_player_pendant.png）
        var inner = mapOf(
            "res/drawable-xhdpi/player_theme_lyric_bg.jpg" to "LYRIC".encodeUtf8(),
            "res/drawable-xhdpi/player_theme_bg.jpg" to "PLAYER".encodeUtf8(),
            "res/drawable-xhdpi/skin_mini_player_pendant.png" to "PENDANT".encodeUtf8(),
        )
        var d = parseOk(writeOuter(TestZipBuilder.qqPack(config6048(), inner), "a.zip"))
        assertEquals("LYRIC", d.decor.getValue("lyrics_bg").bytes.utf8())
        assertEquals("lyrics_bg.jpg", d.decor.getValue("lyrics_bg").fileName)
        assertEquals("PLAYER", d.decor.getValue("player_theme_bg").bytes.utf8())
        assertEquals("PENDANT", d.decor.getValue("mini_pendant").bytes.utf8())
        assertEquals("mini_pendant.png", d.decor.getValue("mini_pendant").fileName)

        // lyric_bg 缺席 → player_theme_bg 兜底（同件双槽各发一份，skipped 不重复计）
        inner = mapOf(
            "res/drawable-xhdpi/player_theme_bg.jpg" to "PLAYER".encodeUtf8(),
        )
        d = parseOk(writeOuter(TestZipBuilder.qqPack(config6048(), inner), "b.zip"))
        assertEquals("PLAYER", d.decor.getValue("lyrics_bg").bytes.utf8())
        assertEquals("PLAYER", d.decor.getValue("player_theme_bg").bytes.utf8())
        assertTrue("mini_pendant" !in d.decor)
        assertTrue(d.skippedAssets.none { it.contains("player_theme_bg") })
    }

    @Test
    fun `decor v4 新槽 - 六件链序命中-密度择优-9 拒收与落选记账`() {
        // §1（v4 #10）：play 仅 _normal 供 → 链尾命中（6048 实录形态）；
        // pause 双供裸名胜；prev 四链 pre_normal 胜 prev/prev_normal
        //（pre 的 .9 拒收不索引）；next 双密度 xxhdpi 胜；
        // seek playback 胜 thumb；cover default 胜 bg
        var inner = mapOf(
            "res/drawable-xxhdpi/player_btn_play_normal.png" to "PLAY-N".encodeUtf8(),
            "res/drawable-xhdpi/player_btn_pause.png" to "PAUSE".encodeUtf8(),
            "res/drawable-xhdpi/player_btn_pause_normal.png" to "PAUSE-N".encodeUtf8(),
            "res/drawable-xhdpi/player_btn_pre.9.png" to "PRE9".encodeUtf8(),
            "res/drawable-xhdpi/player_btn_pre_normal.png" to "PRE-N".encodeUtf8(),
            "res/drawable-xhdpi/player_btn_prev.png" to "PREV".encodeUtf8(),
            "res/drawable-xhdpi/player_btn_prev_normal.png" to "PREV-N".encodeUtf8(),
            "res/drawable-xhdpi/player_btn_next.png" to "NEXT-LO".encodeUtf8(),
            "res/drawable-xxhdpi/player_btn_next.png" to "NEXT-HI".encodeUtf8(),
            "res/drawable-xhdpi/player_seekbar_playback_thumb.png" to "THUMB".encodeUtf8(),
            "res/drawable-xhdpi/player_seekbar_thumb.png" to "THUMB-FB".encodeUtf8(),
            "res/drawable-xhdpi/player_albumcover_default.png" to "COVER".encodeUtf8(),
            "res/drawable-xhdpi/player_albumcover_bg.png" to "COVERBG".encodeUtf8(),
        )
        var d = parseOk(writeOuter(TestZipBuilder.qqPack(config6048(), inner), "a.zip"))
        assertEquals("PLAY-N", d.decor.getValue("player_play").bytes.utf8())
        assertEquals("player_play.png", d.decor.getValue("player_play").fileName)
        assertEquals("PAUSE", d.decor.getValue("player_pause").bytes.utf8())
        assertEquals("PRE-N", d.decor.getValue("player_prev").bytes.utf8())
        assertEquals("NEXT-HI", d.decor.getValue("player_next").bytes.utf8())  // 密度择优
        assertEquals("THUMB", d.decor.getValue("seek_thumb").bytes.utf8())
        assertEquals("COVER", d.decor.getValue("player_cover_default").bytes.utf8())
        assertEquals(
            "player_cover_default.png",
            d.decor.getValue("player_cover_default").fileName,
        )
        // mini_cover 链尾共享钉：minibar_album_default 缺席 → 同件再以
        // mini_cover 键发一份（与 player_cover_default 双键共存不互斥）
        assertEquals("COVER", d.decor.getValue("mini_cover").bytes.utf8())
        for (loser in listOf(
            "res/drawable-xhdpi/player_btn_pre.9.png",               // 直出槽 .9 拒收
            "res/drawable-xhdpi/player_btn_pause_normal.png",
            "res/drawable-xhdpi/player_btn_prev.png",
            "res/drawable-xhdpi/player_btn_prev_normal.png",
            "res/drawable-xhdpi/player_btn_next.png",                // 密度落选
            "res/drawable-xhdpi/player_seekbar_thumb.png",
            "res/drawable-xhdpi/player_albumcover_bg.png",
        )) {
            assertTrue(loser in d.skippedAssets, "missing skipped: $loser")
        }

        // 深段兜底：prev 缺 pre 系 → prev 胜 prev_normal；seek/cover 链尾命中
        inner = mapOf(
            "res/drawable-xhdpi/player_btn_prev.png" to "PREV".encodeUtf8(),
            "res/drawable-xhdpi/player_btn_prev_normal.png" to "PREV-N".encodeUtf8(),
            "res/drawable-xhdpi/player_seekbar_thumb.png" to "THUMB-FB".encodeUtf8(),
            "res/drawable-xhdpi/player_albumcover_bg.png" to "COVERBG".encodeUtf8(),
        )
        d = parseOk(writeOuter(TestZipBuilder.qqPack(config6048(), inner), "b.zip"))
        assertEquals("PREV", d.decor.getValue("player_prev").bytes.utf8())
        assertEquals("THUMB-FB", d.decor.getValue("seek_thumb").bytes.utf8())
        assertEquals("COVERBG", d.decor.getValue("player_cover_default").bytes.utf8())
        assertTrue("res/drawable-xhdpi/player_btn_prev_normal.png" in d.skippedAssets)

        // prev 最深链尾：仅 prev_normal 供 → player_prev 仍发
        inner = mapOf(
            "res/drawable-xhdpi/player_btn_prev_normal.png" to "PREV-N".encodeUtf8(),
        )
        d = parseOk(writeOuter(TestZipBuilder.qqPack(config6048(), inner), "c.zip"))
        assertEquals("PREV-N", d.decor.getValue("player_prev").bytes.utf8())
    }

    @Test
    fun `decor v2 链择优 - library 缺 mine 落 home-再缺落 tab_1-archive 缺 2 落 3`() {
        // 缺 mine → home 胜出
        var inner = mapOf(
            "res/drawable-xhdpi/skin_tab_home_normal.png" to "HOME-N".encodeUtf8(),
            "res/drawable-xhdpi/skin_tab_home_selected.png" to "HOME-S".encodeUtf8(),
            "res/drawable-xhdpi/skin_tab_5_normal.png" to "T5-N".encodeUtf8(),
            "res/drawable-xhdpi/skin_tab_5_selected.png" to "T5-S".encodeUtf8(),
            "res/drawable-xhdpi/skin_tab_3_normal.png" to "T3-N".encodeUtf8(),
            "res/drawable-xhdpi/skin_tab_3_selected.png" to "T3-S".encodeUtf8(),
        )
        var d = parseOk(writeOuter(TestZipBuilder.qqPack(config6048(), inner), "a.zip"))
        assertEquals("HOME-N", d.decor.getValue("tab_library_normal").bytes.utf8())
        assertEquals("T3-N", d.decor.getValue("tab_archive_normal").bytes.utf8())
        assertTrue("res/drawable-xhdpi/skin_tab_5_normal.png" in d.skippedAssets)

        // 缺 mine/home/5 → tab_1 兜底胜出
        inner = mapOf(
            "res/drawable-xhdpi/skin_tab_1_normal.png" to "T1-N".encodeUtf8(),
            "res/drawable-xhdpi/skin_tab_1_selected.png" to "T1-S".encodeUtf8(),
        )
        d = parseOk(writeOuter(TestZipBuilder.qqPack(config6048(), inner), "b.zip"))
        assertEquals("T1-N", d.decor.getValue("tab_library_normal").bytes.utf8())
        assertEquals("T1-S", d.decor.getValue("tab_library_selected").bytes.utf8())
        assertTrue("tab_archive_normal" !in d.decor)
    }

    @Test
    fun `decor v2 成对门控 - 孤件不发出-槽位续探下一 stem`() {
        // mine 仅 normal 孤件 → mine 不入成品；home 双态齐 → tab_library 落 home
        var inner = mapOf(
            "res/drawable-xhdpi/skin_tab_mine_normal.png" to "MINE-N".encodeUtf8(),
            "res/drawable-xhdpi/skin_tab_home_normal.png" to "HOME-N".encodeUtf8(),
            "res/drawable-xhdpi/skin_tab_home_selected.png" to "HOME-S".encodeUtf8(),
        )
        var d = parseOk(writeOuter(TestZipBuilder.qqPack(config6048(), inner), "a.zip"))
        assertEquals("HOME-N", d.decor.getValue("tab_library_normal").bytes.utf8())
        assertEquals("HOME-S", d.decor.getValue("tab_library_selected").bytes.utf8())
        assertTrue("res/drawable-xhdpi/skin_tab_mine_normal.png" in d.skippedAssets)

        // 全链仅孤件 → 槽位整对不发，两键皆无
        inner = mapOf(
            "res/drawable-xhdpi/skin_tab_mine_normal.png" to "MINE-N".encodeUtf8(),
            "res/drawable-xhdpi/skin_tab_home_selected.png" to "HOME-S".encodeUtf8(),
            "res/drawable-xhdpi/skin_tab_2_selected.png" to "T2-S".encodeUtf8(),
        )
        d = parseOk(writeOuter(TestZipBuilder.qqPack(config6048(), inner), "b.zip"))
        assertTrue("tab_library_normal" !in d.decor)
        assertTrue("tab_library_selected" !in d.decor)
        assertTrue("tab_archive_normal" !in d.decor)
        assertTrue("tab_archive_selected" !in d.decor)
        assertTrue("res/drawable-xhdpi/skin_tab_mine_normal.png" in d.skippedAssets)
        assertTrue("res/drawable-xhdpi/skin_tab_home_selected.png" in d.skippedAssets)
        assertTrue("res/drawable-xhdpi/skin_tab_2_selected.png" in d.skippedAssets)
    }

    @Test
    fun `decor v2 密度择优 - 成对双态各自独立取最高密度`() {
        val inner = mapOf(
            "res/drawable-hdpi/skin_tab_2_normal.png" to "T2-N-LO".encodeUtf8(),
            "res/drawable-xhdpi/skin_tab_2_normal.png" to "T2-N-HI".encodeUtf8(),
            "res/drawable/skin_tab_2_selected.png" to "T2-S-LO".encodeUtf8(),
            "res/drawable-xxhdpi/skin_tab_2_selected.png" to "T2-S-HI".encodeUtf8(),
        )
        val d = parseOk(writeOuter(TestZipBuilder.qqPack(config6048(), inner)))
        assertEquals("T2-N-HI", d.decor.getValue("tab_archive_normal").bytes.utf8())
        assertEquals("T2-S-HI", d.decor.getValue("tab_archive_selected").bytes.utf8())
        assertTrue("res/drawable-hdpi/skin_tab_2_normal.png" in d.skippedAssets)
        assertTrue("res/drawable/skin_tab_2_selected.png" in d.skippedAssets)
    }

    @Test
    fun `decor v2 -9-png 收取与落盘名 - 裁边槽收-未列名件仍 skipped`() {
        val inner = mapOf(
            "res/drawable-xhdpi/navigation_bg.9.png" to "NAV9".encodeUtf8(),
            "res/drawable-xhdpi/skin_mini_player_bg.9.png" to "MINI9".encodeUtf8(),
            "res/drawable-xhdpi/foo.9.png" to "FOO9".encodeUtf8(),       // 未列名 .9.png
            // 成对槽 .9 不收（L1）——mine 双态给平 png 才入成品
            "res/drawable-xhdpi/skin_tab_mine_normal.png" to "MINE-N".encodeUtf8(),
            "res/drawable-xhdpi/skin_tab_mine_selected.png" to "MINE-S".encodeUtf8(),
        )
        val d = parseOk(writeOuter(TestZipBuilder.qqPack(config6048(), inner)))
        // 键名↔文件名规范化双向钉死（§4.1：`.9.png` 双后缀保留）
        assertEquals("nav_bg.9.png", d.decor.getValue("nav_bg").fileName)
        assertEquals("mini_player_bg.9.png", d.decor.getValue("mini_player_bg").fileName)
        assertEquals("tab_library_normal.png", d.decor.getValue("tab_library_normal").fileName)
        assertEquals("MINE-N", d.decor.getValue("tab_library_normal").bytes.utf8())
        assertTrue("res/drawable-xhdpi/foo.9.png" in d.skippedAssets)
    }

    @Test
    fun `decor v2 -9-png 槽位准入 - 非裁边槽拒收-成对槽混配续探`() {
        // 直出槽 .9 拒收（评审 L1：AsyncImage/paint 无裁边，raw .9 引导环会上屏）；
        // 裁边槽 nav_bg 照收作对照
        var inner = mapOf(
            "res/drawable-xhdpi/main_bg.9.png" to "BG9".encodeUtf8(),
            "res/drawable-xhdpi/minibar_album_default.9.png" to "ALBUM9".encodeUtf8(),
            "res/drawable-xhdpi/navigation_bg.9.png" to "NAV9".encodeUtf8(),
        )
        var d = parseOk(writeOuter(TestZipBuilder.qqPack(config6048(), inner), "a.zip"))
        assertEquals("NAV9", d.decor.getValue("nav_bg").bytes.utf8())
        assertTrue("main_bg" !in d.decor)
        assertTrue("mini_cover" !in d.decor)
        assertTrue("res/drawable-xhdpi/main_bg.9.png" in d.skippedAssets)
        assertTrue("res/drawable-xhdpi/minibar_album_default.9.png" in d.skippedAssets)

        // 成对槽 .9 不收：mine 的 normal 为 .9（拒）+ selected 平 png → stem
        // 不齐续探 → home 胜出；mine 两件按孤件/拒收件同口径记 skipped
        inner = mapOf(
            "res/drawable-xhdpi/skin_tab_mine_normal.9.png" to "MINE-N9".encodeUtf8(),
            "res/drawable-xhdpi/skin_tab_mine_selected.png" to "MINE-S".encodeUtf8(),
            "res/drawable-xhdpi/skin_tab_home_normal.png" to "HOME-N".encodeUtf8(),
            "res/drawable-xhdpi/skin_tab_home_selected.png" to "HOME-S".encodeUtf8(),
        )
        d = parseOk(writeOuter(TestZipBuilder.qqPack(config6048(), inner), "b.zip"))
        assertEquals("HOME-N", d.decor.getValue("tab_library_normal").bytes.utf8())
        assertEquals("HOME-S", d.decor.getValue("tab_library_selected").bytes.utf8())
        assertTrue("res/drawable-xhdpi/skin_tab_mine_normal.9.png" in d.skippedAssets)
        assertTrue("res/drawable-xhdpi/skin_tab_mine_selected.png" in d.skippedAssets)
    }

    @Test
    fun `decor v2 成对原子帽 - 剩 1 额度整槽不发-够 2 额度成对放行`() {
        // 满配 17 键天然够不到 MAX_DECOR_FILES=24（v4 §1 余量设计，帽生产路径
        // 恒不可及）——借测试缝下调帽复现「已发 = 帽-1」边界（评审 M1）。
        // v3：player_theme_bg 兼喂 lyrics_bg 槽 → 单件单元增至 3 个
        val inner = mapOf(
            "res/drawable-xhdpi/main_bg.png" to "MAIN".encodeUtf8(),
            "res/drawable-xhdpi/player_theme_bg.jpg" to "PLAYER".encodeUtf8(),
            "res/drawable-xhdpi/skin_tab_2_normal.png" to "T2-N".encodeUtf8(),
            "res/drawable-xhdpi/skin_tab_2_selected.png" to "T2-S".encodeUtf8(),
        )
        val pack = TestZipBuilder.qqPack(config6048(), inner)
        try {
            // 帽=4：三单件（main/player/lyrics）发后恰剩 1 额度 → 成对槽需 2
            // → 整槽不发（旧码会发 normal 截 selected 造半对）；两件同口径记 skipped
            ThemePackParser.decorEmitCapOverride = 4
            var d = parseOk(writeOuter(pack, "a.zip"))
            assertEquals(3, d.decor.size)
            assertTrue("tab_archive_normal" !in d.decor)
            assertTrue("tab_archive_selected" !in d.decor)
            assertTrue("res/drawable-xhdpi/skin_tab_2_normal.png" in d.skippedAssets)
            assertTrue("res/drawable-xhdpi/skin_tab_2_selected.png" in d.skippedAssets)
            // 帽=5：恰够 2 额度 → 成对原子放行双键齐发
            ThemePackParser.decorEmitCapOverride = 5
            d = parseOk(writeOuter(pack, "b.zip"))
            assertEquals(5, d.decor.size)
            assertEquals("T2-N", d.decor.getValue("tab_archive_normal").bytes.utf8())
            assertEquals("T2-S", d.decor.getValue("tab_archive_selected").bytes.utf8())
        } finally {
            ThemePackParser.decorEmitCapOverride = null
        }
    }

    @Test
    fun `decor v2 archive 链深段 - video 链尾命中-putoo 越过尾部兜底胜出`() {
        // 仅链尾 video 供 → tab_archive 落 video（深段命中证据——评审 L6）
        var inner = mapOf(
            "res/drawable-xhdpi/skin_tab_video_normal.png" to "VIDEO-N".encodeUtf8(),
            "res/drawable-xhdpi/skin_tab_video_selected.png" to "VIDEO-S".encodeUtf8(),
        )
        var d = parseOk(writeOuter(TestZipBuilder.qqPack(config6048(), inner), "a.zip"))
        assertEquals("VIDEO-N", d.decor.getValue("tab_archive_normal").bytes.utf8())
        assertEquals("VIDEO-S", d.decor.getValue("tab_archive_selected").bytes.utf8())

        // 无 tab_{2,3,4}：putoo 先于 live/radio/video 胜出（链序证据）
        inner = mapOf(
            "res/drawable-xhdpi/skin_tab_putoo_normal.png" to "PUTOO-N".encodeUtf8(),
            "res/drawable-xhdpi/skin_tab_putoo_selected.png" to "PUTOO-S".encodeUtf8(),
            "res/drawable-xhdpi/skin_tab_live_normal.png" to "LIVE-N".encodeUtf8(),
            "res/drawable-xhdpi/skin_tab_live_selected.png" to "LIVE-S".encodeUtf8(),
            "res/drawable-xhdpi/skin_tab_video_normal.png" to "VIDEO-N".encodeUtf8(),
            "res/drawable-xhdpi/skin_tab_video_selected.png" to "VIDEO-S".encodeUtf8(),
        )
        d = parseOk(writeOuter(TestZipBuilder.qqPack(config6048(), inner), "b.zip"))
        assertEquals("PUTOO-N", d.decor.getValue("tab_archive_normal").bytes.utf8())
        assertEquals("PUTOO-S", d.decor.getValue("tab_archive_selected").bytes.utf8())
        assertTrue("res/drawable-xhdpi/skin_tab_live_normal.png" in d.skippedAssets)
        assertTrue("res/drawable-xhdpi/skin_tab_video_normal.png" in d.skippedAssets)
    }

    @Test
    fun `decor v2 落盘名规范化 - 源名漂移被吸收-键名稳定`() {
        val inner = mapOf(
            "res/drawable-xhdpi/skin_tab_mine_normal.PNG" to "MINE-N".encodeUtf8(),
            "res/drawable-xhdpi/skin_tab_mine_selected.png" to "MINE-S".encodeUtf8(),
            "res/drawable-xhdpi/minibar_album_default.webp" to "ALBUM".encodeUtf8(),
        )
        val d = parseOk(writeOuter(TestZipBuilder.qqPack(config6048(), inner)))
        // skin_tab_mine_normal.PNG → tab_library_normal.png（扩展名归一小写）
        assertEquals("tab_library_normal.png", d.decor.getValue("tab_library_normal").fileName)
        assertEquals("tab_library_selected.png", d.decor.getValue("tab_library_selected").fileName)
        assertEquals("mini_cover.webp", d.decor.getValue("mini_cover").fileName)
    }

    @Test
    fun `decor v2 容量 - 候选超 24 件帽仍全量记账不崩`() {
        // §9/v4 §1：满配 17 键 < MAX_DECOR_FILES=24（余量抗未来扩槽，发射侧帽
        // 恒不可及）。造 40+ 件白名单相关候选（胜 16 件 + 链落选/孤件 25+）
        // 验证记账口径不漂移。
        val inner = fullDecorEntries() + mapOf(
            "res/drawable-hdpi/skin_tab_mine_normal.png" to "MINE-N-LO".encodeUtf8(),
            "res/drawable-hdpi/skin_tab_mine_selected.png" to "MINE-S-LO".encodeUtf8(),
        )
        val d = parseOk(writeOuter(TestZipBuilder.qqPack(config6048(), inner)))
        assertEquals(17, d.decor.size)                         // 满配 17 键
        assertEquals(17, d.decor.keys.intersect(
            setOf("main_bg", "player_theme_bg", "lyrics_bg", "nav_bg", "mini_player_bg",
                "mini_cover", "mini_pendant",
                "player_play", "player_pause", "player_prev", "player_next",
                "seek_thumb", "player_cover_default",
                "tab_library_normal", "tab_library_selected",
                "tab_archive_normal", "tab_archive_selected")).size)
        // 全部非胜出 drawable 件（候选 - 16 胜出 entry = 密度落选 + 链落选 + 非白名单）入列；
        // player_theme_bg/player_albumcover_default 同件双键 emitted 去重后各仍算 1 件胜出
        val drawableFiles = inner.keys.count { it.startsWith("res/drawable") }
        assertEquals(drawableFiles - 16, d.skippedAssets.size)
        assertTrue(d.skippedAssets.contains("res/drawable-hdpi/skin_tab_mine_normal.png"))
    }

    @Test
    fun `decor - 密度择优与 skippedAssets 记账`() {
        val inner = mapOf(
            "res/drawable/main_bg.png" to "BG-LO".encodeUtf8(),
            "res/drawable-xxhdpi/main_bg.png" to "BG-HI".encodeUtf8(),
            "res/drawable-xhdpi/player_theme_bg.jpg" to "PLAYER".encodeUtf8(),
            "res/drawable-xhdpi/skin_tab_1.pag" to "PAG".encodeUtf8(),
            "res/drawable-xhdpi/main_bg_video.mp4" to "MP4".encodeUtf8(),
            "res/drawable-xhdpi/bg_slice.9.png" to "NINE".encodeUtf8(),
            "res/color/tab.xml" to "<x/>".encodeUtf8(),       // res/color 忽略不记
        )
        val d = parseOk(writeOuter(TestZipBuilder.qqPack(config6048(), inner)))
        assertEquals("BG-HI", d.decor["main_bg"]?.bytes?.utf8())
        assertEquals("PLAYER", d.decor["player_theme_bg"]?.bytes?.utf8())
        // v3：player_theme_bg 同件兼喂 lyrics_bg 槽 → 3 键（emitted 去重仍 2 件胜出）
        assertEquals("PLAYER", d.decor["lyrics_bg"]?.bytes?.utf8())
        assertEquals(3, d.decor.size)
        // drawable 下未选中件全记账；res/color 不记
        assertTrue("res/drawable/main_bg.png" in d.skippedAssets)
        assertTrue("res/drawable-xhdpi/skin_tab_1.pag" in d.skippedAssets)
        assertTrue("res/drawable-xhdpi/main_bg_video.mp4" in d.skippedAssets)
        assertTrue("res/drawable-xhdpi/bg_slice.9.png" in d.skippedAssets)
        assertTrue(d.skippedAssets.none { it.startsWith("res/color") })
    }

    @Test
    fun `decor - 单件超 8MiB 跳过不致命`() {
        val big = ByteString.of(*ByteArray(8 * 1024 * 1024 + 1) { 0x5A })
        val inner = mapOf("res/drawable-xxhdpi/main_bg.png" to big)
        val d = parseOk(writeOuter(TestZipBuilder.qqPack(config6048(), inner)))
        assertTrue(d.decor.isEmpty())
        assertTrue("res/drawable-xxhdpi/main_bg.png" in d.skippedAssets)
    }

    @Test
    fun `decor v5 公版指纹闸 - 胜出件命中整槽不发记 skipped-未命中照常发`() {
        // §0#8（v5 C-9）：公版件字节不进仓（版权红线）——夹具字节 sha256 经
        // 测试缝注入指纹表复现命中；未注入的 custom 字节照常发射作对照。
        // 链式语义钉死：胜出件命中即整槽不发——链尾 custom 件不续探同落 skipped；
        // 成对槽（tab_*）任一员命中同口径整槽不发（any-hit 全清，不发半对）
        val generic = "GENERIC-TEMPLATE-BYTES".encodeUtf8()
        val inner = mapOf(
            "res/drawable-xhdpi/player_btn_play.png" to generic,            // 链首胜出→闸
            "res/drawable-xhdpi/player_btn_play_normal.png" to "PLAY-N".encodeUtf8(),
            "res/drawable-xhdpi/player_btn_pause_normal.png" to generic,    // 链尾胜出→闸
            "res/drawable-xhdpi/player_btn_next_normal.png" to "NEXT-N".encodeUtf8(),
            "res/drawable-xhdpi/player_albumcover_default.png" to generic,  // cover 链首→闸
            "res/drawable-hdpi/minibar_album_default.png" to "ALBUM".encodeUtf8(),
            // 成对槽硬化用例：仅 selected 件命中 → tab_library 整槽不发，
            // normal 定制件同落 skipped（removeAll 口径下会漏发 normal 半对）
            "res/drawable-xhdpi/skin_tab_mine_normal.png" to "MINE-N".encodeUtf8(),
            "res/drawable-xhdpi/skin_tab_mine_selected.png" to generic,
        )
        try {
            ThemePackParser.genericTemplateSha256Override = setOf(generic.sha256().hex())
            val d = parseOk(writeOuter(TestZipBuilder.qqPack(config6048(), inner)))
            // 命中槽整不发：play（链首闸掉、链尾 PLAY-N 不续探）/pause/cover
            assertTrue("player_play" !in d.decor)
            assertTrue("player_pause" !in d.decor)
            assertTrue("player_cover_default" !in d.decor)
            // 闸件 entry 不进 emitted → 全落 skipped（含未续探的链尾 custom 件）
            assertTrue("res/drawable-xhdpi/player_btn_play.png" in d.skippedAssets)
            assertTrue("res/drawable-xhdpi/player_btn_play_normal.png" in d.skippedAssets)
            assertTrue("res/drawable-xhdpi/player_btn_pause_normal.png" in d.skippedAssets)
            assertTrue("res/drawable-xhdpi/player_albumcover_default.png" in d.skippedAssets)
            // 成对槽：仅 selected 命中 → tab_library 双键俱无（normal 定制件
            // 不发半对）、两 entry 同落 skipped
            assertTrue("tab_library_normal" !in d.decor)
            assertTrue("tab_library_selected" !in d.decor)
            assertTrue("res/drawable-xhdpi/skin_tab_mine_normal.png" in d.skippedAssets)
            assertTrue("res/drawable-xhdpi/skin_tab_mine_selected.png" in d.skippedAssets)
            // 未命中对照：NEXT-N 定制字节照常发；mini_cover 链首定制件不受
            // cover 链共享件被闸牵连
            assertEquals("NEXT-N", d.decor.getValue("player_next").bytes.utf8())
            assertEquals("ALBUM", d.decor.getValue("mini_cover").bytes.utf8())
            assertEquals("player_next.png", d.decor.getValue("player_next").fileName)
        } finally {
            ThemePackParser.genericTemplateSha256Override = null
        }
    }

    // ── v7 npTc 解析挂接（§5-10..13） ──

    @Test
    fun `npTc 解析 - nav_bg 九点元数据随资产发射`() {
        // §5-10：skin_minibar_bg.9.png = 合成 npTc 件 → decor["nav_bg"].ninePatch
        // 逐字段断言（6190 实参形态），densityScale=2f（xhdpi 桶）
        val inner = mapOf(
            "res/drawable-xhdpi/skin_minibar_bg.9.png" to
                TestZipBuilder.pngNinePatch(
                    750, 253, intArrayOf(0, 750), intArrayOf(251, 253),
                ),
        )
        val d = parseOk(writeOuter(TestZipBuilder.qqPack(config6048(), inner)))
        val spec = assertNotNull(d.decor.getValue("nav_bg").ninePatch)
        assertEquals(750, spec.srcWidth)
        assertEquals(253, spec.srcHeight)
        assertEquals(listOf(0, 750), spec.xDivs)
        assertEquals(listOf(251, 253), spec.yDivs)
        assertEquals(2f, spec.densityScale)
    }

    @Test
    fun `npTc 密度表 - hdpi 折 1-5`() {
        // §5-11：同件挪 drawable-hdpi → densityScale=1.5f（P-4 密度表）
        val inner = mapOf(
            "res/drawable-hdpi/skin_minibar_bg.9.png" to
                TestZipBuilder.pngNinePatch(
                    750, 253, intArrayOf(0, 750), intArrayOf(251, 253),
                ),
        )
        val d = parseOk(writeOuter(TestZipBuilder.qqPack(config6048(), inner)))
        val spec = assertNotNull(d.decor.getValue("nav_bg").ninePatch)
        assertEquals(1.5f, spec.densityScale)
    }

    @Test
    fun `npTc 校验失败 - ninePatch 为 null 且资产照发`() {
        // §5-12：坏 npTc 合成件（非 PNG 字节）→ nav_bg 键在、ninePatch==null
        //（「伪 .9.png」回落策略在发射侧闭环）
        val inner = mapOf(
            "res/drawable-xhdpi/skin_minibar_bg.9.png" to "BADNP9".encodeUtf8(),
        )
        val d = parseOk(writeOuter(TestZipBuilder.qqPack(config6048(), inner)))
        assertEquals("BADNP9", d.decor.getValue("nav_bg").bytes.utf8())
        assertNull(d.decor.getValue("nav_bg").ninePatch)
    }

    @Test
    fun `npTc 非 -9 名件不解析`() {
        // §5-13：minibar_album_default.png（mini_cover 胜出件）→ ninePatch==null
        //——解析仅在 isNinePatchName 为真时触发
        val inner = mapOf(
            "res/drawable-xhdpi/minibar_album_default.png" to "ALBUM".encodeUtf8(),
        )
        val d = parseOk(writeOuter(TestZipBuilder.qqPack(config6048(), inner)))
        assertNull(d.decor.getValue("mini_cover").ninePatch)
    }

    // ── 平铺容忍（§6.9） ──

    @Test
    fun `平铺包 - 外层直含 config_rule-txt 可解析`() {
        val flat = TestZipBuilder.zip(
            "config_rule.txt" to config6048(),
            "res/drawable/main_bg.png" to "FLATBG".encodeUtf8(),
        )
        val d = parseOk(writeOuter(flat, "flat.zip"), "flat.zip")
        assertEquals(Color(0xFF5B3E77), d.colors.pxText)
        assertEquals("FLATBG", d.decor["main_bg"]?.bytes?.utf8())
        // 平铺无数字 stem → hash 型 packId
        assertTrue(d.packId.matches(Regex("p[0-9a-f]{12}")))
        assertEquals(null, d.qqPackId)
    }

    // ── §4.1 displayName fallback ──

    @Test
    fun `displayName - 非数字 stem 取用-skin 名降级-hash 名兜底`() {
        val pack = TestZipBuilder.qqPack(config6048())
        // CJK 属合法显示名字符（sanitize 保留 unicode 字母）；空格/标点 → _
        assertEquals("kuromi-skin_主题", parseOk(writeOuter(pack, "k1.zip"), "kuromi-skin 主题.zip").displayName)
        assertEquals("QQ 皮肤 #10006048", parseOk(writeOuter(pack, "k2.zip"), "10006048.zip").displayName)
        val h = parseOk(writeOuter(pack, "k3.zip"), "skin.zip")
        assertTrue(h.displayName.startsWith("主题包 "))
        // skin.zip 不是数字 stem → packId = p<hash>
        assertTrue(h.packId.matches(Regex("p[0-9a-f]{12}")))
    }

    // ── §6.8 错误面逐条 ──

    @Test
    fun `错误面 - 非 zip`() {
        val e = parseErr(writeOuter("definitely not a zip".encodeUtf8()))
        assertEquals(ThemePackError.NOT_ZIP, e.error)
    }

    @Test
    fun `错误面 - 缺 skin-zip 且缺 config`() {
        val e = parseErr(writeOuter(TestZipBuilder.zip("readme.txt" to "hi".encodeUtf8())))
        assertEquals(ThemePackError.MISSING_INNER_SKIN, e.error)
    }

    @Test
    fun `错误面 - skin-zip 内无 config`() {
        val inner = TestZipBuilder.zip("res/drawable/main_bg.png" to "x".encodeUtf8())
        val e = parseErr(writeOuter(TestZipBuilder.zip("skin.zip" to inner)))
        assertEquals(ThemePackError.MISSING_CONFIG, e.error)
    }

    @Test
    fun `错误面 - config 无可解析行`() {
        val cfg = "===\nno equals here\n\n".encodeUtf8()
        val e = parseErr(writeOuter(TestZipBuilder.qqPack(cfg)))
        assertEquals(ThemePackError.CONFIG_UNREADABLE, e.error)
    }

    @Test
    fun `错误面 - config 键全不可映射`() {
        val cfg = TestZipBuilder.configTxt(
            "theme_type" to "2",
            "skin_topbar_bg_color" to "#00000000",   // 未消费键 + α=0
            "unknown_key" to "#ffffff",
        )
        val e = parseErr(writeOuter(TestZipBuilder.qqPack(cfg)))
        assertEquals(ThemePackError.NO_MAPPABLE_KEYS, e.error)
    }

    @Test
    fun `错误面 - zip-slip entry 拒收`() {
        val bad = TestZipBuilder.zip(
            "config_rule.txt" to config6048(),
            "../evil.txt" to "x".encodeUtf8(),
        )
        val e = parseErr(writeOuter(bad))
        assertEquals(ThemePackError.UNSAFE_ENTRY_PATH, e.error)
    }

    @Test
    fun `错误面 - config 超 64KiB`() {
        val big = buildString {
            append("back_color=#000000\nskin_floor_color=#e9e4ef\nskin_highlight_color=#c498e0\n")
            append("pad=".repeat(70 * 1024))
        }.encodeUtf8()
        val e = parseErr(writeOuter(TestZipBuilder.zip("config_rule.txt" to big)))
        assertEquals(ThemePackError.OVERSIZE, e.error)
    }

    @Test
    fun `错误面 - 外层 zip 超 32MiB`() {
        val huge = ByteString.of(*ByteArray(32 * 1024 * 1024 + 1) { 0 })
        val e = parseErr(writeOuter(TestZipBuilder.zip("config_rule.txt" to config6048(), "pad.bin" to huge)))
        assertEquals(ThemePackError.OVERSIZE, e.error)
    }

    @Test
    fun `错误面 - 每层 entry 数超 2048`() {
        val many = Array(2049) { "f$it.txt" to "x".encodeUtf8() }
        val e = parseErr(writeOuter(TestZipBuilder.zip(*many)))
        assertEquals(ThemePackError.ENTRY_OVERFLOW, e.error)
    }

    @Test
    fun `错误面 - 源文件缺失归 IO`() {
        val e = parseErr(dir / "missing.zip")
        assertEquals(ThemePackError.IO, e.error)
    }
}
