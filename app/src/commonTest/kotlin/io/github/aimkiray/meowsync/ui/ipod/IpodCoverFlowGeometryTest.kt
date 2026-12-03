package io.github.aimkiray.meowsync.ui.ipod

import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class IpodCoverFlowGeometryTest {
    @Test
    fun cameraAngleAndVisibility_matchUpstream() {
        assertEquals(70f, CoverFlowInactiveAngle)
        assertEquals(14, CoverFlowVisible)
        assertNear(500f / 128f, CoverFlowCameraMul)
        assertNear(500f, coverFlowCameraDistancePx(128f))
        assertEquals(250, CoverFlowInactiveAnimMs)
        assertEquals(300, CoverFlowActiveAnimMs)
        assertEquals(500, CoverFlowSelectedAnimMs)
        assertEquals(350, CoverFlowFadeAnimMs)
    }

    @Test
    fun inactiveOffsets_matchExactUpstreamLogicalUnitFormula() {
        val midpoint = 157.dp
        assertNear(183f, coverFlowOffsetX(1, midpoint).value)
        assertNear(231f, coverFlowOffsetX(2, midpoint).value)
        assertNear(15f, coverFlowOffsetX(-1, midpoint).value)
        assertNear(-33f, coverFlowOffsetX(-2, midpoint).value)
        assertNear(97f, coverFlowActiveX(midpoint).value)
        assertNear(
            48f,
            (coverFlowOffsetX(2, midpoint) - coverFlowOffsetX(1, midpoint)).value,
        )
        assertNear(
            -48f,
            (coverFlowOffsetX(-2, midpoint) - coverFlowOffsetX(-1, midpoint)).value,
        )
    }

    @Test
    fun activeCover_centeredCorrectly_atDensity3() {
        val density = 3f
        val viewportWidth = 320.dp
        val activeLeftPx = coverFlowLeftXPx(0, viewportWidth, Density(density))
        val artPx = CoverFlowArt.value * density
        val activeCenterPx = activeLeftPx.toFloat() + artPx / 2f

        // The regression was a physical-pixel midpoint (480 px at density 3)
        // fed into CSS-unit math: it put the left edge at 900 px instead of 300 px.
        assertEquals(300, activeLeftPx)
        assertEquals(100, coverFlowLeftXPx(0, viewportWidth, Density(1f)))
        // Upstream's `midpoint - 60` transform makes the 128 px cover's logical
        // center midpoint + 4 px; scaling must happen only after that dp math.
        assertNear((160f + 4f) * density, activeCenterPx)
        assertNear(164f, activeCenterPx / density)
    }

    @Test
    fun translateZ_isRepresentedAsPerspectiveScale() {
        assertNear(500f / 480f, coverFlowPerspectiveScale(20f))
        assertNear(500f / 565f, coverFlowPerspectiveScale(-65f))
        assertNear(
            1.1f * 500f / 565f,
            CoverFlowInactiveScaleBase * coverFlowPerspectiveScale(CoverFlowTranslateZInactive),
        )
    }

    @Test
    fun playingActiveLeftX_replacesActiveTransformX() {
        val viewportWidth = 320.dp
        // Playing active x is midpoint.x / 9 = 160/9, replacing midpoint - 60
        // entirely — the upstream playing transform has no active x term.
        assertNear(160f / 9f, coverFlowLeftXDp(0, viewportWidth, playingActive = true).value)
        assertNear(100f, coverFlowLeftXDp(0, viewportWidth, playingActive = false).value)
        // Nonactive covers never use the playing x, even while Playing.
        assertEquals(
            coverFlowLeftXDp(1, viewportWidth, playingActive = false),
            coverFlowLeftXDp(1, viewportWidth, playingActive = true),
        )
        assertEquals(
            coverFlowLeftXDp(-2, viewportWidth, playingActive = false),
            coverFlowLeftXDp(-2, viewportWidth, playingActive = true),
        )
    }

    private fun assertNear(expected: Float, actual: Float, tol: Float = 0.0001f) {
        assertTrue(abs(expected - actual) <= tol, "expected $expected ± $tol, got $actual")
    }
}
