package io.github.aimkiray.meowsync.ui.pixel

import io.github.aimkiray.meowsync.ui.components.nextDeltaChrome
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class Batch6PixelFixesTest {

    @Test
    fun `resolvePixelCornerMetrics - rejects empty or non-finite bounds and scales tight corners`() {
        assertNull(resolvePixelCornerMetrics(0f, 20f, steps = 2, stepPx = 4f))
        assertNull(resolvePixelCornerMetrics(20f, 0f, steps = 2, stepPx = 4f))
        assertNull(resolvePixelCornerMetrics(-4f, 10f, steps = 2, stepPx = 4f))
        assertNull(resolvePixelCornerMetrics(Float.NaN, 10f, steps = 2, stepPx = 4f))

        // Normal case: 2 * 4 = 8 <= min(40, 20)/2 = 10 -> effStep stays 4
        val normal = resolvePixelCornerMetrics(40f, 20f, steps = 2, stepPx = 4f)
        assertNotNull(normal)
        assertEquals(8f, normal.first)
        assertEquals(4f, normal.second)

        // Tight box: 3 * 6 = 18 > min(12, 20)/2 = 6 -> cap=6, effStep=2 (no bowtie overshoot)
        val tight = resolvePixelCornerMetrics(12f, 20f, steps = 3, stepPx = 6f)
        assertNotNull(tight)
        assertEquals(6f, tight.first)
        assertEquals(2f, tight.second)
    }

    @Test
    fun `PixelEffects and PixelTabIcons use structural equality`() {
        assertEquals(
            PixelEffects(scanlines = true, dither = false, reducedMotion = false),
            PixelEffects(scanlines = true, dither = false, reducedMotion = false),
        )
        assertNotEquals(
            PixelEffects(scanlines = true),
            PixelEffects(scanlines = false),
        )
        assertEquals(
            PixelTabIcons("/a.png", "/b.png"),
            PixelTabIcons("/a.png", "/b.png"),
        )
    }

    @Test
    fun `resolveSegments - guards zero and non-finite pitch without overflow`() {
        assertEquals(1, resolveSegments(widthPx = 96f, pitchPx = 0f, explicit = 0))
        assertEquals(1, resolveSegments(widthPx = 96f, pitchPx = -4f, explicit = 0))
        assertEquals(1, resolveSegments(widthPx = 0f, pitchPx = 8f, explicit = 0))
        assertEquals(1, resolveSegments(widthPx = Float.NaN, pitchPx = 8f, explicit = 0))
        assertEquals(12, resolveSegments(widthPx = 96f, pitchPx = 8f, explicit = 0))
        assertEquals(13, resolveSegments(widthPx = 97f, pitchPx = 8f, explicit = 0))
        assertEquals(5, resolveSegments(widthPx = 0f, pitchPx = 0f, explicit = 5))
    }

    @Test
    fun `decorTabIconWidthDp - caps extreme aspect ratios while preserving normal sizes`() {
        assertEquals(48f, decorTabIconWidthDp(120f, 100f), 1e-4f)
        assertEquals(120f, decorTabIconWidthDp(5000f, 10f), 1e-4f)
        assertEquals(40f, decorTabIconWidthDp(Float.MAX_VALUE, 1f), 1e-4f)
    }

    @Test
    fun `nextDeltaChrome - retains mounted chrome on STARTED pause and gates only new mounts`() {
        // Already mounted on home, dialog/split-screen drops lifecycle to STARTED -> stay mounted!
        assertEquals(
            true to false,
            nextDeltaChrome(applied = true to false, want = true to false, resumed = false),
        )
        assertEquals(
            false to true,
            nextDeltaChrome(applied = false to true, want = false to true, resumed = false),
        )
        // Split-screen resize while unfocused (STARTED) swaps TabBar <-> NavRail without hiding both
        assertEquals(
            false to true,
            nextDeltaChrome(applied = true to false, want = false to true, resumed = false),
        )
        assertEquals(
            true to false,
            nextDeltaChrome(applied = false to true, want = true to false, resumed = false),
        )
        // Route leaves home (!want) -> unmount immediately even while !resumed
        assertEquals(
            false to false,
            nextDeltaChrome(applied = true to false, want = false to false, resumed = false),
        )
        // Returning to home (!applied && want) -> wait for RESUMED before mounting
        assertEquals(
            false to false,
            nextDeltaChrome(applied = false to false, want = true to false, resumed = false),
        )
        assertEquals(
            true to false,
            nextDeltaChrome(applied = false to false, want = true to false, resumed = true),
        )
    }
}
