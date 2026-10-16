package io.github.aimkiray.meowsync.core.themepack

import androidx.compose.ui.graphics.Color
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import okio.ByteString
import okio.ByteString.Companion.encodeUtf8
import okio.FileSystem
import okio.Path

/**
 * §9.2 Parser 钉测——断言粒度 = 逐槽精确 ARGB Long（映射唯一正确性载体）。
 * `fixture-6048` 用规格 §2 实录键值 → 断言 §3.6 走查值逐字对齐。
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

    // ── §3.6 样例走查：15 槽逐断言 ──

    @Test
    fun `fixture-6048 全键 - 15 槽逐断言对齐 §3-6 走查值`() {
        val pack = writeOuter(TestZipBuilder.qqPack(config6048()), "10006048.zip")
        val d = parseOk(pack, "10006048.zip")

        // §3.6 表逐行核
        assertEquals(Color(0xFF000000), d.colors.pxBg)          // back_color→opaque
        assertEquals(Color(0xFFE9E4EF), d.colors.pxSurface)     // floor
        assertEquals(Color(0xFFC6C2CB), d.colors.pxSurfaceHi)   // over(#26000000, surface)
        assertEquals(Color(0xFFC498E0), d.colors.pxPrimary)     // highlight
        assertEquals(Color(0x80C498E0), d.colors.pxPrimaryDim)  // highlight_disabled
        assertEquals(Color(0xFFE9E4EF), d.colors.pxOnPrimary)   // button_text
        assertEquals(Color(0xFF5B3E77), d.colors.pxText)        // text_main
        assertEquals(Color(0x805B3E77), d.colors.pxTextDim)     // text_sub
        assertEquals(Color(0xFFE2DCE9), d.colors.pxBorder)      // over(#0D5B3E77, surface)
        assertEquals(Color(0xFFCBA7E3), d.colors.pxBorderHi)    // highlight_selected
        assertEquals(Color(0xFFB3261E), d.colors.pxError)       // builtin 亮系（panelIsDark=false）
        assertEquals(Color(0xFFC498E0), d.colors.pxWarn)        // banner_tips
        assertEquals(Color(0xFFFFFFFF), d.colors.pxInfo)        // progress_left
        assertEquals(Color(0x605B3E77), d.colors.pxScrim)       // mask→minA 0x60
        assertEquals(Color(0xFF000000), d.colors.pxShadow)      // isDark 派生

        assertTrue(d.isDark)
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
    fun `缺键 - floor 缺席走 listitem@pxBg 染层`() {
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
    fun `缺键 - back_color 缺席 lightskin 兜底 pxBg`() {
        val cfg = TestZipBuilder.configTxt(
            "lightskin" to "#102030",
            "skin_floor_color" to "#e9e4ef",
            "skin_highlight_color" to "#c498e0",
        )
        val d = parseOk(writeOuter(TestZipBuilder.qqPack(cfg)))
        assertEquals(Color(0xFF102030), d.colors.pxBg)
        assertTrue(d.isDark)
    }

    @Test
    fun `缺键 - 全暗包双轴同暗退化为单轴（§8-8）`() {
        val cfg = TestZipBuilder.configTxt(
            "back_color" to "#000000",
            "skin_floor_color" to "#101010",          // 面板亦暗 → panelIsDark=true
            "skin_highlight_color" to "#c498e0",
        )
        val d = parseOk(writeOuter(TestZipBuilder.qqPack(cfg)))
        assertTrue(d.isDark); assertTrue(d.panelIsDark)
        assertEquals(Color(0xFFFF5D5D), d.colors.pxError)   // 暗系 builtin
    }

    // ── §4.4 装饰白名单 ──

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
        assertEquals("BG-HI", d.decor["main_bg.png"]?.utf8())
        assertEquals("PLAYER", d.decor["player_theme_bg.jpg"]?.utf8())
        assertEquals(2, d.decor.size)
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

    // ── 平铺容忍（§6.9） ──

    @Test
    fun `平铺包 - 外层直含 config_rule-txt 可解析`() {
        val flat = TestZipBuilder.zip(
            "config_rule.txt" to config6048(),
            "res/drawable/main_bg.png" to "FLATBG".encodeUtf8(),
        )
        val d = parseOk(writeOuter(flat, "flat.zip"), "flat.zip")
        assertEquals(Color(0xFF5B3E77), d.colors.pxText)
        assertEquals("FLATBG", d.decor["main_bg.png"]?.utf8())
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
