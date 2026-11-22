package io.github.aimkiray.meowsync.core.playback

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class IosMediaRangeTest {
    @Test
    fun outstandingWindowUsesCurrentOffsetAndOriginalEnd() {
        assertEquals("bytes=130-149", IosMediaRange.from(100, 130, 50, false)?.header)
        assertEquals("bytes=130-", IosMediaRange.from(100, 130, 50, true)?.header)
        assertEquals(IosMediaRange(150, 150), IosMediaRange.from(100, 150, 50, false))
        assertNull(IosMediaRange.from(100, 151, 50, false))
        assertNull(IosMediaRange.from(100, 99, 50, false))
        assertNull(IosMediaRange.from(Long.MAX_VALUE, Long.MAX_VALUE, 1, false))
    }

    @Test
    fun partialResponseMustProveOffsetAndResourceLength() {
        val range = IosMediaRange(130, 150)
        fun partial(value: String, expected: Long = -1) = IosMediaResponse.parse(206, range, value, expected, false)
        assertEquals(IosMediaResponse(999, 20, true), partial("bytes 130-149/999", 20))
        assertEquals(IosMediaResponse(141, 11, true), partial("bytes 130-140/141", 11))
        assertNull(partial("bytes 100-149/999"))
        assertNull(partial("bytes 130-149/*"))
        assertNull(partial("bytes 130-149/149"))
        assertNull(partial("bytes 130-148/999"))
        assertNull(partial("bytes 130-149/999", 19))
    }

    @Test
    fun fullResponseOnlyStartsAtZeroAndUnsatisfiedRangeMustProveEof() {
        assertEquals(IosMediaResponse(2048, 2048, false),
            IosMediaResponse.parse(200, IosMediaRange(0, 1), null, 2048, false))
        assertNull(IosMediaResponse.parse(200, IosMediaRange(1, 2), null, 2048, true))
        assertNull(IosMediaResponse.parse(200, IosMediaRange(0, 1), null, -1, true))
        val eof = IosMediaResponse(7, 0, true, eof = true)
        assertEquals(eof, IosMediaResponse.parse(416, IosMediaRange(7, null), "bytes */7", 99, false))
        assertNull(IosMediaResponse.parse(416, IosMediaRange(6, null), "bytes */7", 99, false))
    }
}
