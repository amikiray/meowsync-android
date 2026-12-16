package io.github.aimkiray.meowsync.ui.ipod

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.dp
import io.github.aimkiray.meowsync.core.data.SettingsRepository
import io.github.aimkiray.meowsync.ui.theme.normalizeIpodDeviceColor
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class IpodColorsContrastTest {
    @Test
    fun selectedAndStatus_matchClassiPodHex() {
        assertEquals(Color(0xFF3CB8FF), IpodLightColors.selectedTop)
        assertEquals(Color(0xFF347AB5), IpodLightColors.selectedBottom)
        assertEquals(Color(0xFFFEFFFF), IpodLightColors.headerTop)
        assertEquals(Color(0xFFB1B6B9), IpodLightColors.headerBottom)
        assertEquals(Color(0xFF7995A3), IpodLightColors.statusBarBorder)
        assertEquals(Color(0xFF646464), IpodLightColors.textSecondary)
        assertEquals(Color(0xFF3DC4F1), IpodLightColors.playbackIcon)
        assertEquals(Color.White, IpodLightColors.selectedForeground)
        assertEquals(Color(0xFFE3E3E3), IpodSilverChrome.bodyTop)
        assertEquals(Color(0xFFD6D6D6), IpodSilverChrome.bodyBottom)
        assertEquals(Color.White, IpodSilverChrome.wheel)
        assertEquals(Color(0xFFB9B9B9), IpodSilverChrome.controlBorder)
        assertEquals(Color(0xFFAFAFAF), IpodSilverChrome.icon)
        assertEquals(Color.White, IpodSilverChrome.control)
        assertEquals(Color(0xFFBFBFBF), IpodSilverChrome.wheelInnerTop)
        assertEquals(0f, IpodSilverChrome.noiseAlpha)
        assertEquals(Color(0xFF7D7C7D), IpodBlackChrome.bodyTop)
        assertEquals(Color(0xFF1E1E1E), IpodBlackChrome.bodyBottom)
        assertEquals(Color(0xFF2A2A2A), IpodBlackChrome.wheel)
        assertEquals(Color(0xFF1A1A1A), IpodBlackChrome.controlBorder)
        assertEquals(Color.White, IpodBlackChrome.icon)
        assertEquals(Color(0xFF7D7C7D), IpodBlackChrome.control)
        assertEquals(Color(0xFF323232), IpodBlackChrome.wheelInnerTop)
        assertEquals(0f, IpodBlackChrome.noiseAlpha)
    }

    @Test
    fun insetVignette_matchesCssHalfPlane() {
        assertEquals(38.4.dp, IpodInsetVignetteBlur)
        assertEquals(0.50f, IpodInsetShadowStops.first().second, 0.001f)
        assertTrue(IpodInsetShadowStops.last().second < 0.01f)
        val stops = ipodInsetGradientStops(Color(0xFF555555), 0.12f)
        assertEquals(0f, stops.first().first, 0.0001f)
        assertEquals(1f, stops.last().first, 0.0001f)
        assertEquals(0.50f, stops.first().second.alpha, 0.01f)
        assertEquals(0.50f, stops.last().second.alpha, 0.01f)
        for (i in 1 until stops.size) {
            assertTrue(stops[i].first > stops[i - 1].first, "stop $i")
        }
        val mid = stops.minBy { kotlin.math.abs(it.first - 0.5f) }
        assertEquals(0f, mid.second.alpha, 0.0001f)
        val scaled = ipodInsetGradientStops(Color(0xFF555555), 0.12f, alphaScale = 0.64f)
        assertEquals(0.32f, scaled.first().second.alpha, 0.01f)
        assertEquals(0.32f, scaled.last().second.alpha, 0.01f)

        // Narrow viewport (edgeFrac = 0.5f): stops must remain strictly increasing and symmetric around 0.5f
        val narrow = ipodInsetGradientStops(Color(0xFF555555), 0.5f, alphaScale = 0.64f)
        for (i in 1 until narrow.size) {
            assertTrue(narrow[i].first > narrow[i - 1].first, "narrow stop $i")
        }
        assertTrue(narrow.none { it.first > 0.5f && it.second.alpha == 0f }, "no off-center zero-alpha dip")
    }

    @Test
    fun specialEditionChromes_mapDistinctPalettesAndDarkChassisFlags() {
        for (color in SettingsRepository.DEVICE_COLORS) {
            assertEquals(color, normalizeIpodDeviceColor(color))
        }
        assertEquals(SettingsRepository.DEFAULT_DEVICE_COLOR, normalizeIpodDeviceColor("gold"))

        assertEquals(IpodU2Chrome, ipodDeviceChrome("u2"))
        assertEquals(IpodSakuraChrome, ipodDeviceChrome("sakura"))
        assertEquals(IpodBlackPinkChrome, ipodDeviceChrome("black_pink"))
        assertEquals(IpodRedWheelChrome, ipodDeviceChrome("red_wheel"))
        assertEquals(IpodSilverChrome, ipodDeviceChrome("unknown"))

        assertTrue(IpodU2Chrome.isDarkChassis)
        assertTrue(IpodBlackPinkChrome.isDarkChassis)
        assertTrue(!IpodSakuraChrome.isDarkChassis)
        assertTrue(!IpodRedWheelChrome.isDarkChassis)
        assertTrue(ipodSystemBarDark("u2", 400.dp, 800.dp))
        assertTrue(ipodSystemBarDark("black_pink", 400.dp, 800.dp))
        assertTrue(!ipodSystemBarDark("sakura", 400.dp, 800.dp))
        assertTrue(!ipodSystemBarDark("red_wheel", 400.dp, 800.dp))
        // Two-tone special editions separate wheel outer border from center-button rim
        assertTrue(IpodU2Chrome.wheelBorder != IpodU2Chrome.controlBorder)
        assertTrue(IpodBlackPinkChrome.wheelBorder != IpodBlackPinkChrome.controlBorder)
        assertTrue(IpodRedWheelChrome.wheelBorder != IpodRedWheelChrome.controlBorder)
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
