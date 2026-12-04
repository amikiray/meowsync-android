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
    fun menuAndMediaRowHeights_matchClassiPod() {
        assertEquals(20.dp, IpodStatusBarHeight)
        assertEquals(26.67.dp, IpodMenuRowHeight)
        assertEquals(48.dp, IpodMediaRowHeight)
        assertEquals(IpodMenuRowHeight, IpodLcdRowMinHeight)
        assertEquals(260.dp, IpodLcdHeight)
        assertEquals(4.dp, IpodLcdBezel)
        assertEquals(24.dp, IpodSplitPreviewShadowWidth)
        assertEquals(252.dp, kenBurnsSquareSide(252.dp))
        assertEquals(110.dp, kenBurnsUnderMenu(142.dp, 252.dp))
        assertEquals(0.dp, kenBurnsUnderMenu(252.dp, 252.dp))
        assertEquals(0.50f, IpodSplitPreviewShadowStops.first().second.alpha, 0.003f)
        assertEquals(0f, IpodSplitPreviewShadowStops.last().second.alpha, 0.001f)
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
    fun startupSurface_failureShowsImmediately_evenIfChromeUnresolved() {
        val failure = Any()
        assertEquals(
            StartupSurface.Failure,
            startupSurface(failure, chromeResolved = false, failure = failure),
        )
        assertEquals(
            StartupSurface.Failure,
            startupSurface(failure, chromeResolved = true, failure = failure),
        )
        assertEquals(
            StartupSurface.Loading,
            startupSurface(null, chromeResolved = false, failure = failure),
        )
        assertEquals(
            StartupSurface.Loading,
            startupSurface("login", chromeResolved = false, failure = failure),
        )
        assertEquals(
            StartupSurface.Loading,
            startupSurface(null, chromeResolved = true, failure = failure),
        )
        assertEquals(
            StartupSurface.Scaffold,
            startupSurface("login", chromeResolved = true, failure = failure),
        )
        assertEquals(
            StartupSurface.Scaffold,
            startupSurface("onboarding", chromeResolved = true, failure = failure),
        )
    }

    @Test
    fun lcdGlyph_mapsPixelPlayToIpodPlay() {
        assertEquals(IpodIcons.Play, lcdGlyph(io.github.aimkiray.meowsync.ui.pixel.PixelIcons.Play))
        assertEquals(IpodIcons.Download, lcdGlyph(io.github.aimkiray.meowsync.ui.pixel.PixelIcons.Download))
        assertEquals(IpodIcons.Loader, lcdGlyph(io.github.aimkiray.meowsync.ui.pixel.PixelIcons.Loader))
    }
}
