package io.github.aimkiray.meowsync.ui.pixel

import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * S2：九点固定段缩放 = `density ÷ (densityScale × rx)`——painter 内禀尺寸
 * ≠ spec 源尺寸（coil 抽样解码）时，固定段须同时按屏 density 与 in-sample
 * 比 rx 折算；只除 densityScale 会把固定段额外缩小 rx 倍（评审实测 126px
 * vs 正确 252px）。
 *
 * 纯几何钉测（[ninePatchAxisSegments] + [ninePatchFixedScale]），无 UI
 * 初始化依赖。`densityScale × rx` 非有限 / ≤0 → null，painter 侧跳过分段、
 * 回落 fillBounds（不崩溃）。
 */
class NinePatchFixedScaleTest {

    @Test
    fun `固定段按 density 与 in-sample 比折算 - 目标像素与手算一致`() {
        // spec 源 750×250 @xhdpi（densityScale=2），painter 被 coil 抽到
        // 375×125（rx=ry=0.5），屏 density=2：
        //   fixedScale = 2 / (2 × 0.5) = 2
        //   y 固定段重标定后源 124 painter px → 目标 124×2 = 248px
        // 错式 2/2=1 只给 124px（评审实测 126 vs 252 即此型）。
        val rx = 375f / 750f
        val ry = 125f / 250f
        val fixedScale = ninePatchFixedScale(density = 2f, densityScale = 2f, inSampleRatio = rx)
        assertNotNull(fixedScale)
        assertEquals(2f, fixedScale)

        val yDivs = listOf(248, 250).map { (it * ry).roundToInt() }
        assertEquals(listOf(124, 125), yDivs)
        val segs = ninePatchAxisSegments(
            divs = yDivs,
            srcLen = 125,
            dstLen = 500f,
            fixedScale = fixedScale,
        )
        // F[0,124) → dst 248px（手算：源 248px ÷ densityScale 2 → 124dp × density 2）
        assertTrue(abs(segs[0].dstEnd - 248f) <= 0.01f, "fixed dstEnd=${segs[0].dstEnd}")
        // S[124,125) 吃掉余量 252px
        assertTrue(abs(segs[1].dstStart - 248f) <= 0.01f)
        assertTrue(abs(segs[1].dstEnd - 500f) <= 0.01f)
    }

    @Test
    fun `densityScale 乘 rx 非有限或非正 - 回退填充且不崩溃`() {
        // 0 / NaN / Inf 全形态 → null（painter 侧回退 fillBounds 铺满）
        assertNull(ninePatchFixedScale(2f, 0f, 1f))
        assertNull(ninePatchFixedScale(2f, 2f, 0f))
        assertNull(ninePatchFixedScale(2f, Float.NaN, 1f))
        assertNull(ninePatchFixedScale(2f, 2f, Float.NaN))
        assertNull(ninePatchFixedScale(2f, Float.POSITIVE_INFINITY, 1f))
        assertNull(ninePatchFixedScale(2f, 2f, Float.POSITIVE_INFINITY))
        // density 自身非有限 / 非正同样回退
        assertNull(ninePatchFixedScale(0f, 2f, 1f))
        assertNull(ninePatchFixedScale(Float.NaN, 2f, 1f))
        // 正常值通过（防御不误伤）
        assertEquals(1f, ninePatchFixedScale(2f, 2f, 1f))
    }
}
