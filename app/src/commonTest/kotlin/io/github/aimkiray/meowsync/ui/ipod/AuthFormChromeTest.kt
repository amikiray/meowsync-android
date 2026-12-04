package io.github.aimkiray.meowsync.ui.ipod

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AuthFormChromeTest {
    @Test
    fun compact_lcd310() {
        assertTrue(authFormCompact(310.dp))
    }

    @Test
    fun notCompact_pixel720() {
        assertFalse(authFormCompact(720.dp))
    }

    @Test
    fun compact_foldCover428() {
        assertTrue(authFormCompact(428.dp))
    }

    @Test
    fun compact_boundary() {
        assertTrue(authFormCompact(499.dp))
        assertFalse(authFormCompact(500.dp))
    }

    @Test
    fun statusBars_onlyOnPixel() {
        assertFalse(authFormAppliesStatusBarsPadding(ipodChrome = true))
        assertTrue(authFormAppliesStatusBarsPadding(ipodChrome = false))
    }

    @Test
    fun imePadding_onlyOnPixel() {
        assertFalse(authFormAppliesImePadding(ipodChrome = true))
        assertTrue(authFormAppliesImePadding(ipodChrome = false))
    }

    @Test
    fun verticalPadding_tightOnIpodCompact() {
        assertEquals(8.dp, authFormVerticalPadding(ipodChrome = true, compact = true))
        assertEquals(16.dp, authFormVerticalPadding(ipodChrome = true, compact = false))
        assertEquals(16.dp, authFormVerticalPadding(ipodChrome = false, compact = true))
        assertEquals(16.dp, authFormVerticalPadding(ipodChrome = false, compact = false))
    }

    @Test
    fun heroColor_pixelStaysPrimary_ipodUsesText() {
        val text = Color(0xFF111111)
        val primary = Color(0xFF7CFC4E)
        assertEquals(primary, authHeroColor(ipodChrome = false, text = text, primary = primary))
        assertEquals(text, authHeroColor(ipodChrome = true, text = text, primary = primary))
    }
}
