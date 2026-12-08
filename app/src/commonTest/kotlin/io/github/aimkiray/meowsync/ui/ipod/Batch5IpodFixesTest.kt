package io.github.aimkiray.meowsync.ui.ipod

import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

class Batch5IpodFixesTest {

    @Test
    fun `ipodShellLayout omits wheel when inner columnWidth is narrower than wheel diameter`() {
        // 190 dp viewport -> columnW = 190 - 32 = 158 dp < 176 dp small wheel: must be compact
        val narrow = ipodShellLayout(190.dp, 720.dp)
        assertTrue(narrow.compact)
        assertFalse(narrow.showWheel)
        assertEquals(0.dp, narrow.wheelDiameter)

        // 208 dp viewport -> columnW = 208 - 32 = 176 dp == 176 dp small wheel: fits cleanly
        val exact = ipodShellLayout(208.dp, 720.dp)
        assertFalse(exact.compact)
        assertTrue(exact.showWheel)
        assertEquals(176.dp, exact.wheelDiameter)
    }

    @Test
    fun `ipodShellScale guards NaN and infinite dimensions`() {
        assertEquals(1f, ipodShellScale(Float.NaN.dp, 600.dp))
        assertEquals(1f, ipodShellScale(600.dp, Float.NaN.dp))
        assertEquals(1f, ipodShellScale(Float.POSITIVE_INFINITY.dp, 600.dp))
        assertEquals(1f, ipodShellScale(800.dp, 0.dp))
    }

    @Test
    fun `ipodSystemBarDark uses light icons on letterboxed silver landscape tablet`() {
        // Portrait Y700 virtual viewport (375x600 dp): silver fills edge-to-edge -> dark icons
        assertFalse(ipodSystemBarDark("silver", 375.dp, 600.dp))
        // Landscape Y700 virtual viewport (960x600 dp): #000000 side letterbox -> light icons
        assertTrue(ipodSystemBarDark("silver", 960.dp, 600.dp))
        // Tall virtual viewport exceeding max chassis height: top #000000 letterbox -> light icons
        assertTrue(ipodSystemBarDark("silver", 400.dp, 1000.dp))
        // Black chassis always uses light icons
        assertTrue(ipodSystemBarDark("black", 375.dp, 600.dp))
    }

    @Test
    fun `IpodColors and IpodDeviceChrome cache brush instances`() {
        assertSame(IpodLightColors.headerBrush, IpodLightColors.headerBrush)
        assertSame(IpodLightColors.selectedBrush, IpodLightColors.selectedBrush)
        assertSame(IpodLightColors.progressBrush, IpodLightColors.progressBrush)
        assertSame(IpodSilverChrome.bodyBrush, IpodSilverChrome.bodyBrush)
        assertSame(IpodBlackChrome.innerButtonBrush, IpodBlackChrome.innerButtonBrush)
    }
}
