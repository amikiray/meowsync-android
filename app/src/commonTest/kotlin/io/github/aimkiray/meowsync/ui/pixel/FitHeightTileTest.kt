package io.github.aimkiray.meowsync.ui.pixel

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * navbg-tile：nav_bg 平铺几何钉测——[fitHeightTileLayout] 逐值断言
 *（等比 `s = dstH / ch`、**内容框步进** `step = cw·s`（fix-round1 F-2：
 * 整图步进 `iw·s` 退役，per-tile clipRect 窗 `[i·step, i·step+step)` 由
 * 本测试钉住的 step 机械导出——clipRect 在 `drawBehind` 内 commonTest
 * 不可及，step 即窗宽）、count = `ceil((dstW+inset·s)/step)` ≤64、
 * 退化输入 null → 调用方回落 `painter.draw(size)`）+
 * [navBgContentInsetPx] 引导环内缩量折叠三分支（fix-round1 F-1）+
 * [decorTabIconWidthDp] 立绘落槽宽（定高 40dp×内禀宽高比，退化/溢出回落正方）。
 * 纯几何直测，无 UI 初始化依赖。
 */
class FitHeightTileTest {

    @Test
    fun `等比缩放与 tile 数 - 6190 nav_bg 实参手算 aapt 成品 inset=0`() {
        // 6190 nav_bg 实参：iw=750、ih=253、dst=1080×241。真包该件 npTc
        // 在场（RealPackSmokeTest）= aapt 成品、位图无引导环 → inset=0：
        // ch=253、s=241/253≈0.952569、cw=iw=750、step≈714.427；
        // count=ceil(1080/714.427)=ceil(1.512)=2
        //（fix-round1 F-1/F-4：旧用例按 inset=1 承袭「.9.png 必带环」假设，
        // 对 aapt 成品误裁冠/底且缩放基底错取 ih−2）
        val l = fitHeightTileLayout(
            iw = 750f, ih = 253f, dstW = 1080f, dstH = 241f, contentInset = 0f,
        )
        assertNotNull(l)
        val s = 241f / 253f
        assertTrue(abs(l.scale - s) <= 1e-5f, "scale=${l.scale}")
        assertTrue(abs(l.step - 750f * s) <= 0.01f, "step=${l.step}")
        assertEquals(2, l.count)
        // tile 覆盖不变式：内容框窗 [0,step)…[i·step,(i+1)·step) 自首缘铺满，
        // N·step ≥ dstW（末 tile 右缘过界交 clip）
        assertTrue(l.count * l.step >= 1080f)
        // 少一块盖不住 dstW（钉精确计数公式）
        assertTrue((l.count - 1) * l.step < 1080f)
    }

    @Test
    fun `raw 点9png 引导环 - 内容框步进 cw·s 与接缝裁窗`() {
        // 同尺寸 raw .9.png 原件（spec 缺席、四缘 1px 环仍在）→ inset=1：
        // cw=748、ch=251、s=241/251≈0.960159；**step = cw·s ≈ 718.199**
        //（fix-round1 F-2：旧整图步进 iw·s≈720.119 令相邻内容带间夹 2s
        // 环带在内部接缝上屏；内容框步进 + per-tile clipRect 窗
        // [i·step, i·step+step) 只放内容框落槽，环/sliver 交 clip 裁）。
        // count=ceil((1080+0.960159)/718.199)=ceil(1.5051)=2
        val l = fitHeightTileLayout(
            iw = 750f, ih = 253f, dstW = 1080f, dstH = 241f, contentInset = 1f,
        )
        assertNotNull(l)
        val s = 241f / 251f
        assertTrue(abs(l.scale - s) <= 1e-5f, "scale=${l.scale}")
        // 钉死 cw·s（内容框步进）——回退成 iw·s 即整图步进伪影复现
        assertTrue(abs(l.step - 748f * s) <= 0.01f, "step=${l.step}")
        assertTrue(l.step < 750f * s, "step=${l.step} 不应回退为整图步进 ${750f * s}")
        assertEquals(2, l.count)
        // 覆盖不变式：内容框窗铺满 dstW（第二窗右缘 2·step 过界交 clip）
        assertTrue(l.count * l.step >= 1080f)
        assertTrue((l.count - 1) * l.step < 1080f)
        // 接缝裁窗几何断言：整图步进与内容框步进之差恰 = 2·inset·s——
        // 即旧实现每周期夹在两内容带间的环带宽，现整段交 per-tile
        // clipRect 裁掉（回退 iw·s 步进时差值为 0，断言即红）
        assertTrue(abs(750f * s - l.step - 2f * s) <= 0.01f, "step=${l.step}")
        // 负宽 dst 叠 inset>0 同钳 0（ceil 负值 → coerceIn 下限）
        assertEquals(
            0,
            fitHeightTileLayout(
                iw = 750f, ih = 253f, dstW = -5f, dstH = 241f, contentInset = 1f,
            )!!.count,
        )
    }

    @Test
    fun `引导环内缩量折叠 - navBgContentInsetPx 三分支`() {
        // fix-round1 F-1：npTc 在场性即「环已剥」元数据——
        // ① .9.png + spec 在场（aapt 成品，位图无环）→ 0（主修复面：
        //    真包 nav_bg 即此形态，旧口径误剥 1px 冠/底）
        assertEquals(0f, navBgContentInsetPx(isNinePatch = true, specPresent = true))
        // ② .9.png + spec 缺席（raw 原件，四缘 1px 引导环在位）→ 1px
        assertEquals(1f, navBgContentInsetPx(isNinePatch = true, specPresent = false))
        // ③ 非 .9.png（spec 在场性无关）→ 0
        assertEquals(0f, navBgContentInsetPx(isNinePatch = false, specPresent = true))
        assertEquals(0f, navBgContentInsetPx(isNinePatch = false, specPresent = false))
    }

    @Test
    fun `无引导环整除覆盖与越界进一 - inset=0`() {
        // iw=100、ih=50、dstH=100 → s=2；inset=0 时 cw=iw → step=200
        //（内容框步进退化为整图步进）；dstW=400 → 恰 2 tile
        val l = fitHeightTileLayout(
            iw = 100f, ih = 50f, dstW = 400f, dstH = 100f, contentInset = 0f,
        )
        assertNotNull(l)
        assertEquals(2f, l.scale)
        assertEquals(200f, l.step)
        assertEquals(2, l.count)
        // dstW+1 → 3 tile（末 tile 越界部分交 clipRect/clipToBounds）
        assertEquals(
            3,
            fitHeightTileLayout(
                iw = 100f, ih = 50f, dstW = 401f, dstH = 100f, contentInset = 0f,
            )!!.count,
        )
    }

    @Test
    fun `退化输入 - 非有限或非正内容框回 null`() {
        // 内禀非有限 → null（回落 painter.draw(size)，drawDecorCover 兜底同语义）
        assertNull(fitHeightTileLayout(Float.NaN, 50f, 400f, 100f, 0f))
        assertNull(fitHeightTileLayout(100f, Float.POSITIVE_INFINITY, 400f, 100f, 0f))
        // 内容框非正（引导环内缩吃掉整宽/整高）→ null
        assertNull(fitHeightTileLayout(100f, 2f, 400f, 100f, 1f))
        assertNull(fitHeightTileLayout(2f, 50f, 400f, 100f, 1f))
        // dst 非有限/scale 非正 → null
        assertNull(fitHeightTileLayout(100f, 50f, Float.NaN, 100f, 0f))
        assertNull(fitHeightTileLayout(100f, 50f, Float.POSITIVE_INFINITY, 100f, 0f))
        assertNull(fitHeightTileLayout(100f, 50f, 400f, 0f, 0f))
        assertNull(fitHeightTileLayout(100f, 50f, 400f, -10f, 0f))
        assertNull(fitHeightTileLayout(100f, 50f, 400f, Float.POSITIVE_INFINITY, 0f))
    }

    @Test
    fun `tile 数上限 - 超 64 封顶不爆炸`() {
        // iw=1、ih=1、dstH=10 → s=10、cw=1、step=10；dstW=10000 → 精确需
        // 1000 → 封顶 64（F-3 登记：封顶后右尾透出列底，优雅退化不崩）
        val l = fitHeightTileLayout(
            iw = 1f, ih = 1f, dstW = 10000f, dstH = 10f, contentInset = 0f,
        )
        assertNotNull(l)
        assertEquals(64, l.count)
    }

    @Test
    fun `零宽与负宽 dst - count 钳 0 一笔不画`() {
        val l = fitHeightTileLayout(
            iw = 100f, ih = 50f, dstW = 0f, dstH = 100f, contentInset = 0f,
        )
        assertNotNull(l)
        assertEquals(0, l.count)
        // 微负宽度同钳 0（ceil 负值 → coerceIn 下限）
        assertEquals(
            0,
            fitHeightTileLayout(
                iw = 100f, ih = 50f, dstW = -5f, dstH = 100f, contentInset = 0f,
            )!!.count,
        )
    }

    @Test
    fun `decorTabIconWidthDp - 整格立绘定高 40 按内禀宽高比展宽`() {
        // Kuromi 整格 120×100 @xhdpi（60×50dp 设计尺寸）：定高 40 → 宽 48；
        // 旧 28dp 方格 Fit 只得 28×23.3dp，角色不可读
        assertEquals(48f, decorTabIconWidthDp(120f, 100f), 1e-4f)
        // 正方源 → 正方槽；竖长源（如 90×120）→ 窄于定高
        assertEquals(40f, decorTabIconWidthDp(100f, 100f), 1e-4f)
        assertEquals(30f, decorTabIconWidthDp(90f, 120f), 1e-4f)
    }

    @Test
    fun `decorTabIconWidthDp - 退化内禀尺寸回落 40dp 正方`() {
        // Unspecified(NaN)/0/负/非有限内禀 → 正方保底不炸布局
        assertEquals(40f, decorTabIconWidthDp(0f, 100f), 1e-4f)
        assertEquals(40f, decorTabIconWidthDp(120f, 0f))
        assertEquals(40f, decorTabIconWidthDp(Float.NaN, 100f))
        assertEquals(40f, decorTabIconWidthDp(Float.POSITIVE_INFINITY, 1f))
        assertEquals(40f, decorTabIconWidthDp(-120f, -100f))
        // 有限但巨大宽高比 → 40·ratio 溢出 +Inf 同回落（钉结果有限性，非仅 ratio）
        assertEquals(40f, decorTabIconWidthDp(Float.MAX_VALUE, 1f))
    }
}
