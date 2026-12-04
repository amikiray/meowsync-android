package io.github.aimkiray.meowsync.feature.player

import io.github.aimkiray.meowsync.core.model.Track
import io.github.aimkiray.meowsync.core.playback.QueueItem
import io.github.aimkiray.meowsync.core.playback.QueueItemSourceType
import io.github.aimkiray.meowsync.core.playback.QueueSource
import io.github.aimkiray.meowsync.core.playback.QueueState
import kotlin.test.Test
import kotlin.test.assertEquals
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

    @Test
    fun queueItemToLazyIndex_accountsForAllPresentSectionHeaders() {
        val src = QueueSource(QueueItemSourceType.PLAYLIST, "p1", "P")
        val items = (1L..5L).map { id ->
            QueueItem(queueId = id, seq = id, track = Track(id = "t$id"), source = src)
        }
        val full = QueueState(
            items = items,
            currentIndex = 2,
            nextUpIds = setOf(4L),
        )
        // [hdr_prev(0), prev0(1), prev1(2), hdr_cur(3), cur(4), hdr_next(5), next0(6), hdr_main(7), main0(8)]
        assertEquals(1, queueItemToLazyIndex(full, 0))
        assertEquals(2, queueItemToLazyIndex(full, 1))
        assertEquals(4, queueItemToLazyIndex(full, 2))
        assertEquals(6, queueItemToLazyIndex(full, 3))
        assertEquals(8, queueItemToLazyIndex(full, 4))
        assertEquals(-1, queueItemToLazyIndex(full, -1))
        assertEquals(-1, queueItemToLazyIndex(full, 5))

        val curAndMain = QueueState(
            items = items.take(2),
            currentIndex = 0,
        )
        // [hdr_cur(0), cur(1), hdr_main(2), main0(3)]
        assertEquals(1, queueItemToLazyIndex(curAndMain, 0))
        assertEquals(3, queueItemToLazyIndex(curAndMain, 1))
    }
}
