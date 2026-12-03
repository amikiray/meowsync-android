package io.github.aimkiray.meowsync.ui.ipod

import androidx.compose.ui.graphics.Color
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class IpodReflectionTest {
    @Test
    fun maskStops_matchExactUpstreamPositionsColorsAndAlphas() {
        assertEquals(3, IpodReflectionMaskStops.size)
        assertEquals(0f, IpodReflectionMaskStops[0].first)
        assertEquals(0.7f, IpodReflectionMaskStops[1].first)
        assertEquals(1f, IpodReflectionMaskStops[2].first)
        assertEquals(Color.Transparent, IpodReflectionMaskStops[0].second)
        assertEquals(Color.Transparent, IpodReflectionMaskStops[1].second)
        assertEquals(Color(0xFFF0F0F0).copy(alpha = 0.2f), IpodReflectionMaskStops[2].second)
        assertEquals(0f, IpodReflectionMaskStops[0].second.alpha)
        assertEquals(0f, IpodReflectionMaskStops[1].second.alpha)
        assertEquals(0.2f, IpodReflectionMaskStops[2].second.alpha)
    }

    @Test
    fun unflippedMask_isTransparentThroughSeventyPercent() {
        assertEquals(0f, ipodReflectionMaskAlpha(0f))
        assertEquals(0f, ipodReflectionMaskAlpha(0.35f))
        assertEquals(0f, ipodReflectionMaskAlpha(0.7f))
        assertEquals(0f, ipodReflectionMaskAlpha(-0.5f))
    }

    @Test
    fun unflippedMask_reachesExactlyPointTwoAtReplicaBottomAndNeverExceedsIt() {
        assertEquals(0.2f, ipodReflectionMaskAlpha(1f))
        assertNear(0.1f, ipodReflectionMaskAlpha(0.85f))
        assertTrue((0..100).all { step ->
            ipodReflectionMaskAlpha(step / 100f) <= 0.2f + 0.000001f
        })
    }

    @Test
    fun flippedScreenSpaceAlpha_isStrongestAtSeamAndZeroByThirtyPercent() {
        assertEquals(0.2f, ipodReflectionScreenAlpha(0f))
        listOf(0f, 0.05f, 0.15f, 0.29f).forEach { seamDistance ->
            assertNear(
                ipodReflectionMaskAlpha(1f - seamDistance),
                ipodReflectionScreenAlpha(seamDistance),
            )
        }
        assertNear(0.1f, ipodReflectionScreenAlpha(0.15f))
        assertNear(0.2f / 3f, ipodReflectionScreenAlpha(0.2f))
        assertEquals(0f, ipodReflectionScreenAlpha(0.3f))
        assertEquals(0f, ipodReflectionScreenAlpha(0.31f))
        assertEquals(0f, ipodReflectionScreenAlpha(1f))
    }

    @Test
    fun replicaGeometry_isFullHeightWithZeroGapAndNoLayoutContribution() {
        val geometry = ipodReflectionLayoutGeometry(sourceWidth = 384, sourceHeight = 256)

        assertEquals(384, geometry.reportedWidth)
        assertEquals(256, geometry.reportedHeight)
        assertEquals(0, geometry.replicaX)
        assertEquals(256, geometry.replicaY)
        assertEquals(384, geometry.replicaWidth)
        assertEquals(256, geometry.replicaHeight)
        assertEquals(0, geometry.replicaY - 256)
    }

    @Test
    fun maskStops_doNotContainAnyLcdBackgroundColor() {
        val lcdBackgrounds = listOf(IpodLightColors.background, IpodDarkColors.background)
        assertTrue(IpodReflectionMaskStops.none { (_, color) ->
            lcdBackgrounds.any { lcd ->
                color.red == lcd.red && color.green == lcd.green && color.blue == lcd.blue
            }
        })
    }

    @Test
    fun candidateErrorCorrelation_acceptsOnlyTheOwningRequestData() {
        assertTrue(ipodCoverCandidateErrorMatches("cover-a", "cover-a"))
        assertFalse(ipodCoverCandidateErrorMatches("cover-b", "cover-a"))
        assertFalse(ipodCoverCandidateErrorMatches(null, "cover-a"))
        assertFalse(ipodCoverCandidateErrorMatches("cover-a", null))
        assertTrue(ipodCoverCandidateErrorMatches(null, null))
    }

    private fun assertNear(expected: Float, actual: Float, tol: Float = 0.0001f) {
        assertTrue(abs(expected - actual) <= tol, "expected $expected ± $tol, got $actual")
    }
}
