package io.github.aimkiray.meowsync.ui.pixel

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * themepack-lyrics 自适应染层纯逻辑测试（JVM 直测）。
 * 实证锚点 = QQ 紫包 10006048：skin_floor=#e9e4ef（亮包 floor 0.50）、
 * skin_text_main=#5b3e77、decor 图均值 ~#454442 深灰——旧规则把深图洗成
 * 中调闷字；修复后 α 升档至有效底对比达标。
 */
class AdaptiveDecorWashTest {

    private fun contrast(a: Color, b: Color): Float {
        val l1 = maxOf(a.luminance(), b.luminance())
        val l2 = minOf(a.luminance(), b.luminance())
        return (l1 + 0.05f) / (l2 + 0.05f)
    }

    /** QQ 紫包：亮包 + 深灰 decor 图 → α 显著升档且有效底对 pxText 对比达标 */
    @Test
    fun `亮包暗图 - α 升档至有效底达标（QQ 10006048 回归锚）`() {
        val pxBg = Color(0xFFE9E4EF)
        val pxText = Color(0xFF5B3E77)
        val imgAvg = Color(0xFF454442)
        val wash = adaptiveDecorWash(imgAvg, pxBg, pxText)

        // 旧 floor 0.50 实合成对比仅 ~3.2——必须实质升档（cap 0.88 内）
        assertTrue(
            "α=${wash.washColor.alpha} 应显著高于 floor 0.50",
            wash.washColor.alpha >= 0.75f,
        )
        assertTrue(wash.washColor.alpha <= 0.88f)
        // 染层色仍是 pxBg 本身，只是 α 变了
        assertEquals(pxBg, wash.washColor.copy(alpha = 1f))
        // 有效底（不透明合成色）对 pxText 的真 WCAG 对比 ≥4.2
        assertTrue(
            "effBg 对 pxText 对比=${contrast(pxText, wash.effBg)} 应 ≥4.2",
            contrast(pxText, wash.effBg) >= 4.2f,
        )
        assertEquals(1f, wash.effBg.alpha)
    }

    /** 暗包 + 暗图：亮字在深底本就达标 → α 不动（floor 0.55，零行为差） */
    @Test
    fun `暗包暗图 - α 不动 floor 0点55`() {
        val pxBg = Color(0xFF0B0F0B)
        val wash = adaptiveDecorWash(
            imgAvg = Color(0xFF141514),
            pxBg = pxBg,
            pxText = Color(0xFFE2E8DD),
        )
        // 色相等量断言：Color.copy 的 α 按 sRGB 8bit 通道量化（0.55→0.549）
        assertEquals(pxBg.copy(alpha = 0.55f), wash.washColor)
        assertTrue(contrast(Color(0xFFE2E8DD), wash.effBg) >= 4.2f)
    }

    /** 亮包 + 浅图：暗字在浅底本就达标 → α 不动（floor 0.50，零行为差） */
    @Test
    fun `亮包浅图 - α 不动 floor 0点50`() {
        val pxBg = Color(0xFFE9E4EF)
        val wash = adaptiveDecorWash(
            imgAvg = Color(0xFFDDDDDD),
            pxBg = pxBg,
            pxText = Color(0xFF5B3E77),
        )
        assertEquals(pxBg.copy(alpha = 0.50f), wash.washColor)
    }

    /** 暗字 + 亮包 + 比 bg 更亮的图：染层只能把 effLum 拉向 bgLum（变暗），与暗字需求反向 → floor */
    @Test
    fun `暗字亮包更亮图 - pullHelps 不成立回落 floor 0点50`() {
        val pxBg = Color(0xFFE9E4EF)
        val wash = adaptiveDecorWash(
            imgAvg = Color(0xFFF5F5F5),   // 图比包底更亮（bgLum<imgLum）
            pxBg = pxBg,
            pxText = Color(0xFF5B3E77),
        )
        assertEquals(pxBg.copy(alpha = 0.50f), wash.washColor)
        // 有效底=染后合成，暗字对比仍充裕（亮区）
        assertTrue(contrast(Color(0xFF5B3E77), wash.effBg) >= 4.2f)
    }

    /** 无图/采样失败：imgAvg=null → 旧规则原值 + effBg=pxBg，完全等价现状 */
    @Test
    fun `imgAvg null - 回退旧规则`() {
        val pxBg = Color(0xFFE9E4EF)
        val light = adaptiveDecorWash(null, pxBg, Color(0xFF5B3E77))
        assertEquals(pxBg.copy(alpha = 0.50f), light.washColor)
        assertEquals(pxBg, light.effBg)

        val pxBgDark = Color(0xFF0B0F0B)
        val dark = adaptiveDecorWash(null, pxBgDark, Color(0xFFE2E8DD))
        assertEquals(pxBgDark.copy(alpha = 0.55f), dark.washColor)
        assertEquals(pxBgDark, dark.effBg)
    }

    /** 包底色本身不够亮（lum~0.4）+ 深图：洗到 cap 也无法把底抬到目标 → 钳 0.88 尽力保底 */
    @Test
    fun `包底中调 - 无解时钳 cap 0点88`() {
        val pxBg = Color(0xFFABABAB)
        val wash = adaptiveDecorWash(
            imgAvg = Color(0xFF202020),
            pxBg = pxBg,
            pxText = Color(0xFF5B3E77),
        )
        assertEquals(pxBg.copy(alpha = 0.88f), wash.washColor)
    }

    /** 亮字暗包 + 浅图：图比底亮得多 → α 升档把有效底压暗至达标 */
    @Test
    fun `亮字暗包浅图 - α 升档压暗有效底`() {
        val pxBg = Color(0xFF0B0F0B)
        val pxText = Color(0xFFE2E8DD)
        val wash = adaptiveDecorWash(Color(0xFFDDDDDD), pxBg, pxText)

        assertTrue(
            "α=${wash.washColor.alpha} 应高于 floor 0.55",
            wash.washColor.alpha > 0.55f,
        )
        // S1 回归锚：实合成种子锚定最小达标 α——实算 ~0.60 带即达 5.0 bar，
        // 旧线性亮度闭式高估至 0.796 且「只升不降」复核降不回（纹理过罩）
        assertTrue(
            "α=${wash.washColor.alpha} 应 ≤ 最小达标+ε（~0.66）",
            wash.washColor.alpha <= 0.66f,
        )
        assertTrue(
            "effBg 对亮字对比=${contrast(pxText, wash.effBg)} 应 ≥4.2",
            contrast(pxText, wash.effBg) >= 4.2f,
        )
    }
}
