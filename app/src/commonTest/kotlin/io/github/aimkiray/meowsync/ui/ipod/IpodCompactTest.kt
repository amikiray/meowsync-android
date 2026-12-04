package io.github.aimkiray.meowsync.ui.ipod

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class IpodCompactTest {
    @Test
    fun standardViewport_usesFixed220x90Wheel() {
        val layout = ipodShellLayout(332.dp, 720.dp)
        assertFalse(layout.compact)
        assertTrue(layout.showWheel)
        assertDpNear(layout.lcdHeight, 260.dp, 0.01.dp)
        assertDpNear(layout.wheelDiameter, 220.dp, 0.01.dp)
        assertDpNear(layout.selectDiameter, 90.dp, 0.01.dp)
        assertFitsColumn(layout)
    }

    @Test
    fun centerRatio_isExactForNormalAndSmallWheels() {
        assertNear(90f / 220f, ipodCenterRatio(220.dp))
        assertNear(90f / 176f, ipodCenterRatio(176.dp))
        assertEquals(220.dp, ipodWheelDiameter(301.dp))
        assertEquals(176.dp, ipodWheelDiameter(300.dp))
    }

    @Test
    fun smallWidthBreakpoint_usesFixed176WheelButFixed90Center() {
        val layout = ipodShellLayout(300.dp, 720.dp)
        assertFalse(layout.compact)
        assertDpNear(layout.wheelDiameter, 176.dp, 0.01.dp)
        assertDpNear(layout.selectDiameter, 90.dp, 0.01.dp)
    }

    @Test
    fun narrow240_stillFitsSmallFixedWheel() {
        val layout = ipodShellLayout(240.dp, 720.dp)
        assertFalse(layout.compact)
        assertTrue(layout.showWheel)
        assertDpNear(layout.wheelDiameter, 176.dp, 0.01.dp)
    }

    @Test
    fun widthBelowSmallWheel_isPhysicalCompactFallback() {
        val layout = ipodShellLayout(150.dp, 720.dp)
        assertTrue(layout.compact)
        assertFalse(layout.showWheel)
        assertDpNear(layout.wheelDiameter, 0.dp, 0.dp)
    }

    @Test
    fun foldCover_372x428_isCompactBecauseFixedWheelCannotFitVertically() {
        val layout = ipodShellLayout(372.dp, 428.dp)
        assertTrue(layout.compact)
        assertFalse(layout.showWheel)
        assertDpNear(layout.lcdHeight, 260.dp, 0.01.dp)
        assertTrue(isIpodCompact(372.dp, 428.dp))
    }

    @Test
    fun verticalFitBoundary_exactlyLcdPlusWheelPlusTopMargin() {
        // usableHeight 496 → column height 480 after the 16 dp top margin;
        // 260 LCD + 220 wheel fits exactly.
        val layout = ipodShellLayout(450.dp, 496.dp)
        assertFalse(layout.compact)
        assertTrue(layout.showWheel)
        assertDpNear(layout.wheelDiameter, 220.dp, 0.01.dp)

        val shorter = ipodShellLayout(450.dp, 495.dp)
        assertTrue(shorter.compact)
        assertFalse(shorter.showWheel)
    }

    @Test
    fun narrow399_isFull_noLegacyWidthCutoff() {
        val layout = ipodShellLayout(399.dp, 700.dp)
        assertFalse(layout.compact)
        assertTrue(layout.showWheel)
        assertFitsColumn(layout)
    }

    @Test
    fun wideButShort_isCompact() {
        val layout = ipodShellLayout(800.dp, 400.dp)
        assertTrue(layout.compact)
        assertFalse(layout.showWheel)
    }

    @Test
    fun short_332x300_lcdBoundedNoNegative() {
        val layout = ipodShellLayout(332.dp, 300.dp)
        assertTrue(layout.compact)
        assertFalse(layout.showWheel)
        assertDpNear(layout.lcdHeight, 260.dp, 0.01.dp)
        assertTrue(layout.columnWidth >= 0.dp)
        assertTrue(layout.columnHeight >= 0.dp)
    }

    @Test
    fun columnCaps_doNotExceed_450x960() {
        val layout = ipodShellLayout(2000.dp, 3000.dp)
        assertTrue(layout.columnWidth <= 450.dp)
        assertTrue(layout.columnHeight <= 960.dp)
        assertTrue(layout.showWheel)
        assertFitsColumn(layout)
    }

    @Test
    fun nonPositiveViewport_isNoDraw() {
        val layout = ipodShellLayout((-10).dp, 0.dp)
        assertTrue(layout.columnWidth >= 0.dp)
        assertTrue(layout.columnHeight >= 0.dp)
        assertTrue(layout.lcdHeight >= 0.dp)
        assertFalse(layout.showWheel)
    }

    @Test
    fun lcdImeAdjustment_compactFoldCover372x428_liftsAndCapsLcdAboveKeyboard() {
        val closed = ipodLcdImeAdjustment(
            viewportHeight = 428.dp,
            systemBarTop = 24.dp,
            systemBarBottom = 16.dp,
            imeBottom = 0.dp,
            lcdHeight = 260.dp,
            showWheel = false,
        )
        assertTrue(closed.applyColumnImePadding)
        assertDpNear(closed.effectiveLcdHeight, 260.dp, 0.01.dp)
        assertDpNear(closed.imeOverlap, 0.dp, 0.01.dp)

        val open = ipodLcdImeAdjustment(
            viewportHeight = 428.dp,
            systemBarTop = 24.dp,
            systemBarBottom = 16.dp,
            imeBottom = 220.dp,
            lcdHeight = 260.dp,
            showWheel = false,
        )
        // 428 - 24 (status) - 16 (top margin) - 220 (IME) = 168 dp unobstructed slot.
        assertTrue(open.applyColumnImePadding)
        assertDpNear(open.effectiveLcdHeight, 168.dp, 0.01.dp)
        assertDpNear(open.imeOverlap, 92.dp, 0.01.dp)
    }

    @Test
    fun lcdImeAdjustment_compactLandscape800x400_capsLcdToUnobstructedHeight() {
        val open = ipodLcdImeAdjustment(
            viewportHeight = 400.dp,
            systemBarTop = 24.dp,
            systemBarBottom = 16.dp,
            imeBottom = 220.dp,
            lcdHeight = 260.dp,
            showWheel = false,
        )
        // 400 - 24 - 16 - 220 = 140 dp unobstructed slot above IME.
        assertTrue(open.applyColumnImePadding)
        assertDpNear(open.effectiveLcdHeight, 140.dp, 0.01.dp)
        assertDpNear(open.imeOverlap, 120.dp, 0.01.dp)
    }

    @Test
    fun lcdImeAdjustment_tallPortrait412x915_zeroOverlapKeepsWheelStationary() {
        val open = ipodLcdImeAdjustment(
            viewportHeight = 915.dp,
            systemBarTop = 32.dp,
            systemBarBottom = 24.dp,
            imeBottom = 300.dp,
            lcdHeight = 260.dp,
            showWheel = true,
        )
        // lcdBottom = 32 + 16 + 260 = 308 dp; imeTop = 915 - 300 = 615 dp -> 0 overlap.
        assertFalse(open.applyColumnImePadding)
        assertDpNear(open.imeOverlap, 0.dp, 0.01.dp)
        assertDpNear(open.effectiveLcdHeight, 260.dp, 0.01.dp)
    }

    @Test
    fun lcdImeAdjustment_shortShowWheelWindow_trimsOnlyActualOverlap() {
        val open = ipodLcdImeAdjustment(
            viewportHeight = 540.dp,
            systemBarTop = 24.dp,
            systemBarBottom = 16.dp,
            imeBottom = 280.dp,
            lcdHeight = 260.dp,
            showWheel = true,
        )
        // lcdBottom = 24 + 16 + 260 = 300 dp; imeTop = 540 - 280 = 260 dp -> 40 dp overlap.
        assertFalse(open.applyColumnImePadding)
        assertDpNear(open.imeOverlap, 40.dp, 0.01.dp)
        assertDpNear(open.effectiveLcdHeight, 220.dp, 0.01.dp)
    }

    private fun assertFitsColumn(layout: IpodShellLayout) {
        assertTrue(layout.showWheel)
        val used = layout.lcdHeight + layout.wheelDiameter
        assertTrue(
            used <= layout.columnHeight + 0.01.dp,
            "fixed LCD+wheel $used > column ${layout.columnHeight}",
        )
    }

    private fun assertDpNear(actual: Dp, expected: Dp, tol: Dp) {
        val delta = abs(actual.value - expected.value)
        assertTrue(delta <= tol.value + 0.0001f, "expected $expected ± $tol, got $actual")
    }

    private fun assertNear(expected: Float, actual: Float, tol: Float = 0.0001f) {
        assertTrue(abs(expected - actual) <= tol, "expected $expected ± $tol, got $actual")
    }
}
