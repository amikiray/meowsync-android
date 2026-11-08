package io.github.aimkiray.meowsync.feature.player

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * themepack-lyrics 词文色对比度地板纯逻辑测试（JVM 直测）：
 * base 按 α 叠 ref 得有效色，不足 minRatio 则向 toward 以 0.2 步进混色收敛。
 */
class LyricLegibleColorTest {

    private fun contrast(a: Color, b: Color): Float {
        val l1 = maxOf(a.luminance(), b.luminance())
        val l2 = minOf(a.luminance(), b.luminance())
        return (l1 + 0.05f) / (l2 + 0.05f)
    }

    /** src 按自身 α 叠不透明 dst（与 LyricListItems.overOpaque 同口径） */
    private fun overOpaque(src: Color, dst: Color): Color {
        val a = src.alpha
        if (a >= 1f) return src.copy(alpha = 1f)
        val keep = 1f - a
        return Color(
            red = src.red * a + dst.red * keep,
            green = src.green * a + dst.green * keep,
            blue = src.blue * a + dst.blue * keep,
            alpha = 1f,
        )
    }

    /** a、b 线性混色（与 LyricListItems.mix 同口径） */
    private fun mix(a: Color, b: Color, t: Float): Color = Color(
        red = a.red + (b.red - a.red) * t,
        green = a.green + (b.green - a.green) * t,
        blue = a.blue + (b.blue - a.blue) * t,
        alpha = 1f,
    )

    private val pxBg = Color(0xFFE9E4EF)       // 亮包底（lum~0.79）
    private val pxText = Color(0xFF5B3E77)     // 暗紫主文（lum~0.07）
    private val midRef = Color(0xFF999999)     // 中调参考底（lum~0.32）

    /** 高对比 base → 原样返回（opaque 化，零改动路径） */
    @Test
    fun `高对比 - 原样返回`() {
        val result = lyricLegibleColor(pxText, pxBg, pxText, 3.0f)
        assertEquals(pxText, result)
        assertTrue(contrast(result, pxBg) >= 3.0f)
    }

    /** 半透明 base 直接叠 ref 的对比不足 → 步进混色至达标并返回 opaque 色 */
    @Test
    fun `半透明低对比 - 迭代向 toward 收敛达标`() {
        val base = pxText.copy(alpha = 0.5f)   // skin_text_sub=#805b3e77 形态
        val result = lyricLegibleColor(base, midRef, pxText, 3.0f)

        // 源色直叠 ref 的对比 ~1.7 不达标——必须改动且最终达标
        assertNotEquals(base, result)
        assertTrue(
            "结果对 ref 对比=${contrast(result, midRef)} 应 ≥3.0",
            contrast(result, midRef) >= 3.0f,
        )
        assertEquals(1f, result.alpha)
    }

    /** minRatio 分层：2.0 在低步进命中、2.4 更深、3.0 收敛到 toward——阈值越低改动越小 */
    @Test
    fun `minRatio 分层 - 阈值越低越早命中`() {
        val base = pxText.copy(alpha = 0.5f)

        val r20 = lyricLegibleColor(base, midRef, pxText, 2.0f)
        val r24 = lyricLegibleColor(base, midRef, pxText, 2.4f)
        val r30 = lyricLegibleColor(base, midRef, pxText, 3.0f)

        // 2.0 档：t=0.4 命中（对比 ~2.16），未一路混到 toward
        assertTrue(contrast(r20, midRef) >= 2.0f)
        assertNotEquals(pxText, r20)
        // 2.4 档：t=0.6 命中（对比 ~2.43），比 2.0 档更靠近 toward（对比更高）
        assertTrue(contrast(r24, midRef) >= 2.4f)
        assertTrue(contrast(r24, midRef) > contrast(r20, midRef))
        // 3.0 档：步进用尽（toward 自身对比 ~3.07）→ 收敛到 toward
        assertEquals(pxText, r30)

        // 步进位置钉死：r20/r24 必须恰为 0.2 步长网格上的 t=0.4/t=0.6 混色——
        // 步长被改成 0.1/0.25 时上面区间断言仍可能全绿，等价色值断言会先红
        val eff = overOpaque(base, midRef)
        val towardEff = overOpaque(pxText, midRef)   // opaque 直通 = pxText
        assertEquals(mix(eff, towardEff, 0.4f), r20)
        assertEquals(mix(eff, towardEff, 0.6f), r24)
    }

    /** toward 也救不回来（minRatio 超过 toward 可达对比）→ 返回 toward 尽力保底 */
    @Test
    fun `用尽仍欠 - 回落 toward`() {
        val base = pxText.copy(alpha = 0.5f)
        // toward=pxText 对 midRef 对比 ~3.07；要 4.0 无解 → 保底返回 toward
        val result = lyricLegibleColor(base, midRef, pxText, 4.0f)
        assertEquals(pxText, result)
    }

    /** 用尽仍欠且 toward 比 base 更贴 ref → 回落对比较优的 eff（不反向退化） */
    @Test
    fun `用尽且 toward 更差 - 回落 eff 保最优`() {
        // toward=#AAAAAA（lum~0.40）比 base=pxText（lum~0.07）更贴 midRef(~0.32)
        val result = lyricLegibleColor(pxText, midRef, Color(0xFFAAAAAA), 4.0f)
        // 步进沿 toward 方向对比单调走低、用尽无解 → 保底取较优者 eff=pxText
        assertEquals(pxText, result)
    }
}
