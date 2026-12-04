package io.github.aimkiray.meowsync.ui.ipod

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import io.github.aimkiray.meowsync.core.network.SessionManager
import io.github.aimkiray.meowsync.ui.components.longMenuHomeAllowed
import io.github.aimkiray.meowsync.ui.pixel.ipodDestructiveHeaderForeground
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class IpodFidelityBehaviorTest {
    @Test
    fun nearestEdgeScrollDelta_onlyScrollsOccludedEdge() {
        assertNear(0f, nearestEdgeScrollDeltaPx(10f, 40f, 0f, 100f))
        assertNear(-5f, nearestEdgeScrollDeltaPx(-5f, 30f, 0f, 100f))
        assertNear(10f, nearestEdgeScrollDeltaPx(70f, 110f, 0f, 100f))
    }

    @Test
    fun nearestEdgeReveal_offscreenBelowAlignsToBottomAfterMaterialize() {
        // scrollToItem puts the row at the top (offset 0); nearest-edge for a
        // below-target then pushes it to the bottom edge of the viewport.
        assertNear(-80f, nearestEdgeRevealDeltaPx(0f, 20f, 0f, 100f, goingDown = true))
        assertNear(0f, nearestEdgeRevealDeltaPx(0f, 20f, 0f, 100f, goingDown = false))
    }

    @Test
    fun topInset_preventsStickyHeaderOcclusionOnUpwardReveal() {
        val topInset = 24
        val vpStart = effectiveViewportStartPx(viewportStartOffset = 0, topInsetPx = topInset)
        assertNear(24f, vpStart)
        assertNear(0f, effectiveViewportStartPx(0, -10))
        // Item sitting partially behind the 24px sticky header scrolls down by -14px to sit at y=24.
        assertNear(-14f, nearestEdgeScrollDeltaPx(10f, 62f, vpStart, 200f))
        // Item already cleanly below the 24px sticky header stays put.
        assertNear(0f, nearestEdgeScrollDeltaPx(24f, 76f, vpStart, 200f))
        // Offscreen upward scroll uses -topInset offset so the row lands below the sticky header.
        assertEquals(-24, revealScrollOffsetPx(goingDown = false, topInsetPx = topInset))
        assertEquals(0, revealScrollOffsetPx(goingDown = true, topInsetPx = topInset))
        assertNear(0f, nearestEdgeRevealDeltaPx(24f, 52f, vpStart, 200f, goingDown = false))
        assertNear(-148f, nearestEdgeRevealDeltaPx(0f, 52f, vpStart, 200f, goingDown = true))
    }

    @Test
    fun destructiveDialogHeaderForeground_meetsWcagAAOnLightAndDarkLcd() {
        fun contrastRatio(a: Color, b: Color): Float {
            val l1 = maxOf(a.luminance(), b.luminance())
            val l2 = minOf(a.luminance(), b.luminance())
            return (l1 + 0.05f) / (l2 + 0.05f)
        }
        val lightFg = ipodDestructiveHeaderForeground(IpodLightColors)
        val darkFg = ipodDestructiveHeaderForeground(IpodDarkColors)
        assertEquals(Color.White, lightFg)
        assertEquals(IpodDarkColors.background, darkFg)
        assertTrue(contrastRatio(lightFg, IpodLightColors.error) >= 4.5f)
        assertTrue(contrastRatio(darkFg, IpodDarkColors.error) >= 4.5f)
    }

    @Test
    fun kenBurnsCadence_fadeStartsFiveSecondsApart() {
        assertEquals(5_000L, KEN_BURNS_CYCLE_MS)
        assertEquals(2_000, KEN_BURNS_FADE_MS)
        assertEquals(20_000, KEN_BURNS_PAN_MS)
        val rotated = kenBurnsRotate(listOf(listOf("a"), listOf("b"), listOf("c")))
        assertEquals(listOf(listOf("b"), listOf("c"), listOf("a")), rotated)
    }

    @Test
    fun progressGeometryAndFraction_areFixedUpstreamValues() {
        assertEquals(40.dp, IpodProgressLabelWidth)
        assertEquals(16.dp, IpodProgressBarHeight)
        assertNear(0.25f, ipodProgressFraction(30_000, 120_000))
        assertNear(0f, ipodProgressFraction(30_000, 0))
        assertNear(1f, ipodProgressFraction(130_000, 120_000))
    }

    @Test
    fun previewAndLayerTimings_matchUpstream() {
        assertEquals(750L, IPOD_PREVIEW_DEBOUNCE_MS)
        assertEquals(350, IPOD_SPLIT_ANIMATION_MS)
        assertEquals(350, IPOD_VIEW_LAYER_ANIMATION_MS)
        assertEquals(50, IPOD_SPLIT_HIDE_DELAY_MS)
        assertEquals(300, IPOD_VIEW_CHILD_ANIMATION_MS)
        assertEquals(300, IPOD_COVER_FLOW_LAYER_FADE_MS)
    }

    @Test
    fun longMenuHomeGuard_blocksAuthRoutesAndUndeliverableSessions() {
        assertFalse(
            longMenuHomeAllowed(
                route = "login",
                state = SessionManager.SessionState.LOGGED_IN,
                startDestination = "home",
            ),
        )
        assertFalse(
            longMenuHomeAllowed(
                route = "onboarding",
                state = SessionManager.SessionState.LOGGED_IN,
                startDestination = "home",
            ),
        )
        assertTrue(
            longMenuHomeAllowed(
                route = "player",
                state = SessionManager.SessionState.LOGGED_IN,
                startDestination = "home",
            ),
        )
        assertFalse(
            longMenuHomeAllowed(
                route = "player",
                state = SessionManager.SessionState.SETUP_REQUIRED,
                startDestination = "home",
            ),
        )
    }

    private fun assertNear(expected: Float, actual: Float, tol: Float = 0.0001f) {
        assertTrue(abs(expected - actual) <= tol, "expected $expected ± $tol, got $actual")
    }
}
