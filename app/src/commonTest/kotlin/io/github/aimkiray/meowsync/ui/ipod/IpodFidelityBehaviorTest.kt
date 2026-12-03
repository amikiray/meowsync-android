package io.github.aimkiray.meowsync.ui.ipod

import io.github.aimkiray.meowsync.core.network.SessionManager
import io.github.aimkiray.meowsync.ui.components.longMenuHomeAllowed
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
