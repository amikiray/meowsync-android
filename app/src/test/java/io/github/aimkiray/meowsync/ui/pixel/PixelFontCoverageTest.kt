package io.github.aimkiray.meowsync.ui.pixel

import java.awt.Font
import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 打包像素字体码面钉测——GB2312 子集时代日文新字体汉字/边角假名
 * （懐・楽・発・説・罰・間・帰・標・園・ー 等）落系统回退字体，行框
 * 度量 1.0em→≈1.5em 膨胀、列表双行墨迹行距肉眼漂移（久远千岁歌单
 * 实机报告）。扩面后这些 codepoint 必须可由打包字体直接渲染——
 * 防止未来资产再被裁回小子集复发。
 */
class PixelFontCoverageTest {

    // 事故回归码面：日文新字体汉字（GB2312 无码位）+ 长音符 +
    // 假名浊音/半浊音 + 歌单页实测触发回退的样本集
    private val regressionCodepoints = intArrayOf(
        0x61D0, // 懐（懐中道标）
        0x697D, // 楽（楽園）
        0x767A, // 発（発育とマニエリスム）
        0x8AAC, // 説（小説）
        0x7F70, // 罰（夏と罰）
        0x9593, // 間（人間ごっこ）
        0x5E30, // 帰（早く帰りたい）
        0x6A19, // 標（懐中道標·繁体形）
        0x5712, // 園
        0x30FC, // ー 长音符（ブレーメン）
        0x30D6, // ブ 浊音片假名
        0x304E, // ぎ 浊音平假名
        0x6B73, // 歳（久遠千歳）
        0x9060, // 遠（久遠千歳）
        0x5E73, // 平（安全网——既有汉字不失码面）
        0x308F, // わ（既覆盖假名不回退）
    )

    private fun loadFont(asset: String): Font {
        val candidates = listOf(
            File("src/commonMain/composeResources/font/$asset"),
            File("app/src/commonMain/composeResources/font/$asset"),
        )
        val file = candidates.firstOrNull { it.isFile }
            ?: error("font asset not found: $asset (cwd=${File("").absolutePath})")
        return file.inputStream().use { Font.createFont(Font.TRUETYPE_FONT, it) }
    }

    @Test
    fun `fusion body font covers regression codepoints`() {
        val font = loadFont("fusion_pixel_12.ttf")
        val missing = regressionCodepoints.filter { !font.canDisplay(it) }
        assertTrue(
            "fusion_pixel_12.ttf 缺码面: ${missing.joinToString { "U+%04X".format(it) }}",
            missing.isEmpty(),
        )
    }

    @Test
    fun `silkfusion display fonts cover regression codepoints`() {
        for (asset in listOf("silkfusion_merged_regular.ttf", "silkfusion_merged_bold.ttf")) {
            val font = loadFont(asset)
            val missing = regressionCodepoints.filter { !font.canDisplay(it) }
            assertTrue(
                "$asset 缺码面: ${missing.joinToString { "U+%04X".format(it) }}",
                missing.isEmpty(),
            )
        }
    }
}
