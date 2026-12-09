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
    fun standardViewport_usesProportionalWheelAndClassicCenterRatio() {
        // 332x720 -> columnW = 300 dp, verticalRoom = 444 dp -> wheel = 300 * 0.76 = 228 dp.
        val layout = ipodShellLayout(332.dp, 720.dp)
        assertFalse(layout.compact)
        assertTrue(layout.showWheel)
        assertDpNear(layout.lcdHeight, 260.dp, 0.01.dp)
        assertDpNear(layout.wheelDiameter, 228.dp, 0.01.dp)
        assertDpNear(layout.selectDiameter, 228.dp * IpodCenterRatio, 0.01.dp)
        assertFitsColumn(layout)
    }

    @Test
    fun centerRatio_isConsistentAcrossWheelSizes() {
        assertNear(90f / 220f, ipodCenterRatio(280.dp))
        assertNear(90f / 220f, ipodCenterRatio(220.dp))
        assertNear(90f / 220f, ipodCenterRatio(176.dp))
        assertNear(0f, ipodCenterRatio(0.dp))
        assertDpNear(ipodWheelDiameter(402.dp, 370.dp, 502.dp), 280.dp, 0.01.dp)
        assertDpNear(ipodWheelDiameter(300.dp, 268.dp, 444.dp), 203.68.dp, 0.01.dp)
        assertDpNear(ipodWheelDiameter(240.dp, 208.dp, 444.dp), 176.dp, 0.01.dp)
        assertDpNear(ipodWheelDiameter(190.dp, 158.dp, 444.dp), 0.dp, 0.dp)
        // Tablet / wide viewports keep exact 220 dp virtual wheel (scaled by ipodShellScale).
        assertDpNear(ipodWheelDiameter(650.dp, 356.dp, 324.dp), 220.dp, 0.01.dp)
    }

    @Test
    fun smallWidth300_scalesWheelProportionallyAboveFloor() {
        // 300x720 -> columnW = 268 dp -> wheel = 268 * 0.76 = 203.68 dp.
        val layout = ipodShellLayout(300.dp, 720.dp)
        assertFalse(layout.compact)
        assertDpNear(layout.wheelDiameter, 203.68.dp, 0.01.dp)
        assertDpNear(layout.selectDiameter, 203.68.dp * IpodCenterRatio, 0.01.dp)
    }

    @Test
    fun narrow240_clampsToMinimumWheelFloor() {
        // 240x720 -> columnW = 208 dp -> 208 * 0.78 = 162.24 dp, clamped up to 176 dp floor.
        val layout = ipodShellLayout(240.dp, 720.dp)
        assertFalse(layout.compact)
        assertTrue(layout.showWheel)
        assertDpNear(layout.wheelDiameter, 176.dp, 0.01.dp)
        assertDpNear(layout.selectDiameter, 176.dp * IpodCenterRatio, 0.01.dp)
    }

    @Test
    fun widthBelowSmallWheel_isPhysicalCompactFallback() {
        val layout = ipodShellLayout(150.dp, 720.dp)
        assertTrue(layout.compact)
        assertFalse(layout.showWheel)
        assertDpNear(layout.wheelDiameter, 0.dp, 0.dp)
    }

    @Test
    fun foldCover_372x428_isCompactBecauseMinWheelCannotFitVertically() {
        val layout = ipodShellLayout(372.dp, 428.dp)
        assertTrue(layout.compact)
        assertFalse(layout.showWheel)
        assertDpNear(layout.lcdHeight, 260.dp, 0.01.dp)
        assertTrue(isIpodCompact(372.dp, 428.dp))
    }

    @Test
    fun verticalFitBoundary_exactlyLcdPlusMinWheelPlusTopMargin() {
        // usableHeight 452 -> column height 436 after the 16 dp top margin;
        // 260 LCD + 176 min wheel fits exactly.
        val layout = ipodShellLayout(450.dp, 452.dp)
        assertFalse(layout.compact)
        assertTrue(layout.showWheel)
        assertDpNear(layout.wheelDiameter, 176.dp, 0.01.dp)

        val shorter = ipodShellLayout(450.dp, 451.dp)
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

    @Test
    fun phone412x855_unscaledGenerousWheel() {
        val layout = ipodShellLayout(412.dp, 855.dp)
        assertNear(1f, layout.scale)
        assertFalse(layout.compact)
        assertTrue(layout.showWheel)
        assertDpNear(layout.lcdHeight, 260.dp, 0.01.dp)
        assertDpNear(layout.wheelDiameter, 280.dp, 0.01.dp)
        assertDpNear(layout.selectDiameter, 280.dp * IpodCenterRatio, 0.01.dp)
        assertFitsColumn(layout)
    }

    @Test
    fun iphone17Pro402x778_wheelFillsClassicProportion() {
        val layout = ipodShellLayout(402.dp, 778.dp)
        assertNear(1f, layout.scale)
        assertFalse(layout.compact)
        assertTrue(layout.showWheel)
        assertDpNear(layout.wheelDiameter, 280.dp, 0.01.dp)
        assertDpNear(layout.selectDiameter, 280.dp * IpodCenterRatio, 0.01.dp)
        assertFitsColumn(layout)
    }

    @Test
    fun y700PortraitFullscreen_scalesEdgeToEdgeWithoutLetterboxing() {
        // 1600x2560 px @ 394 dpi = 650x1040 dp; after 36 dp top cutout = 650x1004 dp usable.
        val usableW = 650.dp
        val usableH = 1004.dp
        val layout = ipodShellLayout(usableW, usableH)
        assertTrue(layout.scale > 1.6f, "expected scale > 1.6f, got ${layout.scale}")
        assertNear(1004f / 600f, layout.scale, 0.001f)
        val virtualW = usableW / layout.scale
        assertTrue(
            virtualW <= IpodFrameMaxWidth + IpodLcdMarginH * 2,
            "virtual width $virtualW exceeds body max ${IpodFrameMaxWidth + IpodLcdMarginH * 2}",
        )
        assertFalse(layout.compact)
        assertTrue(layout.showWheel)
        // Tablet virtual wheel stays unchanged at 220x90 dp (physically scaled by layout.scale).
        assertDpNear(layout.wheelDiameter, 220.dp, 0.01.dp)
        assertDpNear(layout.selectDiameter, 90.dp, 0.01.dp)
        assertTrue(layout.lcdHeight * layout.scale > 420.dp)
        assertTrue(layout.wheelDiameter * layout.scale > 350.dp)
        assertFitsColumn(layout)
    }

    @Test
    fun y700Landscape_capsVirtualBodyWidthCleanly() {
        val layout = ipodShellLayout(1040.dp, 614.dp)
        assertTrue(layout.scale > 1f, "expected scale > 1f, got ${layout.scale}")
        assertNear(614f / 600f, layout.scale, 0.001f)
        assertTrue(layout.columnWidth <= IpodFrameMaxWidth)
        assertFalse(layout.compact)
        assertTrue(layout.showWheel)
        assertFitsColumn(layout)
    }

    @Test
    fun tablet10InchPortrait_scalesOver2xEdgeToEdge() {
        val usableW = 800.dp
        val usableH = 1280.dp
        val layout = ipodShellLayout(usableW, usableH)
        assertTrue(layout.scale > 2f, "expected scale > 2f, got ${layout.scale}")
        assertNear(800f / 375f, layout.scale, 0.001f)
        val virtualW = usableW / layout.scale
        assertTrue(virtualW <= IpodFrameMaxWidth + IpodLcdMarginH * 2)
        assertFalse(layout.compact)
        assertTrue(layout.showWheel)
        assertFitsColumn(layout)
    }

    @Test
    fun tablet3to4Portrait_scalesOver1_6xEdgeToEdge() {
        val usableW = 768.dp
        val usableH = 1024.dp
        val layout = ipodShellLayout(usableW, usableH)
        assertTrue(layout.scale > 1.6f, "expected scale > 1.6f, got ${layout.scale}")
        assertNear(1024f / 600f, layout.scale, 0.001f)
        val virtualW = usableW / layout.scale
        assertTrue(virtualW <= IpodFrameMaxWidth + IpodLcdMarginH * 2)
        assertFalse(layout.compact)
        assertTrue(layout.showWheel)
        assertFitsColumn(layout)
    }

    @Test
    fun lcdImeAdjustment_scaledVirtualViewportWithCutoutTopInset() {
        // Y700 fullscreen: 1040 dp total height, 36 dp top cutout, scale = 1004 / 600.
        val scale = ipodShellScale(650.dp, 1004.dp)
        val virtualViewportH = 1040.dp / scale
        val virtualCutoutTop = 36.dp / scale

        val noOverlap = ipodLcdImeAdjustment(
            viewportHeight = virtualViewportH,
            systemBarTop = virtualCutoutTop,
            systemBarBottom = 0.dp,
            imeBottom = 320.dp / scale,
            lcdHeight = 260.dp,
            showWheel = true,
        )
        assertFalse(noOverlap.applyColumnImePadding)
        assertDpNear(noOverlap.imeOverlap, 0.dp, 0.01.dp)
        assertDpNear(noOverlap.effectiveLcdHeight, 260.dp, 0.01.dp)

        // Tall virtual IME reaching above LCD bottom (virtualCutoutTop + 16 + 260).
        val overlapping = ipodLcdImeAdjustment(
            viewportHeight = virtualViewportH,
            systemBarTop = virtualCutoutTop,
            systemBarBottom = 0.dp,
            imeBottom = 350.dp,
            lcdHeight = 260.dp,
            showWheel = true,
        )
        // lcdBottom = virtualCutoutTop + 16 + 260; imeTop = virtualViewportH - 350 = virtualCutoutTop + 600 - 350.
        // overlap = (16 + 260) - 250 = 26 dp.
        assertFalse(overlapping.applyColumnImePadding)
        assertDpNear(overlapping.imeOverlap, 26.dp, 0.05.dp)
        assertDpNear(overlapping.effectiveLcdHeight, 234.dp, 0.05.dp)
    }

    @Test
    fun frameSafeInsets_y700LandscapeLeftCutout_clearedByOuterLetterbox() {
        // Y700 landscape: 1040x650 dp total, 36 dp left cutout -> usable 1004x650 dp.
        val scale = ipodShellScale(1004.dp, 650.dp)
        val virtualW = 1040.dp / scale
        val virtualH = 650.dp / scale
        val virtualLeftCutout = 36.dp / scale

        val adjusted = ipodFrameSafeInsets(
            viewportWidth = virtualW,
            viewportHeight = virtualH,
            leftInset = virtualLeftCutout,
            topInset = 0.dp,
            rightInset = 0.dp,
            bottomInset = 0.dp,
        )
        // Outer horizontal letterbox (~239 dp per side) completely clears the left cutout.
        assertDpNear(adjusted.left, 0.dp, 0.001.dp)
        assertDpNear(adjusted.right, 0.dp, 0.001.dp)
        assertDpNear(adjusted.top, 0.dp, 0.001.dp)
        assertDpNear(adjusted.bottom, 0.dp, 0.001.dp)
    }

    @Test
    fun frameSafeInsets_y700PortraitTopCutout_preservedWithoutLetterbox() {
        // Y700 portrait fullscreen: 650x1040 dp total, 36 dp top cutout -> usable 650x1004 dp.
        val scale = ipodShellScale(650.dp, 1004.dp)
        val virtualW = 650.dp / scale
        val virtualH = 1040.dp / scale
        val virtualTopCutout = 36.dp / scale

        val adjusted = ipodFrameSafeInsets(
            viewportWidth = virtualW,
            viewportHeight = virtualH,
            leftInset = 0.dp,
            topInset = virtualTopCutout,
            rightInset = 0.dp,
            bottomInset = 0.dp,
        )
        assertDpNear(adjusted.top, virtualTopCutout, 0.001.dp)
        assertDpNear(adjusted.left, 0.dp, 0.001.dp)
        assertDpNear(adjusted.right, 0.dp, 0.001.dp)
        assertDpNear(adjusted.bottom, 0.dp, 0.001.dp)
    }

    @Test
    fun frameSafeInsets_partialHorizontalLetterbox_trimsOnlyCoveredPortion() {
        // viewportWidth = 500 dp, frameMaxWidth = 482 dp -> outerH = 9 dp on each side.
        val adjusted = ipodFrameSafeInsets(
            viewportWidth = 500.dp,
            viewportHeight = 600.dp,
            leftInset = 24.dp,
            topInset = 12.dp,
            rightInset = 6.dp,
            bottomInset = 16.dp,
        )
        assertDpNear(adjusted.left, 15.dp, 0.001.dp)
        assertDpNear(adjusted.right, 0.dp, 0.001.dp)
        assertDpNear(adjusted.top, 12.dp, 0.001.dp)
        assertDpNear(adjusted.bottom, 16.dp, 0.001.dp)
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
