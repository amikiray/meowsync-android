package io.github.aimkiray.meowsync.ui.adaptive

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * U-LAYOUT 自适应基础设施纯逻辑（[windowWidthClassOf] / [centeredSideInset] /
 * [centeredContentPadding] / [AdaptiveWidths]）：断点边界、居中留白、
 * 无界约束兜底与宽度 token 数值锁。
 */
class AdaptiveLayoutTest {

    @Test
    fun `windowWidthClassOf - 断点边界`() {
        // Material 断点：<600 Compact / <840 Medium / ≥840 Expanded
        assertEquals(WindowWidthClass.Compact, windowWidthClassOf(599.9f.dp))
        assertEquals(WindowWidthClass.Medium, windowWidthClassOf(600.dp))
        assertEquals(WindowWidthClass.Medium, windowWidthClassOf(839.9f.dp))
        assertEquals(WindowWidthClass.Expanded, windowWidthClassOf(840.dp))
        // Flip 内屏实测 ≈332dp → Compact；tab-p 800 → Medium；tab-l 1280 → Expanded
        assertEquals(WindowWidthClass.Compact, windowWidthClassOf(332.dp))
        assertEquals(WindowWidthClass.Medium, windowWidthClassOf(800.dp))
        assertEquals(WindowWidthClass.Expanded, windowWidthClassOf(1280.dp))
    }

    @Test
    fun `centeredSideInset - 宽于上限居中`() {
        // (1280 - 720) / 2 = 280
        assertEquals(280.dp, centeredSideInset(1280.dp, 720.dp))
        // Expanded 有 Rail 时容器宽 1280-88=1192：(1192 - 720) / 2 = 236
        assertEquals(236.dp, centeredSideInset(1192.dp, 720.dp))
    }

    @Test
    fun `centeredSideInset - 窄于或等于上限为 0`() {
        assertEquals(0.dp, centeredSideInset(400.dp, 720.dp))
        assertEquals(0.dp, centeredSideInset(720.dp, 720.dp))
    }

    @Test
    fun `centeredSideInset - 无界宽度为 0`() {
        assertEquals(0.dp, centeredSideInset(Dp.Infinity, 720.dp))
    }

    @Test
    fun `centeredContentPadding - 叠加原横向 padding`() {
        val pv = centeredContentPadding(1280.dp, 720.dp, horizontal = 16.dp, top = 4.dp, bottom = 24.dp)
        // 280 + 16 = 296
        assertEquals(296.dp, pv.calculateLeftPadding(LayoutDirection.Ltr))
        assertEquals(296.dp, pv.calculateRightPadding(LayoutDirection.Ltr))
        assertEquals(4.dp, pv.calculateTopPadding())
        assertEquals(24.dp, pv.calculateBottomPadding())
    }

    @Test
    fun `AdaptiveWidths - token 数值`() {
        assertEquals(720.dp, AdaptiveWidths.List)
        assertEquals(640.dp, AdaptiveWidths.Settings)
        assertEquals(480.dp, AdaptiveWidths.Form)
        assertEquals(640.dp, AdaptiveWidths.Text)
        assertEquals(560.dp, AdaptiveWidths.Snackbar)
        assertEquals(480.dp, AdaptiveWidths.NavBarItems)
        assertEquals(560.dp, AdaptiveWidths.QuickActions)
        assertEquals(560.dp, AdaptiveWidths.Player)
    }
}
