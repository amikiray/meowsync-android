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
    fun reflectionStrip_followsPaintedHeightForNonSquare() {
        // 128×72 landscape (16:9 inside a 128 dp max edge): strip 18, assembly 90.
        assertNear(18f, ipodReflectionHeight(72.dp).value)
        assertNear(90f, ipodReflectedAssemblyHeight(72.dp).value)
    }

    @Test
    fun fitCoverInMax_squareStaysSquare() {
        val (w, h) = ipodFitCoverInMax(128.dp, 100f, 100f)
        assertEquals(128.dp, w)
        assertEquals(128.dp, h)
    }

    @Test
    fun fitCoverInMax_landscapeUsesFullWidth() {
        val (w169, h169) = ipodFitCoverInMax(128.dp, 16f, 9f)
        assertEquals(128.dp, w169)
        assertNear(128f * 9f / 16f, h169.value)
        val (w43, h43) = ipodFitCoverInMax(128.dp, 4f, 3f)
        assertEquals(128.dp, w43)
        assertNear(128f * 3f / 4f, h43.value)
    }

    @Test
    fun fitCoverInMax_portraitUsesFullHeight() {
        val (w916, h916) = ipodFitCoverInMax(128.dp, 9f, 16f)
        assertEquals(128.dp, h916)
        assertNear(128f * 9f / 16f, w916.value)
        val (w23, h23) = ipodFitCoverInMax(128.dp, 2f, 3f)
        assertEquals(128.dp, h23)
        assertNear(128f * 2f / 3f, w23.value)
    }

    @Test
    fun fitCoverInMax_invalidSourceFallsBackToSquare() {
        val edge = 128.dp
        val invalid = listOf(
            0f to 100f,
            100f to 0f,
            -16f to 9f,
            16f to -9f,
            Float.NaN to 9f,
            16f to Float.NaN,
            Float.POSITIVE_INFINITY to 9f,
        )
        for ((srcW, srcH) in invalid) {
            val (w, h) = ipodFitCoverInMax(edge, srcW, srcH)
            assertEquals(edge, w)
            assertEquals(edge, h)
        }
    }

    @Test
    fun fitCoverInMax_clampsExtremeAspect() {
        val (wBanner, hBanner) = ipodFitCoverInMax(128.dp, 32f, 9f)
        assertEquals(128.dp, wBanner)
        assertNear(128f / 3f, hBanner.value)
        val (wTall, hTall) = ipodFitCoverInMax(128.dp, 1f, 9f)
        assertEquals(128.dp, hTall)
        assertNear(128f / 3f, wTall.value)
    }

    @Test
    fun fitCoverInMax_nonPositiveMaxEdgeIsZero() {
        assertEquals(0.dp to 0.dp, ipodFitCoverInMax(0.dp, 16f, 9f))
        assertEquals(0.dp to 0.dp, ipodFitCoverInMax((-8).dp, 16f, 9f))
    }

    @Test
    fun overlayGradient_matchesLightAndDarkLcdBackgrounds() {
        // Light LCD: 40%-white at the seam fading to opaque white at the bottom.
        assertEquals(Color(0x66FFFFFF), IpodReflectionOverlayTop)
        assertEquals(Color(0xFFFFFFFF), IpodReflectionOverlayBottom)
        val lightStops = ipodReflectionOverlayColors(IpodLightColors.background)
        assertEquals(2, lightStops.size)
        assertNear(1f, lightStops[0].red, tol = 0.001f)
        assertNear(1f, lightStops[0].green, tol = 0.001f)
        assertNear(1f, lightStops[0].blue, tol = 0.001f)
        assertNear(IPOD_REFLECTION_OVERLAY_TOP_ALPHA, lightStops[0].alpha, tol = 0.001f)
        assertEquals(Color(0xFFFFFFFF), lightStops[1])

        // Dark LCD (#121418): 40% dark background at the seam fading to opaque #FF121418.
        val darkBg = IpodDarkColors.background
        val darkStops = ipodReflectionOverlayColors(darkBg)
        assertEquals(2, darkStops.size)
        assertNear(darkBg.red, darkStops[0].red, tol = 0.001f)
        assertNear(darkBg.green, darkStops[0].green, tol = 0.001f)
        assertNear(darkBg.blue, darkStops[0].blue, tol = 0.001f)
        assertNear(IPOD_REFLECTION_OVERLAY_TOP_ALPHA, darkStops[0].alpha, tol = 0.001f)
        assertEquals(Color(0xFF121418), darkStops[1])
        assertEquals(1f, darkStops[1].alpha)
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
    fun coverPlaceholder_drawsOnlyWhenEnabledAndNotLoaded() {
        assertTrue(ipodCoverShouldDrawPlaceholder(showPlaceholder = true, imageLoaded = false))
        assertFalse(ipodCoverShouldDrawPlaceholder(showPlaceholder = true, imageLoaded = true))
        assertFalse(ipodCoverShouldDrawPlaceholder(showPlaceholder = false, imageLoaded = false))
        assertFalse(ipodCoverShouldDrawPlaceholder(showPlaceholder = false, imageLoaded = true))
    }

    @Test
    fun artworkBorderRect_hugsFittedBottomCenterBounds() {
        // Landscape 16:9 inside 160x160 square slot -> painted 160x90 pinned at bottom (top = 70).
        val landscape = requireNotNull(
            ipodArtworkBorderRect(160f, 160f, 1600f, 900f, imageLoaded = true, showPlaceholder = true),
        )
        assertNear(0f, landscape.left)
        assertNear(70f, landscape.top)
        assertNear(160f, landscape.right)
        assertNear(160f, landscape.bottom)

        // Portrait 1:2 inside 100x100 square slot -> painted 50x100 centered horizontally (left = 25).
        val portrait = requireNotNull(
            ipodArtworkBorderRect(100f, 100f, 500f, 1000f, imageLoaded = true, showPlaceholder = true),
        )
        assertNear(25f, portrait.left)
        assertNear(0f, portrait.top)
        assertNear(75f, portrait.right)
        assertNear(100f, portrait.bottom)

        // Unloaded with placeholder -> full box; unloaded without placeholder -> null (skip).
        val placeholderRect = requireNotNull(
            ipodArtworkBorderRect(100f, 100f, 1f, 1f, imageLoaded = false, showPlaceholder = true),
        )
        assertNear(0f, placeholderRect.left)
        assertNear(0f, placeholderRect.top)
        assertNear(100f, placeholderRect.right)
        assertNear(100f, placeholderRect.bottom)
        assertEquals(
            null,
            ipodArtworkBorderRect(100f, 100f, 1f, 1f, imageLoaded = false, showPlaceholder = false),
        )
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
