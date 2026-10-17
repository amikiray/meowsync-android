package io.github.aimkiray.meowsync.core.themepack

import androidx.compose.ui.graphics.Color
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import okio.FileSystem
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

            // ── decor v3/v4 验收锚（已对 zip 名录核对链命中面，缺席键不硬断言） ──
            // tab_library → skin_tab_mine 对；tab_archive → skin_tab_2 对（链首命中）；
            // v3：lyrics_bg 命中 player_theme_lyric_bg.jpg；6048 无 mini_pendant。
            // v4 §1 六槽实有（6048 名录已核）：play/pause/next 走 _normal 链尾、
            // prev 走 pre_normal、seek_thumb 走 playback_thumb（xxhdpi 密度胜）、
            // cover 走 player_albumcover_default 链首
            assertEquals(
                setOf(
                    "main_bg", "player_theme_bg", "lyrics_bg", "nav_bg", "mini_player_bg",
                    "mini_cover",
                    "player_play", "player_pause", "player_prev", "player_next",
                    "seek_thumb", "player_cover_default",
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
            assertEquals("player_play.png", d.decor.getValue("player_play").fileName)
            assertEquals("seek_thumb.png", d.decor.getValue("seek_thumb").fileName)
            assertEquals("player_cover_default.png", d.decor.getValue("player_cover_default").fileName)
            assertEquals("tab_library_normal.png", d.decor.getValue("tab_library_normal").fileName)
            assertEquals("tab_archive_selected.png", d.decor.getValue("tab_archive_selected").fileName)
            // 链落选件/非白名单件记账（库洛米包全链满供 → 败者皆入列）
            assertTrue("res/drawable-xhdpi/navigation_bg.9.png" in d.skippedAssets)
            assertTrue("res/drawable-xhdpi/skin_tab_home_normal.png" in d.skippedAssets)
            assertTrue("res/drawable-xhdpi/skin_tab_3_selected.png" in d.skippedAssets)
            assertTrue("res/drawable-xhdpi/my_music_downloaded.png" in d.skippedAssets)
            assertTrue(d.skippedAssets.any { it.endsWith(".pag") })
        } finally {
            runCatching { fs.deleteRecursively(scratch) }
        }
    }
}
