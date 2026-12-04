package io.github.aimkiray.meowsync.ui.ipod

import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Classipod carousel geometry: every expectation is derived from the upstream
 * Dart sources (`cover_flow_carousel.dart`, `cover_flow_motion.dart`), not from
 * the retired tannerv web spec.
 */
class IpodCoverFlowGeometryTest {
    @Test
    fun specConstants_matchClassipod() {
        assertEquals(0.34f, CoverFlowWidthFraction)
        assertEquals(1.3f, CoverFlowHeightDivisor)
        assertEquals(4f, CoverFlowVisibleWindow)
        assertEquals(0.95f, CoverFlowRotationRadians)
        assertEquals(0.22f, CoverFlowScaleDrop)
        assertEquals(0.25f, CoverFlowOffsetNearFraction)
        assertEquals(0.085f, CoverFlowOffsetFarFraction)
        assertEquals(3f, CoverFlowOffsetFarRange)
        assertEquals(400, CoverFlowPageAnimMs)
    }

    @Test
    fun coverSize_isMinOfWidthAndHeightRules() {
        // Width-bound: 300 * 0.34 = 102 < 240 / 1.3 = 184.6
        assertNear(102f, coverFlowCoverSize(300.dp, 240.dp).value)
        // Height-bound: 600 * 0.34 = 204 > 240 / 1.3 = 184.6
        assertNear(240f / 1.3f, coverFlowCoverSize(600.dp, 240.dp).value)
    }

    @Test
    fun captionsStayInBoundsAtInnerColumnCap() {
        // 450 dp inner-column cap → carousel ~442×232. Assembly+captions must
        // fit so the 16sp/14sp lines are not clipped under the assembly.
        val width = 442.dp
        val height = 232.dp
        val reserve = coverFlowCaptionReserve()
        val cover = coverFlowFittedCoverSize(width, height, reserve)
        val assembly = ipodReflectedAssemblyHeight(cover)
        val top = coverFlowAssemblyTop(height, assembly, reserve)
        assertTrue(top >= 0.dp)
        assertTrue(top + assembly + reserve <= height + 0.01.dp)
        assertEquals(8.dp, CoverFlowCaptionGap)
        assertEquals(19.2.dp, CoverFlowCaptionTitleLine)
        assertEquals(16.8.dp, CoverFlowCaptionSubtitleLine)
    }

    @Test
    fun window_isStrictlyLessThanFour() {
        assertTrue(coverFlowInWindow(0f))
        assertTrue(coverFlowInWindow(3.99f))
        assertTrue(coverFlowInWindow(-3.99f))
        assertFalse(coverFlowInWindow(4f))
        assertFalse(coverFlowInWindow(-4f))
        assertFalse(coverFlowInWindow(5f))
    }

    @Test
    fun opacity_isOneInsideThreeAndFadesLinearlyToFour() {
        assertNear(1f, coverFlowOpacity(0f))
        assertNear(1f, coverFlowOpacity(1f))
        assertNear(1f, coverFlowOpacity(2.5f))
        assertNear(1f, coverFlowOpacity(3f))
        assertNear(0.5f, coverFlowOpacity(3.5f))
        assertNear(0.5f, coverFlowOpacity(-3.5f))
        assertNear(0f, coverFlowOpacity(4f))
        assertNear(0f, coverFlowOpacity(6f))
    }

    @Test
    fun scale_dropsTwentyTwoPercentOverFirstCoverThenHolds() {
        assertNear(1f, coverFlowScale(0f))
        assertNear(1f - 0.11f, coverFlowScale(0.5f))
        assertNear(0.78f, coverFlowScale(1f))
        assertNear(0.78f, coverFlowScale(2f))
        assertNear(0.78f, coverFlowScale(3.7f))
    }

    @Test
    fun rotation_clampsAtPlusMinus54Point431Degrees() {
        val maxDeg = (0.95 * 180.0 / kotlin.math.PI).toFloat()
        assertNear(54.431f, maxDeg, tol = 0.001f)
        assertNear(0f, coverFlowRotationY(0f))
        // Positive pos (right side) rotates negative in the established Compose
        // mirror convention (right edge receding).
        assertNear(-maxDeg, coverFlowRotationY(1f))
        assertNear(maxDeg, coverFlowRotationY(-1f))
        // Clamped: farther covers never over-rotate.
        assertNear(-maxDeg, coverFlowRotationY(3.5f))
        assertNear(maxDeg, coverFlowRotationY(-3.5f))
        // Fractional positions rotate linearly inside the first cover of travel.
        assertNear(-maxDeg / 2f, coverFlowRotationY(0.5f))
    }

    @Test
    fun offsetFraction_matchesUpstreamPiecewiseFormula() {
        assertNear(0f, coverFlowOffsetFraction(0f))
        assertNear(0.25f, coverFlowOffsetFraction(1f))
        assertNear(-0.25f, coverFlowOffsetFraction(-1f))
        assertNear(0.125f, coverFlowOffsetFraction(0.5f))
        // d = 2: 0.25 + 0.085 = 0.335
        assertNear(0.335f, coverFlowOffsetFraction(2f))
        // d = 3: 0.25 + 0.17 = 0.42
        assertNear(0.42f, coverFlowOffsetFraction(3f))
        // d = 4 clamps the far term at 3: 0.25 + 0.255 = 0.505
        assertNear(0.505f, coverFlowOffsetFraction(4f))
        assertNear(0.505f, coverFlowOffsetFraction(10f))
        assertNear(-0.505f, coverFlowOffsetFraction(-10f))
    }

    @Test
    fun offsetX_isProportionalToCarouselWidthNotCoverSize() {
        assertNear(75f, coverFlowOffsetX(1f, 300.dp).value)
        assertNear(100.5f, coverFlowOffsetX(2f, 300.dp).value)
        assertNear(150f, coverFlowOffsetX(1f, 600.dp).value)
        assertNear(-75f, coverFlowOffsetX(-1f, 300.dp).value)
    }

    @Test
    fun cameraDistance_isSizeOver25Point2() {
        // Derivation: effective pixel depth is 72x the Compose cameraDistance
        // value (RenderNode inch/pt camera math), and the Flutter perspective
        // divisor 0.35/sizePx means depth = sizePx / 0.35. Therefore
        // cameraDistance = sizePx / (0.35 * 72) = sizePx / 25.2.
        // Independent numeric pins computed by hand, not via the formula:
        // 280 / 25.2 = 11.111111..., 128 / 25.2 = 5.079365...
        assertNear(11.111111f, coverFlowCameraDistance(280f), tol = 0.0001f)
        assertNear(5.079365f, coverFlowCameraDistance(128f), tol = 0.0001f)
        // Degenerate sizes never produce a zero/negative camera distance.
        assertTrue(coverFlowCameraDistance(0f) > 0f)
    }

    @Test
    fun easeOutSine_isSineCurve() {
        assertNear(0f, CoverFlowEaseOutSine.transform(0f))
        assertNear(1f, CoverFlowEaseOutSine.transform(1f), tol = 0.0001f)
        assertNear(kotlin.math.sin(0.5 * kotlin.math.PI / 2).toFloat(), CoverFlowEaseOutSine.transform(0.5f))
    }

    @Test
    fun backsideGeometry_scalesWithCarouselNotCover() {
        // The panel is meowsync's own feature sized from the carousel: 85% of
        // carousel width and height. Independent numeric pins: 0.85 * 300 =
        // 255, 0.85 * 222 = 188.7.
        assertEquals(0.85f, CoverFlowBacksideWidthFraction)
        assertEquals(0.85f, CoverFlowBacksideHeightFraction)
        assertNear(255f, coverFlowBacksideWidth(300.dp).value, tol = 0.001f)
        assertNear(188.7f, coverFlowBacksideHeight(222.dp).value, tol = 0.001f)
        assertNear(170f, coverFlowBacksideWidth(200.dp).value, tol = 0.001f)
    }

    @Test
    fun playingCenterOffsetX_placesLeftEdgeAtMidpointOverNine() {
        // For width 300, cover 102: midpoint 150, left edge 150/9 = 16.67,
        // so center offset = 16.67 + 51 - 150 = -82.33.
        val offset = coverFlowPlayingCenterOffsetX(102.dp, 300.dp)
        assertNear(150f / 9f + 51f - 150f, offset.value)
    }

    @Test
    fun playingCoverSize_capsAssemblyInsideMetadataRow() {
        assertEquals(10.dp, CoverFlowPlayingVerticalPadding)
        // Standard 232dp carousel: 70% metadata row = (232 - 20) * 0.7 = 148.4dp,
        // rowCap = (148.4 - 20) / 1.25 = 102.72dp.
        assertNear(102.72f, coverFlowPlayingCoverSize(150.28.dp, 232.dp).value, tol = 0.001f)
        assertNear(102.72f, coverFlowPlayingCoverSize(132.6.dp, 232.dp).value, tol = 0.001f)
        // Width-bound 300x232 browse cover (102dp) stays below the 102.72dp cap.
        assertNear(102f, coverFlowPlayingCoverSize(102.dp, 232.dp).value, tol = 0.001f)
        // Compact 320x180: 70% metadata row = (180 - 20) * 0.7 = 112dp,
        // rowCap = (112 - 20) / 1.25 = 73.6dp.
        assertNear(73.6f, coverFlowPlayingCoverSize(108.8.dp, 180.dp).value, tol = 0.001f)
        // Degenerate heights clamp cleanly at 0.
        assertEquals(0.dp, coverFlowPlayingCoverSize(100.dp, 20.dp))
        assertEquals(0.dp, coverFlowPlayingCoverSize(100.dp, 0.dp))
    }

    @Test
    fun playingProjectedBounds_clearTopAndControlLaneAcrossViewports() {
        val viewports = listOf(
            442.dp to 232.dp,
            390.dp to 232.dp,
            300.dp to 232.dp,
            320.dp to 180.dp,
        )
        val rotRad = CoverFlowPlayingRotation * kotlin.math.PI / 180.0
        val sinRot = kotlin.math.sin(rotRad).toFloat()
        val cosRot = kotlin.math.cos(rotRad).toFloat()
        for ((w, h) in viewports) {
            val browseCover = coverFlowFittedCoverSize(w, h)
            val browseAssembly = ipodReflectedAssemblyHeight(browseCover)
            val assemblyTop = coverFlowAssemblyTop(h, browseAssembly)
            val playingCover = coverFlowPlayingCoverSize(browseCover, h)
            val playingAssembly = ipodReflectedAssemblyHeight(playingCover)
            val modeY = coverFlowPlayingOffsetY(assemblyTop, browseAssembly, h)
            val centerY = (assemblyTop + browseAssembly / 2f + modeY).value
            val metadataRowTop = CoverFlowPadTop.value
            val metadataRowBottom = metadataRowTop + (h.value - metadataRowTop) * 0.7f
            // RenderNode effective camera depth in dp-equivalent units:
            // 72 * cameraDistance(browseCover).
            val effectiveDepth = CoverFlowCameraInchPoints * coverFlowCameraDistance(browseCover.value)
            val nearZ = -(playingCover.value / 2f) * sinRot
            val nearScale = 1f / (1f + nearZ / effectiveDepth)
            val projectedHalfH = (playingAssembly.value / 2f) * nearScale
            val projectedTop = centerY - projectedHalfH
            val projectedBottom = centerY + projectedHalfH
            assertTrue(
                projectedTop >= 0f && projectedTop >= metadataRowTop,
                "viewport ${w}x$h projectedTop=$projectedTop must be >= $metadataRowTop",
            )
            assertTrue(
                projectedBottom < metadataRowBottom,
                "viewport ${w}x$h projectedBottom=$projectedBottom must be < $metadataRowBottom",
            )
            // Horizontal clearance: rotated +35° playing cover sits left of the
            // embedded Now Playing metadata column (8dp padding + playingCover + 12dp gap).
            val centerX = w.value / 2f + coverFlowPlayingCenterOffsetX(playingCover, w).value
            val farZ = (playingCover.value / 2f) * sinRot
            val farScale = 1f / (1f + farZ / effectiveDepth)
            val projectedLeft = centerX - (playingCover.value / 2f) * cosRot * nearScale
            val projectedRight = centerX + (playingCover.value / 2f) * cosRot * farScale
            val metadataStartX = 8f + playingCover.value + 12f
            assertTrue(
                projectedLeft >= 0f,
                "viewport ${w}x$h projectedLeft=$projectedLeft must be >= 0",
            )
            assertTrue(
                projectedRight < metadataStartX,
                "viewport ${w}x$h projectedRight=$projectedRight must clear metadataStartX=$metadataStartX",
            )
        }
    }

    private fun assertNear(expected: Float, actual: Float, tol: Float = 0.0001f) {
        assertTrue(abs(expected - actual) <= tol, "expected $expected ± $tol, got $actual")
    }
}
