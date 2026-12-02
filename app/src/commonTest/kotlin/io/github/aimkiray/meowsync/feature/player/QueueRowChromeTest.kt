package io.github.aimkiray.meowsync.feature.player

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class QueueRowChromeTest {

    @Test
    fun lcdCurrentRow_usesSelectedBrushWhenCurrentAndNotDragging() {
        assertTrue(queueLcdCurrentSelected(isCurrent = true, dragging = false))
        assertFalse(queueLcdCurrentSelected(isCurrent = true, dragging = true))
        assertFalse(queueLcdCurrentSelected(isCurrent = false, dragging = false))
        assertFalse(queueLcdCurrentSelected(isCurrent = false, dragging = true))
    }
}
