package io.github.aimkiray.meowsync.ui.ipod

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Classipod `album_reflective_art.dart` reflection spec. The tannerv
 * `-webkit-box-reflect` mask math (transparent stops, DstIn alpha, full-height
 * out-of-bounds replica) is deliberately gone; these tests pin the replacement.
 */
class IpodReflectionTest {
    @Test
    fun reflectionHeight_isExactlyQuarterOfCoverEdge() {
        assertEquals(0.25f, IPOD_REFLECTION_HEIGHT_FRACTION)
        assertNear(32f, ipodReflectionHeight(128.dp).value)
        assertNear(25.5f, ipodReflectionHeight(102.dp).value)
    }

    @Test
    fun assemblyHeight_isCoverPlusStripInBounds() {
        assertNear(160f, ipodReflectedAssemblyHeight(128.dp).value)
        assertNear(102f * 1.25f, ipodReflectedAssemblyHeight(102.dp).value)
    }

    @Test
    fun overlayGradient_isWhiteSeamFade() {
        // Upstream light-theme overlay: 40%-white at the seam (strip top)
        // fading to fully opaque white at the strip bottom, painted ON TOP of
        // the flipped copy — no DstIn mask anywhere.
        assertEquals(Color(0x66FFFFFF), IpodReflectionOverlayTop)
        assertEquals(Color(0xFFFFFFFF), IpodReflectionOverlayBottom)
        assertNear(0.4f, IpodReflectionOverlayTop.alpha, tol = 0.001f)
        assertEquals(1f, IpodReflectionOverlayBottom.alpha)
    }

    @Test
    fun reflectionFadeIn_is300ms() {
        assertEquals(300, IPOD_REFLECTION_FADE_MS)
    }

    @Test
    fun reflectionEaseIn_matchesFlutterCubic() {
        // Flutter Curves.easeIn = Cubic(0.42, 0.0, 1.0, 1.0): exact endpoints
        // and a strictly monotonic ease-in curve below the diagonal early on.
        assertNear(0f, IpodReflectionEaseIn.transform(0f), tol = 0.0001f)
        assertNear(1f, IpodReflectionEaseIn.transform(1f), tol = 0.0001f)
        assertTrue(IpodReflectionEaseIn.transform(0.5f) < 0.5f)
        var previous = -1f
        for (step in 0..100) {
            val value = IpodReflectionEaseIn.transform(step / 100f)
            assertTrue(value > previous, "easeIn must be monotonic")
            previous = value
        }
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
