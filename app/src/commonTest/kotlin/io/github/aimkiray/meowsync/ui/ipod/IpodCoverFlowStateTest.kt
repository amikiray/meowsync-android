package io.github.aimkiray.meowsync.ui.ipod

import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class IpodCoverFlowStateTest {
    private val ids = listOf("a", "b", "c")

    private fun reduce(
        state: CoverFlowSelectionState,
        event: CoverFlowEvent,
        rows: Int = 0,
        playable: Boolean = false,
    ) = reduceCoverFlowEvent(state, event, ids, rows, playable)

    @Test
    fun initialBrowse_hasNoSelectionOrPlayback() {
        val s = CoverFlowSelectionState()
        assertEquals(CoverFlowMode.Browse, s.mode)
        assertEquals(0, s.activeIndex)
        assertEquals(null, s.selectedPlaylistId)
        assertFalse(s.playing)
    }

    @Test
    fun browseWheel_movesExactlyOneCoverAndClampsRegardlessOfVelocityRowDelta() {
        val fast = CoverFlowEvent.Wheel(direction = 1, rowDelta = 12)
        assertEquals(1, reduce(CoverFlowSelectionState(), fast).state.activeIndex)
        assertEquals(2, reduce(CoverFlowSelectionState(activeIndex = 2), fast).state.activeIndex)
        assertEquals(
            1,
            reduce(CoverFlowSelectionState(activeIndex = 2), CoverFlowEvent.Wheel(-1, -12)).state.activeIndex,
        )
        assertEquals(
            0,
            reduce(CoverFlowSelectionState(activeIndex = 0), CoverFlowEvent.Wheel(-1, -12)).state.activeIndex,
        )
    }

    @Test
    fun browseCenter_selectsOnlyActiveCoverAndDoesNotOpenPlaylistRoute() {
        val t = reduce(CoverFlowSelectionState(activeIndex = 1), CoverFlowEvent.Center)
        assertEquals("b", t.state.selectedPlaylistId)
        assertEquals(CoverFlowMode.Backside, t.state.mode)
        assertEquals(CoverFlowEffect.SelectBackside("b"), t.effect)
    }

    @Test
    fun browseMenu_closesCoverFlowToMusic() {
        val t = reduce(CoverFlowSelectionState(), CoverFlowEvent.Menu)
        assertEquals(CoverFlowEffect.CloseCoverFlow, t.effect)
    }

    @Test
    fun backsideWheel_usesRowSelectionDeltasAndClamps() {
        val s = CoverFlowSelectionState(activeIndex = 1, selectedPlaylistId = "b")
        assertEquals(3, reduce(s, CoverFlowEvent.Wheel(1, 3), rows = 5).state.backsideIndex)
        assertEquals(4, reduce(s.copy(backsideIndex = 4), CoverFlowEvent.Wheel(1, 3), rows = 5).state.backsideIndex)
        assertEquals(0, reduce(s.copy(backsideIndex = 1), CoverFlowEvent.Wheel(-1, -9), rows = 5).state.backsideIndex)
        assertEquals(1, reduce(s, CoverFlowEvent.Wheel(1, 3), rows = 0).state.activeIndex)
    }

    @Test
    fun backsideCenter_validTrackRequestsPlaybackButPlayingWaitsForAcceptance() {
        val s = CoverFlowSelectionState(activeIndex = 1, selectedPlaylistId = "b", backsideIndex = 2)
        val t = reduce(s, CoverFlowEvent.Center, rows = 4, playable = true)
        assertEquals(CoverFlowEffect.StartPlayback(2), t.effect)
        assertFalse(t.state.playing)
        val accepted = reduce(t.state, CoverFlowEvent.PlaybackAccepted, rows = 4, playable = true)
        assertTrue(accepted.state.playing)
        assertEquals(CoverFlowMode.Playing, accepted.state.mode)
    }

    @Test
    fun emptyOrUnavailableBackside_usesFallbackAndNeverEntersPlaying() {
        val s = CoverFlowSelectionState(activeIndex = 1, selectedPlaylistId = "b")
        val empty = reduce(s, CoverFlowEvent.Center, rows = 1, playable = false)
        assertEquals(CoverFlowEffect.OpenPlaylistFallback, empty.effect)
        assertFalse(empty.state.playing)
        val loading = reduce(s, CoverFlowEvent.Center, rows = 0, playable = false)
        assertEquals(CoverFlowEffect.None, loading.effect)
        assertFalse(loading.state.playing)
    }

    @Test
    fun backsideMenu_returnsBrowseAndClearsSelection() {
        val s = CoverFlowSelectionState(activeIndex = 1, selectedPlaylistId = "b", backsideIndex = 3)
        val t = reduce(s, CoverFlowEvent.Menu, rows = 4)
        assertEquals(CoverFlowMode.Browse, t.state.mode)
        assertEquals(null, t.state.selectedPlaylistId)
        assertEquals(0, t.state.backsideIndex)
        assertEquals(1, t.state.activeIndex)
    }

    @Test
    fun playingMenu_returnsBacksideAndPreservesSelectedPlaylist() {
        val s = CoverFlowSelectionState(activeIndex = 1, selectedPlaylistId = "b", playing = true, backsideIndex = 2)
        val t = reduce(s, CoverFlowEvent.Menu, rows = 4)
        assertEquals(CoverFlowMode.Backside, t.state.mode)
        assertEquals("b", t.state.selectedPlaylistId)
        assertFalse(t.state.playing)
    }

    @Test
    fun playingWheelAndCenterNeverMoveCarousel() {
        val s = CoverFlowSelectionState(activeIndex = 1, selectedPlaylistId = "b", playing = true)
        val wheel = reduce(s, CoverFlowEvent.Wheel(1, 8), rows = 4, playable = true)
        assertEquals(1, wheel.state.activeIndex)
        assertEquals(CoverFlowEffect.None, wheel.effect)
        val center = reduce(s, CoverFlowEvent.Center, rows = 4, playable = true)
        assertEquals(CoverFlowEffect.EmbeddedControlCenter, center.effect)
        assertEquals(1, center.state.activeIndex)
    }

    @Test
    fun inactiveCoverCannotBeSelectedInBacksideOrPlaying() {
        val s = CoverFlowSelectionState(activeIndex = 0, selectedPlaylistId = "a", playing = true)
        val t = reduce(s, CoverFlowEvent.Wheel(1, 1), rows = 3, playable = true)
        assertEquals(0, t.state.activeIndex)
        assertEquals("a", t.state.selectedPlaylistId)
    }

    @Test
    fun shrinkingPlaylistsClampIndexAndClearMissingSelectionOrPlayback() {
        val shrunk = normalizeCoverFlowSelection(
            CoverFlowSelectionState(activeIndex = 2, selectedPlaylistId = "c", playing = true, backsideIndex = 2),
            listOf("a"),
        )
        assertEquals(0, shrunk.activeIndex)
        assertEquals(null, shrunk.selectedPlaylistId)
        assertFalse(shrunk.playing)
        assertEquals(0, shrunk.backsideIndex)

        val retained = normalizeCoverFlowSelection(
            CoverFlowSelectionState(activeIndex = 2, selectedPlaylistId = "c", playing = true),
            ids,
        )
        assertEquals("c", retained.selectedPlaylistId)
        assertTrue(retained.playing)
    }

    @Test
    fun visualTargets_matchUpstreamSelectedPlayingAndBackfaceValues() {
        val selected = coverFlowCardTarget(active = true, selected = true, playing = false, delta = 0)
        assertEquals(-180f, selected.rotationY)
        assertEquals(0.96f, selected.scaleMultiplier)
        assertEquals(32.dp, selected.translateY)
        assertEquals(0f, selected.frontAlpha)
        assertFalse(selected.reflectionVisible)

        val playing = coverFlowCardTarget(active = true, selected = true, playing = true, delta = 0)
        assertEquals(35f, playing.rotationY)
        assertEquals(8.dp, playing.translateY)
        assertEquals(1f, playing.frontAlpha)

        val inactivePlaying = coverFlowCardTarget(active = false, selected = false, playing = true, delta = 1)
        assertEquals(0f, inactivePlaying.cardAlpha)
        assertEquals(256.dp, coverFlowBacksideWidth(128.dp))
        assertEquals((-64).dp, coverFlowBacksideXInset(128.dp))
        assertEquals((-35.84).dp, coverFlowBacksideTopInset(128.dp))
        assertEquals(48.64.dp, coverFlowBacksideBottomExtension(128.dp))
        assertEquals(212.48.dp, coverFlowBacksideHeight(128.dp))
        assertEquals(500, CoverFlowSelectedAnimMs)
        assertEquals(300, CoverFlowBacksideExitAnimMs)
    }

    @Test
    fun playingActiveX_isMidpointDividedByNine() {
        assertEquals(17.444445.dp, coverFlowPlayingX(157.dp))
        assertIs<CoverFlowEffect.None>(CoverFlowEffect.None)
    }
}
