package io.github.aimkiray.meowsync.ui.ipod

import androidx.compose.ui.unit.dp
import io.github.aimkiray.meowsync.core.playback.QueuePlayer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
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
    fun libraryLoading_doesNotClearSavedBackside() {
        val saved = CoverFlowSelectionState(
            activeIndex = 2,
            selectedPlaylistId = "c",
            playing = true,
            backsideIndex = 1,
        )
        val loading = coverFlowSelectionForLibrary(saved, libraryReady = false, playlistIds = emptyList())
        assertEquals("c", loading.selectedPlaylistId)
        assertTrue(loading.playing)
        val gone = coverFlowSelectionForLibrary(saved, libraryReady = true, playlistIds = listOf("a", "b"))
        assertEquals(null, gone.selectedPlaylistId)
        assertFalse(gone.playing)
        val kept = coverFlowSelectionForLibrary(saved, libraryReady = true, playlistIds = listOf("a", "c"))
        assertEquals("c", kept.selectedPlaylistId)
        assertEquals(1, kept.activeIndex)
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
    fun browseGeometryIsIdentityAtPosZeroSoModeCorrectionsAreExact() {
        // The retired tannerv model carried a translateZ(20) perspective
        // inflation on the active cover that the playing transform had to
        // suppress. Classipod browse geometry is a pure function of pos with
        // no perspective scale term at all, and at pos == 0 every term is
        // identity — so the mode-driven corrections (rotation/x/y) compose
        // exactly in every reachable state (modes lock carousel scrolling).
        assertNear(1f, coverFlowScale(0f))
        assertNear(0f, coverFlowRotationY(0f))
        assertNear(0f, coverFlowOffsetFraction(0f))
        assertNear(1f, coverFlowOpacity(0f))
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
    fun modeConstants_matchPreservedUpstreamValues() {
        // The mode-driven corrections survive the Classipod spec switch: they
        // compose over the pure pos-driven browse geometry (identity at pos 0).
        assertEquals(-180f, CoverFlowSelectedRotation)
        assertEquals(35f, CoverFlowPlayingRotation)
        assertEquals(8.dp, CoverFlowPlayingY)
        assertEquals(9f, CoverFlowPlayingXDivisor)
        // Selected translateY is proportional to the dynamic cover edge: 25%.
        assertEquals(0.25f, CoverFlowSelectedTranslateYFraction)
        assertEquals(32.dp, 128.dp * CoverFlowSelectedTranslateYFraction)
        // Backside panel sizes from the CAROUSEL (it is meowsync's own feature
        // with no Classipod spec): 85% of carousel width and height so the
        // title header plus as many rows as reasonably fit are visible.
        assertEquals(0.85f, CoverFlowBacksideWidthFraction)
        assertEquals(0.85f, CoverFlowBacksideHeightFraction)
        assertEquals(500, CoverFlowSelectedAnimMs)
        assertEquals(300, CoverFlowBacksideExitAnimMs)
    }

    @Test
    fun reflectionStripIsInBoundsSoFractionalAssemblyAlphaCannotClip() {
        // The retired tannerv replica rendered out-of-bounds, so fractional
        // ancestor alpha clipped it and the product alpha had to be applied in
        // exact-bounds leaf layers. The Classipod strip is part of the measured
        // assembly: one alpha layer on the whole assembly is exact and safe.
        val art = 102.dp
        assertEquals(art * 1.25f, ipodReflectedAssemblyHeight(art))
        assertEquals(art * IPOD_REFLECTION_HEIGHT_FRACTION, ipodReflectionHeight(art))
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
    fun backsidePanelSizesFromCarouselAndCentersSymmetrically() {
        // Panel dimensions are pure carousel fractions: a 300x222dp carousel
        // (the device-verified compact LCD geometry) yields a 255x188.7dp
        // panel — much larger than the retired cover-proportional 204x169.32dp
        // panel that clipped rows at ~4 visible entries.
        assertNear(255f, coverFlowBacksideWidth(300.dp).value, tol = 0.001f)
        assertNear(188.7f, coverFlowBacksideHeight(222.dp).value, tol = 0.001f)
        // Constraint auto-centering centers the oversized panel on the cover
        // box in BOTH axes: the horizontal overhang splits evenly because the
        // cover is horizontally centered in the carousel, and there is no
        // asymmetric inset target anymore — hence no manual x/y offset
        // correction anywhere in the panel layout.
        val cover = 102.dp
        val panelWidth = coverFlowBacksideWidth(300.dp)
        val perSideOverhang = (panelWidth - cover) / 2
        assertNear((255f - 102f) / 2f, perSideOverhang.value, tol = 0.001f)
        assertEquals(panelWidth, cover + perSideOverhang * 2)
    }

    @Test
    fun playingSurfaceArtwork_prefersTrackChainAndFallsBackToPlaylistCover() {
        // Product decision: the embedded Playing front surface shows the
        // PLAYING TRACK's artwork (per-track, follows track advances), while
        // Browse/Backside keep the playlist cover. Selection logic: non-empty
        // track chain wins; empty chain (no picUrl anywhere, no file artifact,
        // or no playing track at all) falls back to the playlist cover rather
        // than rendering the placeholder.
        val playlist = listOf("https://cdn.example.com/playlist.jpg")
        val track = listOf("file:///covers/a.cover", "https://cdn.example.com/track.jpg")
        assertEquals(track, coverFlowArtworkUrls(playlist, track))
        assertEquals(playlist, coverFlowArtworkUrls(playlist, emptyList()))
        // Degenerate both-empty stays empty (placeholder is the correct end state).
        assertEquals(emptyList(), coverFlowArtworkUrls(emptyList(), emptyList()))
        // Playlist-empty + track-present still resolves the track artwork.
        assertEquals(track, coverFlowArtworkUrls(emptyList(), track))
    }

    @Test
    fun reflectionVisible_trueInBrowseAndPlaying_falseInBackside() {
        assertTrue(ipodCoverFlowReflectionVisible(selected = false, playingActive = false))
        assertFalse(ipodCoverFlowReflectionVisible(selected = true, playingActive = false))
        assertTrue(ipodCoverFlowReflectionVisible(selected = true, playingActive = true))
    }

    @Test
    fun playingActiveX_isMidpointDividedByNine() {
        // The preserved playing transform places the cover's LEFT edge at
        // midpoint / 9; the center-relative carousel placement must reconstruct
        // exactly that left edge once half the cover edge is subtracted back.
        val cover = 102.dp
        val width = 314.dp
        val midpoint = width / 2
        val centerOffset = coverFlowPlayingCenterOffsetX(cover, width)
        val reconstructedLeft = midpoint + centerOffset - cover / 2
        assertNear((midpoint / CoverFlowPlayingXDivisor).value, reconstructedLeft.value)
        // Independent numeric pin computed by hand: midpoint 157, left edge
        // target 157/9 = 17.4444, so center offset = 17.4444 + 51 - 157 =
        // -88.5556dp. This pins the conversion arithmetic itself rather than
        // the algebraic identity above.
        assertNear(-88.5556f, centerOffset.value, tol = 0.001f)
    }

    @Test
    fun coverFlowCardClickEnabled_allowsBrowseAndPlayingActiveOnly() {
        assertTrue(coverFlowCardClickEnabled(CoverFlowMode.Browse, playingActive = false))
        assertFalse(coverFlowCardClickEnabled(CoverFlowMode.Backside, playingActive = false))
        assertTrue(coverFlowCardClickEnabled(CoverFlowMode.Playing, playingActive = true))
        assertFalse(coverFlowCardClickEnabled(CoverFlowMode.Playing, playingActive = false))
    }

    @Test
    fun synchronousWheelBurst_advancesCoverFlowThreeStepsWithoutRecomposition() {
        val fiveIds = listOf("a", "b", "c", "d", "e")
        val liveState = IpodLiveValue(CoverFlowSelectionState())
        val accumulator = WheelAngleAccumulator(thresholdDeg = 23f)
        var emittedTicks = 0
        // Anchor at 0°, then jump 70° in a single touch sample -> 3 synchronous ticks.
        accumulator.advance(0) { }
        accumulator.advance(70) { dir ->
            emittedTicks++
            val transition = reduceCoverFlowEvent(
                state = liveState.value,
                event = CoverFlowEvent.Wheel(direction = dir, rowDelta = dir),
                playlistIds = fiveIds,
                backsideRowCount = 0,
                backsideHasPlayableTracks = false,
            )
            liveState.value = transition.state
        }
        assertEquals(3, emittedTicks)
        assertEquals(3, liveState.value.activeIndex)
    }

    @Test
    fun synchronousWheelBurst_backsideAdvancesAndClampsAtBothBounds() {
        val liveState = IpodLiveValue(
            CoverFlowSelectionState(
                activeIndex = 1,
                selectedPlaylistId = "b",
                backsideIndex = 1,
            ),
        )
        val accumulator = WheelAngleAccumulator(thresholdDeg = 23f)
        // Forward +70° -> 3 synchronous ticks on a 4-row backside: 1 -> 2 -> 3 -> 3 (clamped).
        accumulator.advance(0) { }
        accumulator.advance(70) { dir ->
            val transition = reduceCoverFlowEvent(
                state = liveState.value,
                event = CoverFlowEvent.Wheel(direction = dir, rowDelta = dir),
                playlistIds = ids,
                backsideRowCount = 4,
                backsideHasPlayableTracks = true,
            )
            liveState.value = transition.state
        }
        assertEquals(3, liveState.value.backsideIndex)
        assertEquals(1, liveState.value.activeIndex)

        // Reverse -95° -> 4 synchronous ticks: 3 -> 2 -> 1 -> 0 -> 0 (clamped at lower bound).
        accumulator.reset()
        accumulator.advance(95) { }
        accumulator.advance(0) { dir ->
            val transition = reduceCoverFlowEvent(
                state = liveState.value,
                event = CoverFlowEvent.Wheel(direction = dir, rowDelta = dir),
                playlistIds = ids,
                backsideRowCount = 4,
                backsideHasPlayableTracks = true,
            )
            liveState.value = transition.state
        }
        assertEquals(0, liveState.value.backsideIndex)
        assertEquals(0, stepCoverFlowBacksideIndex(rowCount = 0, current = 2, delta = 3))
    }

    private fun assertNear(expected: Float, actual: Float, tol: Float = 0.0001f) {
        assertTrue(kotlin.math.abs(expected - actual) <= tol, "expected $expected ± $tol, got $actual")
    }
}
