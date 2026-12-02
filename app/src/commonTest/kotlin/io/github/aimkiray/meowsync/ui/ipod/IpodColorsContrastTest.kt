package io.github.aimkiray.meowsync.ui.ipod

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import kotlin.test.Test
import kotlin.test.assertTrue

class IpodColorsContrastTest {
    @Test
    fun selectedForeground_meets_4_5_on_both_gradient_stops() {
        for (palette in listOf(IpodLightColors, IpodDarkColors)) {
            assertContrast(palette.selectedForeground, palette.selectedTop, 4.5f)
            assertContrast(palette.selectedForeground, palette.selectedBottom, 4.5f)
        }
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
