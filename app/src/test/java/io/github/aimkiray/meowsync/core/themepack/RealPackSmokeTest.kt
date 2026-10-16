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
            println("REALPACK decor=${d.decor.keys.sorted()} skipped=${d.skippedAssets}")
            assertTrue(d.matchedKeyCount > 0)
        } finally {
            runCatching { fs.deleteRecursively(scratch) }
        }
    }
}
