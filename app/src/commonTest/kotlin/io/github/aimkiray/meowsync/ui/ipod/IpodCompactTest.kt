package io.github.aimkiray.meowsync.ui.ipod

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class IpodCompactTest {
    @Test
    fun mixFlip_332x720_fullWheel() {
        val layout = ipodShellLayout(332.dp, 720.dp)
        assertFalse(layout.compact)
        assertTrue(layout.showWheel)
        assertDpNear(layout.lcdHeight, 260.dp, 0.5.dp)
        assertDpNear(layout.wheelDiameter, 203.dp, 1.dp)
        assertDpNear(layout.selectDiameter, 72.dp, 1.dp)
        assertFitsColumn(layout)
    }

    @Test
    fun foldCover_372x428_isCompact() {
        val layout = ipodShellLayout(372.dp, 428.dp)
        assertTrue(layout.compact)
        assertFalse(layout.showWheel)
        assertDpNear(layout.lcdHeight, 260.dp, 0.5.dp)
        assertDpNear(layout.wheelDiameter, 0.dp, 0.dp)
        assertTrue(isIpodCompact(372.dp, 428.dp))
    }

    @Test
    fun narrow_399x700_isFull_noLegacyWidthCutoff() {
        val layout = ipodShellLayout(399.dp, 700.dp)
        assertFalse(layout.compact)
        assertTrue(layout.showWheel)
        assertFitsColumn(layout)
    }

    @Test
    fun short_450x519_isCompact() {
        val layout = ipodShellLayout(450.dp, 519.dp)
        assertTrue(layout.compact)
        assertFalse(layout.showWheel)
        assertTrue(isIpodCompact(450.dp, 519.dp))
    }

    @Test
    fun roomy_400x520_fullMinWheel() {
        val layout = ipodShellLayout(400.dp, 520.dp)
        assertFalse(layout.compact)
        assertTrue(layout.showWheel)
        assertDpNear(layout.wheelDiameter, 202.dp, 0.5.dp)
        assertTrue(layout.selectDiameter >= 48.dp)
        assertFitsColumn(layout)
        val side = (layout.wheelDiameter - layout.selectDiameter) / 2
        assertTrue(side >= 48.dp - 1.dp, "side target $side")
        assertFalse(isIpodCompact(400.dp, 520.dp))
    }

    @Test
    fun wideButShort_isCompact() {
        val layout = ipodShellLayout(800.dp, 400.dp)
        assertTrue(layout.compact)
        assertFalse(layout.showWheel)
        assertTrue(isIpodCompact(800.dp, 400.dp))
    }

    @Test
    fun narrow_240x720_compactTooNarrowForTargets() {
        val layout = ipodShellLayout(240.dp, 720.dp)
        assertTrue(layout.compact)
        assertFalse(layout.showWheel)
        assertTrue(layout.wheelDiameter == 0.dp)
    }

    @Test
    fun short_332x300_lcdBoundedNoNegative() {
        val layout = ipodShellLayout(332.dp, 300.dp)
        assertTrue(layout.compact)
        assertFalse(layout.showWheel)
        assertTrue(layout.lcdHeight <= 250.dp)
        assertTrue(layout.lcdHeight >= 0.dp)
        assertTrue(layout.columnWidth >= 0.dp)
        assertTrue(layout.columnHeight >= 0.dp)
        assertTrue(layout.wheelDiameter >= 0.dp)
        assertTrue(layout.selectDiameter >= 0.dp)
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
        assertTrue(layout.wheelDiameter >= 0.dp)
        assertFalse(layout.showWheel)
    }

    private fun assertFitsColumn(layout: IpodShellLayout) {
        assertTrue(layout.showWheel)
        val used = layout.lcdHeight + layout.wheelDiameter + IpodMinGap
        assertTrue(
            used <= layout.columnHeight + 0.5.dp,
            "LCD+wheel+gap $used > column ${layout.columnHeight}",
        )
    }

    private fun assertDpNear(actual: Dp, expected: Dp, tol: Dp) {
        val delta = abs(actual.value - expected.value)
        assertTrue(
            delta <= tol.value + 0.0001f,
            "expected $expected ± $tol, got $actual",
        )
    }
}
