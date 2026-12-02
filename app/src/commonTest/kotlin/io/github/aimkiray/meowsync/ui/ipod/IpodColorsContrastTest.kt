package io.github.aimkiray.meowsync.ui.ipod

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class IpodColorsContrastTest {
    @Test
    fun selectedAndStatus_matchClassiPodHex() {
        assertEquals(Color(0xFF3EABE3), IpodLightColors.selectedTop)
        assertEquals(Color(0xFF339CDD), IpodLightColors.selectedMiddle)
        assertEquals(Color(0xFF1584D3), IpodLightColors.selectedBottom)
        assertEquals(Color(0xFF9ADEF8), IpodLightColors.selectedBorderTop)
        assertEquals(Color(0xFF154E83), IpodLightColors.selectedBorderBottom)
        assertEquals(Color(0xFFFAFAFA), IpodLightColors.headerTop)
        assertEquals(Color(0xFFD1D1D1), IpodLightColors.headerMiddle)
        assertEquals(Color(0xFFABABAB), IpodLightColors.headerBottom)
        assertEquals(Color(0xFF6A6A6A), IpodLightColors.statusBarBorder)
        assertEquals(Color(0xFF3DC4F1), IpodLightColors.playbackIcon)
        assertEquals(Color.White, IpodLightColors.selectedForeground)
    }

    @Test
    fun error_meets_4_5_on_background() {
        for (palette in listOf(IpodLightColors, IpodDarkColors)) {
            assertContrast(palette.error, palette.background, 4.5f)
        }
    }

    private fun assertContrast(a: Color, b: Color, min: Float) {
        val ratio = contrastRatio(a, b)
        assertTrue(ratio >= min, "contrast $ratio < $min for $a on $b")
    }

    private fun contrastRatio(a: Color, b: Color): Float {
        val hi = maxOf(a.luminance(), b.luminance())
        val lo = minOf(a.luminance(), b.luminance())
        return (hi + 0.05f) / (lo + 0.05f)
    }
}
