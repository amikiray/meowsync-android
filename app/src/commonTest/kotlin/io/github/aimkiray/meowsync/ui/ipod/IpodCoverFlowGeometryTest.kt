package io.github.aimkiray.meowsync.ui.ipod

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
    fun inactiveOffsets_matchExactUpstreamFormula() {
        val midpoint = 157f
        assertNear(183f, coverFlowOffsetX(1, midpoint))
        assertNear(231f, coverFlowOffsetX(2, midpoint))
        assertNear(15f, coverFlowOffsetX(-1, midpoint))
        assertNear(-33f, coverFlowOffsetX(-2, midpoint))
        assertNear(97f, coverFlowActiveX(midpoint))
        assertNear(48f, coverFlowOffsetX(2, midpoint) - coverFlowOffsetX(1, midpoint))
        assertNear(-48f, coverFlowOffsetX(-2, midpoint) - coverFlowOffsetX(-1, midpoint))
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

    private fun assertNear(expected: Float, actual: Float, tol: Float = 0.0001f) {
        assertTrue(abs(expected - actual) <= tol, "expected $expected ± $tol, got $actual")
    }
}
