package io.github.aimkiray.meowsync.ui.ipod

import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class IpodOverflowTest {

    @Test
    fun reducedMotion_disablesMarquee() {
        assertFalse(ipodOverflowIsMarquee(reducedMotion = true))
        assertTrue(ipodOverflowIsMarquee(reducedMotion = false))
    }

    @Test
    fun marqueeEnabledMatrix_gatesSelectedUnselectedAndReducedMotion() {
        assertTrue(ipodOverflowIsMarquee(reducedMotion = false, marqueeEnabled = true))
        assertFalse(ipodOverflowIsMarquee(reducedMotion = false, marqueeEnabled = false))
        assertFalse(ipodOverflowIsMarquee(reducedMotion = true, marqueeEnabled = true))
        assertFalse(ipodOverflowIsMarquee(reducedMotion = true, marqueeEnabled = false))
    }

    @Test
    fun marqueeOverflows_requiresPositiveContainerAndWiderText() {
        assertFalse(ipodMarqueeOverflows(textWidthPx = 0, containerWidthPx = 0))
        assertFalse(ipodMarqueeOverflows(textWidthPx = 120, containerWidthPx = 0))
        assertFalse(ipodMarqueeOverflows(textWidthPx = 120, containerWidthPx = -1))
        assertFalse(ipodMarqueeOverflows(textWidthPx = 80, containerWidthPx = 120))
        assertFalse(ipodMarqueeOverflows(textWidthPx = 120, containerWidthPx = 120))
        assertTrue(ipodMarqueeOverflows(textWidthPx = 121, containerWidthPx = 120))
    }

    @Test
    fun calmMarqueeClockAndFadeConstants_matchSpec() {
        assertEquals(22.dp, IpodMarqueeVelocity)
        assertEquals(1_500, IPOD_MARQUEE_INITIAL_DELAY_MS)
        assertEquals(3_000, IPOD_MARQUEE_REPEAT_DELAY_MS)
        assertEquals(36.dp, IpodMarqueeSpacing)
        assertEquals(6.dp, IpodMarqueeLeftFade)
        assertEquals(16.dp, IpodMarqueeRightFade)
    }
}
