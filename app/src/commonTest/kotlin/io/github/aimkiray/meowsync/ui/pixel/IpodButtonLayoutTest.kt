package io.github.aimkiray.meowsync.ui.pixel

import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class IpodButtonLayoutTest {
    @Test
    fun mediumFillWidth_dropsIcon() {
        assertFalse(
            ipodButtonShowsIcon(hasIcon = true, size = PixelButtonSize.Medium, fillWidth = true),
        )
        assertEquals(8.dp, ipodButtonHorizontalPadding(PixelButtonSize.Medium, fillWidth = true))
    }

    @Test
    fun mediumNotFillWidth_keepsIcon() {
        assertTrue(
            ipodButtonShowsIcon(hasIcon = true, size = PixelButtonSize.Medium, fillWidth = false),
        )
        assertEquals(16.dp, ipodButtonHorizontalPadding(PixelButtonSize.Medium, fillWidth = false))
    }

    @Test
    fun hugeFillWidth_keepsIcon() {
        assertTrue(
            ipodButtonShowsIcon(hasIcon = true, size = PixelButtonSize.Huge, fillWidth = true),
        )
        assertEquals(16.dp, ipodButtonHorizontalPadding(PixelButtonSize.Huge, fillWidth = true))
    }

    @Test
    fun small_neverShowsIcon() {
        assertFalse(
            ipodButtonShowsIcon(hasIcon = true, size = PixelButtonSize.Small, fillWidth = false),
        )
        assertEquals(12.dp, ipodButtonHorizontalPadding(PixelButtonSize.Small, fillWidth = false))
    }

    @Test
    fun noIcon_staysHidden() {
        assertFalse(
            ipodButtonShowsIcon(hasIcon = false, size = PixelButtonSize.Large, fillWidth = false),
        )
    }
}
