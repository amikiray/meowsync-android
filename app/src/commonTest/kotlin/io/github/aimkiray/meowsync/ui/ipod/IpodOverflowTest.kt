package io.github.aimkiray.meowsync.ui.ipod

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class IpodOverflowTest {

    @Test
    fun reducedMotion_disablesMarquee() {
        assertFalse(ipodOverflowIsMarquee(reducedMotion = true))
        assertTrue(ipodOverflowIsMarquee(reducedMotion = false))
    }
}
