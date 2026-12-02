package io.github.aimkiray.meowsync.ui.ipod

import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AppScaffoldChromeTest {
    @Test
    fun ipodAuthAndHome_enableFrame_and_supplyIpod() {
        for (route in listOf("onboarding", "login", "home", null)) {
            assertTrue(ipodFrameEnabled(UiChrome.Ipod), "route=$route")
            assertEquals(UiChrome.Ipod, uiChromeForRoute(UiChrome.Ipod, route), "route=$route")
        }
    }

    @Test
    fun pixelAuthAndHome_unframed_pixel() {
        for (route in listOf("onboarding", "login", "home", null)) {
            assertFalse(ipodFrameEnabled(UiChrome.Pixel), "route=$route")
            assertEquals(UiChrome.Pixel, uiChromeForRoute(UiChrome.Pixel, route), "route=$route")
        }
    }

    @Test
    fun lcdRowMinHeight_isAtLeast48() {
        assertTrue(IpodLcdRowMinHeight >= 48.dp)
    }

    @Test
    fun startupReady_requiresDestinationAndResolvedChrome() {
        assertFalse(startupReady(null, false))
        assertFalse(startupReady("login", false))
        assertFalse(startupReady(null, true))
        assertTrue(startupReady("login", true))
        assertTrue(startupReady("onboarding", true))
    }

    @Test
    fun lcdGlyph_mapsPixelPlayToIpodPlay() {
        assertEquals(IpodIcons.Play, lcdGlyph(io.github.aimkiray.meowsync.ui.pixel.PixelIcons.Play))
        assertEquals(IpodIcons.Download, lcdGlyph(io.github.aimkiray.meowsync.ui.pixel.PixelIcons.Download))
        assertEquals(IpodIcons.Loader, lcdGlyph(io.github.aimkiray.meowsync.ui.pixel.PixelIcons.Loader))
    }
}
