package io.github.aimkiray.meowsync.ui.ipod

import androidx.compose.ui.unit.dp
import io.github.aimkiray.meowsync.core.playback.QueuePlayer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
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
    fun survivingSelectionFollowsPlaylistIdentityAcrossReorder() {
        // Selected playlist moved earlier in the ordering: the flipped cover
        // must follow it instead of flipping whatever playlist landed on the
        // old index.
        val movedEarlier = normalizeCoverFlowSelection(
            CoverFlowSelectionState(activeIndex = 2, selectedPlaylistId = "c", playing = true, backsideIndex = 1),
            listOf("c", "a", "b"),
        )
        assertEquals(0, movedEarlier.activeIndex)
        assertEquals("c", movedEarlier.selectedPlaylistId)
        assertTrue(movedEarlier.playing)
        assertEquals(1, movedEarlier.backsideIndex)

        // Selected playlist moved later in the ordering.
        val movedLater = normalizeCoverFlowSelection(
            CoverFlowSelectionState(activeIndex = 0, selectedPlaylistId = "a"),
            listOf("b", "c", "a"),
        )
        assertEquals(2, movedLater.activeIndex)
        assertEquals("a", movedLater.selectedPlaylistId)

        // Browse mode has no identity to follow: positional clamp only.
        val browse = normalizeCoverFlowSelection(
            CoverFlowSelectionState(activeIndex = 1),
            listOf("c", "a", "b"),
        )
        assertEquals(1, browse.activeIndex)
    }

    @Test
    fun playbackCompletedUnwindsPlayingToBacksideAndIgnoresOtherModes() {
        val playing = CoverFlowSelectionState(
            activeIndex = 1,
            selectedPlaylistId = "b",
            playing = true,
            backsideIndex = 2,
        )
        val completed = reduce(playing, CoverFlowEvent.PlaybackCompleted, rows = 4, playable = true)
        assertEquals(CoverFlowMode.Backside, completed.state.mode)
        assertEquals("b", completed.state.selectedPlaylistId)
        assertFalse(completed.state.playing)
        // Row selection survives the unwind; nothing is fetched or closed.
        assertEquals(2, completed.state.backsideIndex)
        assertEquals(CoverFlowEffect.None, completed.effect)

        val browse = reduce(CoverFlowSelectionState(activeIndex = 1), CoverFlowEvent.PlaybackCompleted)
        assertEquals(CoverFlowMode.Browse, browse.state.mode)
        assertEquals(1, browse.state.activeIndex)

        val backside = playing.copy(playing = false)
        val unchanged = reduce(backside, CoverFlowEvent.PlaybackCompleted, rows = 4, playable = true)
        assertEquals(backside, unchanged.state)
    }

    @Test
    fun playbackCompletedPredicateIsNaturalEndedOnly() {
        assertTrue(coverFlowPlaybackCompleted(QueuePlayer.STATE_ENDED, endedIsFailure = false))
        // iOS failure-derived ENDED is an error surface, not completion.
        assertFalse(coverFlowPlaybackCompleted(QueuePlayer.STATE_ENDED, endedIsFailure = true))
        // Mid-queue transitions and buffering never count as completion.
        assertFalse(coverFlowPlaybackCompleted(QueuePlayer.STATE_READY, endedIsFailure = false))
        assertFalse(coverFlowPlaybackCompleted(QueuePlayer.STATE_BUFFERING, endedIsFailure = false))
        assertFalse(coverFlowPlaybackCompleted(QueuePlayer.STATE_IDLE, endedIsFailure = false))
    }

    @Test
    fun backsideRowKeysAreUniqueOccurrenceAwareAndStable() {
        val keys = coverFlowBacksideRowKeys(listOf("a", "b", "a", "c", "a"))
        assertEquals(keys.size, keys.toSet().size)

        // Unique ids keep one stable key regardless of list position or peers.
        assertEquals(coverFlowBacksideRowKeys(listOf("b")).single(), keys[1])
        assertEquals(coverFlowBacksideRowKeys(listOf("c")).single(), keys[3])
        assertEquals(coverFlowBacksideRowKeys(listOf("x", "b")).last(), keys[1])

        // Duplicate ids disambiguate strictly by occurrence order.
        assertNotEquals(keys[0], keys[2])
        assertNotEquals(keys[0], keys[4])
        assertNotEquals(keys[2], keys[4])

        // Adversarial ids that mimic the key encoding cannot collide either:
        // the full id is embedded in the key, so encoding is injective.
        val adversarial = coverFlowBacksideRowKeys(listOf("0:x", "x", "x"))
        assertEquals(adversarial.size, adversarial.toSet().size)
        assertEquals(emptyList(), coverFlowBacksideRowKeys(emptyList()))
    }

    @Test
    fun playingActiveSuppressesTranslateZPerspectiveScale() {
        // Active selected: translateZ(20) x scale(.96) — exactly 1.0 upstream.
        assertNear(1f, coverFlowZScale(active = true, playingActive = false, scaleMultiplier = 0.96f))
        // Playing active: the playing transform replaces the whole active
        // transform — no translateZ(20) perspective inflation survives.
        assertEquals(1f, coverFlowZScale(active = true, playingActive = true, scaleMultiplier = 1f))
        // Inactive covers keep the 1.1 x translateZ(-65) recipe either way.
        val inactive = 1.1f * 500f / 565f
        assertNear(inactive, coverFlowZScale(active = false, playingActive = false, scaleMultiplier = 1f))
        assertNear(inactive, coverFlowZScale(active = false, playingActive = true, scaleMultiplier = 1f))
    }

    @Test
    fun zOrderMatchesUpstreamAlbumsOverNowPlayingOverCaption() {
        assertEquals(2f, CoverFlowAlbumsZ)
        assertEquals(1f, CoverFlowNowPlayingZ)
        assertEquals(0f, CoverFlowCaptionZ)
        assertTrue(CoverFlowAlbumsZ > CoverFlowNowPlayingZ)
        assertTrue(CoverFlowNowPlayingZ > CoverFlowCaptionZ)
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
        assertFalse(playing.reflectionVisible)

        val inactivePlaying = coverFlowCardTarget(active = false, selected = false, playing = true, delta = 1)
        assertEquals(0f, inactivePlaying.cardAlpha)
        assertEquals(256.dp, coverFlowBacksideWidth(128.dp))
        assertEquals((-35.84).dp, coverFlowBacksideTopInset(128.dp))
        assertEquals(48.64.dp, coverFlowBacksideBottomExtension(128.dp))
        assertEquals(212.48.dp, coverFlowBacksideHeight(128.dp))
        assertEquals(500, CoverFlowSelectedAnimMs)
        assertEquals(300, CoverFlowBacksideExitAnimMs)
    }

    @Test
    fun backsideVisibleStatesAlwaysHaveOpaqueCardAlpha() {
        // CoverFlowBackside is composed by `selected && !playing`. In every
        // such target the outer card alpha is exactly 1, so moving cardAlpha
        // inside the reflected cover cannot strand an unfaded backside.
        for (active in listOf(false, true)) {
            for (selected in listOf(false, true)) {
                for (playing in listOf(false, true)) {
                    val target = coverFlowCardTarget(
                        active = active,
                        selected = selected,
                        playing = playing,
                        delta = if (active) 0 else 1,
                    )
                    if (selected && !playing) {
                        assertEquals(
                            1f,
                            target.cardAlpha,
                            "backside state active=$active selected=$selected playing=$playing",
                        )
                    }
                }
            }
        }
    }

    @Test
    fun reflectedCoverAlphaIsExactCardFrontProduct() {
        assertEquals(1f, coverFlowReflectedCoverAlpha(cardAlpha = 1f, frontAlpha = 1f))
        assertEquals(0.125f, coverFlowReflectedCoverAlpha(cardAlpha = 0.5f, frontAlpha = 0.25f))
        assertEquals(0f, coverFlowReflectedCoverAlpha(cardAlpha = 0f, frontAlpha = 1f))
        assertEquals(0f, coverFlowReflectedCoverAlpha(cardAlpha = 1f, frontAlpha = 0f))
    }

    @Test
    fun playingModeRequiresAndPreservesSelectedPlaylist() {
        assertEquals(
            CoverFlowMode.Browse,
            CoverFlowSelectionState(activeIndex = 1, playing = true).mode,
        )
        assertEquals(
            CoverFlowMode.Playing,
            CoverFlowSelectionState(activeIndex = 1, selectedPlaylistId = "b", playing = true).mode,
        )

        val selected = reduce(CoverFlowSelectionState(activeIndex = 1), CoverFlowEvent.Center).state
        val playing = reduce(
            selected,
            CoverFlowEvent.PlaybackAccepted,
            rows = 4,
            playable = true,
        ).state
        assertEquals("b", playing.selectedPlaylistId)
        assertEquals(CoverFlowMode.Playing, playing.mode)
    }

    @Test
    fun backsideHorizontalInsetsAreSymmetricSoCenteringNeedsNoExplicitXOffset() {
        val art = 128.dp
        // The width formula applies the same 50% fraction on both sides, so
        // the extra width is evenly split: (256 - 128) / 2 = 64dp per side.
        val perSideOverhang = (coverFlowBacksideWidth(art) - art) / 2
        assertEquals(64.dp, perSideOverhang)
        assertEquals(art * CoverFlowBacksideHorizontalInsetFraction, perSideOverhang)
        assertEquals(coverFlowBacksideWidth(art), art + perSideOverhang * 2)
        // Constraint auto-centering already centers the oversized panel on
        // the cover, reproducing exactly this symmetric overhang — an explicit
        // x offset of zero is therefore correct and anything else double-shifts.
    }

    @Test
    fun backsideYOffsetIsTheAsymmetricVerticalInsetResidual() {
        val art = 128.dp
        // The y offset is derived purely from the inset helpers: topInset is
        // negative (-35.84dp), bottomExtension positive (+48.64dp), so their
        // sum halved is the down-shift correcting centering's symmetry.
        assertEquals(
            (coverFlowBacksideBottomExtension(art) + coverFlowBacksideTopInset(art)) / 2,
            coverFlowBacksideYOffset(art),
        )
        // Value pin: exactly +6.4dp for 128dp art, within float32 rounding of
        // the inset constants (the computed value is one ulp below 6.4f).
        assertNear(6.4f, coverFlowBacksideYOffset(art).value, tol = 0.00001f)
        // Geometry check: auto-centering overhangs (212.48 - 128) / 2 = 42.24dp
        // top and bottom; after the +6.4dp down-shift the effective insets land
        // on the upstream asymmetric targets 35.84dp top and 48.64dp bottom.
        val symmetricOverhang = (coverFlowBacksideHeight(art) - art) / 2
        assertNear(42.24f, symmetricOverhang.value, tol = 0.00001f)
        assertNear(35.84f, (symmetricOverhang - coverFlowBacksideYOffset(art)).value, tol = 0.00001f)
        assertNear(48.64f, (symmetricOverhang + coverFlowBacksideYOffset(art)).value, tol = 0.00001f)
    }

    @Test
    fun playingActiveX_isMidpointDividedByNine() {
        assertEquals(17.444445.dp, coverFlowPlayingX(157.dp))
        assertIs<CoverFlowEffect.None>(CoverFlowEffect.None)
    }

    private fun assertNear(expected: Float, actual: Float, tol: Float = 0.0001f) {
        assertTrue(kotlin.math.abs(expected - actual) <= tol, "expected $expected ± $tol, got $actual")
    }
}
