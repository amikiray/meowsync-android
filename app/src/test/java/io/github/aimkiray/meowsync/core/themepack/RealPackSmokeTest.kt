package io.github.aimkiray.meowsync.core.themepack

import androidx.compose.ui.graphics.Color
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import okio.FileSystem
import okio.Path
import okio.Path.Companion.toOkioPath
import okio.Path.Companion.toPath
import org.junit.Assume.assumeTrue

/**
 * §9.6 真实包验收走查——读 `%TEMP%/qqmusic-theme/10006048.zip`（库洛米样本）。
 * **样本 zip 不进仓**（版权红线）；本机文件缺席即 assume 跳过，CI 不红。
 *
 * 验收锚：parse 成功 + `pxText` 落 §3.6 库洛米紫 `#5B3E77` 族。
 */
class RealPackSmokeTest {

    @Test
    fun `真包 10006048-zip 解算落库洛米紫族`() {
        val zipFile = File(
            System.getenv("TEMP") ?: System.getenv("TMP") ?: return,
        ).resolve("qqmusic-theme/10006048.zip")
        assumeTrue("sample zip absent: ${zipFile.absolutePath}", zipFile.isFile)

        val fs = FileSystem.SYSTEM
        val scratch = FileSystem.SYSTEM_TEMPORARY_DIRECTORY / "meowsync-realpack-smoke"
        fs.createDirectories(scratch)
        try {
            val r = ThemePackParser.parse(
                fs, zipFile.toOkioPath(), scratch, "10006048.zip",
            )
            assertIs<ThemePackParseResult.Ok>(r, "parse err: $r")
            val d = r.draft
            // —— 关键验收值：主文字落库洛米紫族（§3.6 走查 `#5B3E77`） ——
            assertEquals(Color(0xFF5B3E77), d.colors.pxText, "pxText")
            assertEquals("qq10006048", d.packId)
            println("REALPACK packId=${d.packId} name=${d.displayName} dark=${d.isDark} panelDark=${d.panelIsDark}")
            println("REALPACK matched=${d.matchedKeyCount} hash=${d.contentHashHex}")
            d.colorSlots.toSortedMap().forEach { (k, v) ->
                println("REALPACK slot $k=#${v.toString(16).uppercase().padStart(8, '0')}")
            }
            println("REALPACK decor=${d.decor.mapValues { it.value.fileName }.toSortedMap()}")
            println("REALPACK skipped=${d.skippedAssets}")
            assertTrue(d.matchedKeyCount > 0)

            // ── decor v3/v4/v5 验收锚（已对 zip 名录核对链命中面，缺席键不硬断言） ──
            // tab_library → skin_tab_mine 对；tab_archive → skin_tab_2 对（链首命中）；
            // v3：lyrics_bg 命中 player_theme_lyric_bg.jpg；6048 无 mini_pendant。
            // v5 §0#8（C-9）公版指纹闸：6048 无无后缀 player_btn_*.png（两包已
            // 解包核实），play/pause/next 胜出件 _normal、prev 胜出件 pre_normal、
            // cover 链首 albumcover_default 胜出件全是公版模板（指纹表命中）→
            // 五键整槽不发落 skippedAssets；键集期望 16 → 11（6048 本无
            // mini_pendant，合成夹具满配口径为 17 → 12）。
            // seek_thumb 走 playback_thumb（xxhdpi 密度胜，各包定制件不入闸）；
            // mini_cover 链首 minibar_album_default 为定制件照常发
            assertEquals(
                setOf(
                    "main_bg", "player_theme_bg", "lyrics_bg", "nav_bg", "mini_player_bg",
                    "mini_cover",
                    "seek_thumb",
                    "tab_library_normal", "tab_library_selected",
                    "tab_archive_normal", "tab_archive_selected",
                ),
                d.decor.keys,
            )
            // .9.png 双后缀落盘名保留（渲染侧裁边信号）
            // nav_bg v3 链序：skin_minibar_bg 蕾丝合带胜出（仍为 .9 源件）
            assertEquals("nav_bg.9.png", d.decor.getValue("nav_bg").fileName)
            assertEquals("lyrics_bg.jpg", d.decor.getValue("lyrics_bg").fileName)
            assertEquals("mini_player_bg.9.png", d.decor.getValue("mini_player_bg").fileName)
            assertEquals("seek_thumb.png", d.decor.getValue("seek_thumb").fileName)
            assertEquals("tab_library_normal.png", d.decor.getValue("tab_library_normal").fileName)
            assertEquals("tab_archive_selected.png", d.decor.getValue("tab_archive_selected").fileName)
            // 链落选件/非白名单件记账（库洛米包全链满供 → 败者皆入列）；
            // v5 闸件同口径入列（胜出件指纹命中公版表 → 不进 emitted）
            assertTrue("res/drawable-xhdpi/navigation_bg.9.png" in d.skippedAssets)
            assertTrue("res/drawable-xhdpi/skin_tab_home_normal.png" in d.skippedAssets)
            assertTrue("res/drawable-xhdpi/skin_tab_3_selected.png" in d.skippedAssets)
            assertTrue("res/drawable-xhdpi/my_music_downloaded.png" in d.skippedAssets)
            assertTrue("res/drawable-xhdpi/player_btn_play_normal.png" in d.skippedAssets)
            assertTrue("res/drawable-xhdpi/player_btn_pause_normal.png" in d.skippedAssets)
            assertTrue("res/drawable-xhdpi/player_btn_pre_normal.png" in d.skippedAssets)
            assertTrue("res/drawable-xhdpi/player_btn_next_normal.png" in d.skippedAssets)
            assertTrue("res/drawable-xhdpi/player_albumcover_default.png" in d.skippedAssets)
            assertTrue(d.skippedAssets.any { it.endsWith(".pag") })

            // ── v7 §5-18/19：npTc 九点元数据随资产发射（meta 管线完整性钉） ──
            // nav_bg（skin_minibar_bg 胜出件）：750×253、xDivs=[0,750]
            //（横向全幅拉伸）、yDivs=[251,253]（顶冠 251px 固定+底缘 2 行拉伸）、
            // densityScale=2f（drawable-xhdpi 桶）
            val navSpec = assertNotNull(d.decor.getValue("nav_bg").ninePatch)
            assertEquals(750, navSpec.srcWidth)
            assertEquals(253, navSpec.srcHeight)
            assertEquals(listOf(0, 750), navSpec.xDivs)
            assertEquals(listOf(251, 253), navSpec.yDivs)
            assertEquals(2f, navSpec.densityScale)
            // mini_player_bg（胶囊）：642×90、divs=[0,2]×[0,90]——meta 落盘
            // 但渲染层不消费（裁决 e），此处仅钉管线完整性
            val miniSpec = assertNotNull(d.decor.getValue("mini_player_bg").ninePatch)
            assertEquals(642, miniSpec.srcWidth)
            assertEquals(90, miniSpec.srcHeight)
            assertEquals(listOf(0, 2), miniSpec.xDivs)
            assertEquals(listOf(0, 90), miniSpec.yDivs)
        } finally {
            runCatching { fs.deleteRecursively(scratch) }
        }
    }

    // ── S8 烟测临时用例（双包 iOS 端到端前置解算；样本 zip 不进仓同例） ──

    /** S8 夹具根：`$TMPDIR/qqmusic-theme`（macOS TMPDIR 恒在，免依赖 TEMP/TMP） */
    private fun fixtureRoot(): File? {
        val t = System.getenv("TEMP") ?: System.getenv("TMP") ?: System.getenv("TMPDIR")
        return t?.let { File(it, "qqmusic-theme") }
    }

    /**
     * 真包 10006190-zip 解算——库洛米同族断言之外仅钉结构面：
     * Ok + packId=qq10006190 + 15 槽齐 + decor/skip 留档打印。
     */
    @Test
    fun `真包 10006190-zip 解算`() {
        val root = fixtureRoot() ?: return
        val zipFile = root.resolve("10006190.zip")
        assumeTrue("sample zip absent: ${zipFile.absolutePath}", zipFile.isFile)

        val fs = FileSystem.SYSTEM
        val scratch = FileSystem.SYSTEM_TEMPORARY_DIRECTORY / "meowsync-realpack-smoke-6190"
        fs.createDirectories(scratch)
        try {
            val r = ThemePackParser.parse(
                fs, zipFile.toOkioPath(), scratch, "10006190.zip",
            )
            assertIs<ThemePackParseResult.Ok>(r, "parse err: $r")
            val d = r.draft
            assertEquals("qq10006190", d.packId)
            println("REALPACK6190 packId=${d.packId} name=${d.displayName} " +
                "dark=${d.isDark} panelDark=${d.panelIsDark}")
            println("REALPACK6190 matched=${d.matchedKeyCount} hash=${d.contentHashHex}")
            d.colorSlots.toSortedMap().forEach { (k, v) ->
                println("REALPACK6190 slot $k=#${v.toString(16).uppercase().padStart(8, '0')}")
            }
            println("REALPACK6190 decor=${d.decor.mapValues { it.value.fileName }.toSortedMap()}")
            println("REALPACK6190 skipped=${d.skippedAssets}")
            d.decor.forEach { (k, v) ->
                println("REALPACK6190 np $k ${v.ninePatch}")
            }
            assertTrue(d.matchedKeyCount > 0)
            assertEquals(15, d.colorSlots.size)
        } finally {
            runCatching { fs.deleteRecursively(scratch) }
        }
    }

    /**
     * 双真包经 ThemePackStore.import 落盘 staging——产物即 iOS
     * `Documents/themes/<packId>` 目录树的同型生成物，宿主随后 ditto 进
     * 模拟器容器。staging 根 = `$TMPDIR/qqmusic-theme/staging`（保活不删，
     * 供宿主侧取证）。
     */
    @Test
    fun `真包双zip经Store落盘staging`() = runTest {
        val root = fixtureRoot() ?: return@runTest
        val fs = FileSystem.SYSTEM
        val stagingRoot = root.resolve("staging").toOkioPath()
        val themes = stagingRoot / "themes"
        val scratch = stagingRoot / "scratch"
        fs.deleteRecursively(stagingRoot)
        fs.createDirectories(themes)
        fs.createDirectories(scratch)
        val store = ThemePackStore(fs, themes, scratch)

        for (name in listOf("10006048.zip", "10006190.zip")) {
            val zip = root.resolve(name)
            assumeTrue("sample zip absent: ${zip.absolutePath}", zip.isFile)
            val r = store.import(zip.toOkioPath(), name)
            val ok = assertIs<ThemePackImportResult.Ok>(r, "import $name err: $r")
            val m = ok.manifest
            println("STAGING imported $name -> ${m.packId} name=${m.displayName} " +
                "qq=${m.qqPackId} matched=${m.matchedKeyCount} " +
                "dark=${m.isDark} decor=${m.decor.size} schema=${m.schemaVersion}")
            // §4 落盘布局钉：theme.json + config_rule.txt + decor/
            val packDir = themes / m.packId
            assertTrue(fs.exists(packDir / "theme.json"), "theme.json missing")
            assertTrue(fs.exists(packDir / "config_rule.txt"), "config_rule missing")
            assertTrue(fs.exists(packDir / "decor"), "decor/ missing")
            val listed = fs.list(packDir / "decor").map { it.name }.sorted()
            println("STAGING ${m.packId} decor files=$listed")
            // load 快照还原复核（读口与 iOS 侧同码）
            val pack = assertNotNull(store.load(m.packId))
            assertEquals(m.packId, pack.packId)
            println("STAGING ${m.packId} load ok decorPaths=${pack.decorPaths.keys.sorted()}")
        }
        val all = store.list().map { it.packId }
        println("STAGING list=$all root=${stagingRoot}")
        assertEquals(setOf("qq10006048", "qq10006190"), all.toSet())
    }
}
