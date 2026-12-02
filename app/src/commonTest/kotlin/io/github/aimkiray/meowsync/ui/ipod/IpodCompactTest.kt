package io.github.aimkiray.meowsync.ui.ipod

import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class IpodCompactTest {
    @Test
    fun foldCover_372x428_isCompact() {
        assertTrue(isIpodCompact(372.dp, 428.dp))
    }

    @Test
    fun narrow_399x700_isCompact() {
        assertTrue(isIpodCompact(399.dp, 700.dp))
    }

    @Test
    fun short_450x519_isCompact() {
        assertTrue(isIpodCompact(450.dp, 519.dp))
    }

    @Test
    fun roomy_400x520_isNotCompact() {
        assertFalse(isIpodCompact(400.dp, 520.dp))
    }

    @Test
    fun wideButShort_isCompact() {
        // Accidental `&&` would treat a wide-but-short viewport as roomy.
        assertTrue(isIpodCompact(800.dp, 400.dp))
    }
}
