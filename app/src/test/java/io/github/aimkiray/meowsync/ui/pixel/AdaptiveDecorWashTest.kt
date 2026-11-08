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

    /** src 按自身 α 叠不透明 dst 的 opaque 合成（与产品侧 overOpaque/washOver 同口径） */
    private fun overOpaque(src: Color, dst: Color): Color {
        val a = src.alpha
        val keep = 1f - a
        return Color(
            red = src.red * a + dst.red * keep,
            green = src.green * a + dst.green * keep,
            blue = src.blue * a + dst.blue * keep,
            alpha = 1f,
        )
    }

    /** QQ 紫包：亮包 + 深灰 decor 图 → α 显著升档且有效底对 pxText 对比达标 */
    @Test
    fun `亮包暗图 - α 升档至有效底达标（QQ 10006048 回归锚）`() {
        val pxBg = Color(0xFFE9E4EF)
        val pxText = Color(0xFF5B3E77)
        val imgAvg = Color(0xFF454442)
        val wash = adaptiveDecorWash(imgAvg, pxBg, pxText)

        // 旧 floor 0.50 实合成对比仅 ~2.9——必须实质升档（cap 0.88 内）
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

    /** 半透明 pxText：txtLum 按叠 pxBg 后的有效亮度（~0.31 中调）判方向——
     *  若误用 opaque 亮度（~0.07）会把 safeLum 算成可达（得 α~0.79）；
     *  overOpaque 口径下 hi 目标不可达 → 升档 cap 尽力保底，且有效底压向
     *  cap 的对比（~1.9）仍优于 floor 处 V 谷底（~1.0） */
    @Test
    fun `半透明 pxText - 有效字色中调走 overOpaque 分支升 cap`() {
        val pxBg = Color(0xFFE9E4EF)
        val imgAvg = Color(0xFF454442)
        val pxText = Color(0xFF5B3E77).copy(alpha = 0.5f)
        val wash = adaptiveDecorWash(imgAvg, pxBg, pxText)

        assertEquals(pxBg.copy(alpha = 0.88f), wash.washColor)
        val effText = overOpaque(pxText, pxBg)
        val floorEff = overOpaque(pxBg.copy(alpha = 0.50f), imgAvg)
        assertTrue(
            "cap 对比=${contrast(effText, wash.effBg)} 应优于 floor 对比=" +
                "${contrast(effText, floorEff)}",
            contrast(effText, wash.effBg) > contrast(effText, floorEff),
        )
    }

    /** bgLum≈imgLum（差 <1e-4）：解无方向 → 维持 floor、effBg=pxBg */
    @Test
    fun `图色约等于包底 - 退化维持 floor`() {
        val pxBg = Color(0xFF101010)
        val pxText = Color(0xFF808080)
        // 图色=包底色：解无方向 → floor + effBg=pxBg（等价无图）
        val same = adaptiveDecorWash(imgAvg = pxBg, pxBg = pxBg, pxText = pxText)
        assertEquals(pxBg.copy(alpha = 0.55f), same.washColor)
        assertEquals(pxBg, same.effBg)
        // 非恒等但 lum 差 <1e-4（#101011 对 #101010 差 ~3e-5）：同走退化支
        val near = adaptiveDecorWash(
            imgAvg = Color(0xFF101011),
            pxBg = pxBg,
            pxText = pxText,
        )
        assertEquals(pxBg.copy(alpha = 0.55f), near.washColor)
    }

    /** 亮字 + 亮包 + 更暗图：本侧（压暗）与拉向反向、反侧目标恒 >1
     *  不可达 → 无对称反侧解，恒 floor 0.50（S2 反侧分支只属暗字） */
    @Test
    fun `亮字亮包更暗图 - pullHelps 不成立且无反侧解回落 floor`() {
        val pxBg = Color(0xFFE9E4EF)
        val wash = adaptiveDecorWash(
            imgAvg = Color(0xFF303030),   // 图比包底暗（bgLum>imgLum）
            pxBg = pxBg,
            pxText = Color(0xFFE2E8DD),
        )
        assertEquals(pxBg.copy(alpha = 0.50f), wash.washColor)
    }

    /** S2 反侧解回归锚：中调暗字 + 暗包 + 更亮图——本侧（提亮）无解，
     *  压暗反侧可达：压向 cap 的对比（~4.4）优于 floor（~3.2）→ 改解
     *  lo 目标，α 实质升档且 effBg 对 pxText 对比 ≥4.2 */
    @Test
    fun `中调暗字暗包更亮图 - 反侧解升 α 至 effBg 达标`() {
        val pxBg = Color(0xFF101010)
        val pxText = Color(0xFF808080)
        val wash = adaptiveDecorWash(
            imgAvg = Color(0xFF606060),
            pxBg = pxBg,
            pxText = pxText,
        )

        // 旧逻辑恒 floor 0.55（实合对比仅 ~3.2）；反侧解升 α（实算至 cap 0.88）
        assertTrue(
            "α=${wash.washColor.alpha} 应高于 floor 0.55",
            wash.washColor.alpha > 0.55f,
        )
        assertEquals(pxBg.copy(alpha = 0.88f), wash.washColor)
        assertTrue(
            "effBg 对 pxText 对比=${contrast(pxText, wash.effBg)} 应 ≥4.2",
            contrast(pxText, wash.effBg) >= 4.2f,
        )
    }
}
