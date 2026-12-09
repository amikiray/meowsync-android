package io.github.aimkiray.meowsync.ui.ipod

import androidx.compose.runtime.mutableStateOf
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class IpodScrubDragTest {

    // ── ipodBarFraction ──

    @Test
    fun barFraction_mapsLinearlyAndClamps() {
        assertEquals(0f, ipodBarFraction(0f, 200))
        assertEquals(0.5f, ipodBarFraction(100f, 200))
        assertEquals(1f, ipodBarFraction(200f, 200))
        // Finger may travel past the bar edges mid-drag: clamp, never wrap.
        assertEquals(0f, ipodBarFraction(-30f, 200))
        assertEquals(1f, ipodBarFraction(260f, 200))
    }

    @Test
    fun barFraction_zeroWidth_isZero() {
        assertEquals(0f, ipodBarFraction(50f, 0))
    }

    // ── ipodScrubberDiamondCenterX ──

    @Test
    fun scrubberDiamondCenterX_clampsStrictlyInsideBarEdges() {
        val width = 200f
        val halfExtent = 8f
        assertEquals(halfExtent, ipodScrubberDiamondCenterX(0f, width, halfExtent))
        assertEquals(100f, ipodScrubberDiamondCenterX(0.5f, width, halfExtent))
        assertEquals(width - halfExtent, ipodScrubberDiamondCenterX(1f, width, halfExtent))
        // Out-of-bounds fractions still stay strictly inside [halfExtent, width - halfExtent].
        assertEquals(halfExtent, ipodScrubberDiamondCenterX(-0.25f, width, halfExtent))
        assertEquals(width - halfExtent, ipodScrubberDiamondCenterX(1.3f, width, halfExtent))
        // Near-edge fractions clamp to the inset bounds instead of clipping.
        assertEquals(halfExtent, ipodScrubberDiamondCenterX(0.01f, width, halfExtent))
        assertEquals(width - halfExtent, ipodScrubberDiamondCenterX(0.99f, width, halfExtent))
    }

    @Test
    fun scrubberDiamondCenterX_handlesNarrowAndZeroWidthBars() {
        assertEquals(0f, ipodScrubberDiamondCenterX(0.5f, 0f, 8f))
        assertEquals(0f, ipodScrubberDiamondCenterX(0.5f, -10f, 8f))
        // Bar narrower than diamond diameter centers safely at width / 2.
        assertEquals(6f, ipodScrubberDiamondCenterX(0f, 12f, 8f))
        assertEquals(6f, ipodScrubberDiamondCenterX(1f, 12f, 8f))
        assertEquals(8f, ipodScrubberDiamondCenterX(0.2f, 16f, 8f))
    }

    @Test
    fun pinnedDragLane_keepsDraggedLaneAtZeroPercentWhileOtherLanesStayOffscreen() {
        val normalPinned = ipodVisibleControlLane(
            scrubbing = true,
            volumeActive = false,
            pinnedLane = IpodControlLane.Normal,
        )
        assertEquals(0f, ipodControlLaneTranslationPercent(IpodControlLane.Normal, normalPinned))
        assertEquals(110f, ipodControlLaneTranslationPercent(IpodControlLane.Scrub, normalPinned))
        assertEquals(110f, ipodControlLaneTranslationPercent(IpodControlLane.Volume, normalPinned))

        val scrubActive = ipodVisibleControlLane(
            scrubbing = true,
            volumeActive = false,
            pinnedLane = null,
        )
        assertEquals(-110f, ipodControlLaneTranslationPercent(IpodControlLane.Normal, scrubActive))
        assertEquals(0f, ipodControlLaneTranslationPercent(IpodControlLane.Scrub, scrubActive))
        assertEquals(110f, ipodControlLaneTranslationPercent(IpodControlLane.Volume, scrubActive))
    }

    // ── ipodBarDragPositionMs ──

    @Test
    fun barDragPosition_linearInBarWidth() {
        assertEquals(0L, ipodBarDragPositionMs(0f, 240_000L))
        assertEquals(120_000L, ipodBarDragPositionMs(0.5f, 240_000L))
        assertEquals(240_000L, ipodBarDragPositionMs(1f, 240_000L))
    }

    @Test
    fun barDragPosition_clampsBeyondEdges() {
        assertEquals(0L, ipodBarDragPositionMs(-0.2f, 240_000L))
        assertEquals(240_000L, ipodBarDragPositionMs(1.4f, 240_000L))
    }

    @Test
    fun barDragPosition_zeroDuration_isZero() {
        assertEquals(0L, ipodBarDragPositionMs(0.5f, 0L))
    }

    // ── ipodScrubMirrorMs ──

    @Test
    fun scrubMirror_beforeConvergence_holdsAtCommitTarget() {
        // Playback still sits near the pre-scrub position: mirror must not snap back.
        val (mirror, holding) = ipodScrubMirrorMs(ownedPositionMs = 10_000L, committedMs = 40_000L)
        assertEquals(40_000L, mirror)
        assertTrue(holding)
    }

    @Test
    fun scrubMirror_converged_followsLivePlayback() {
        val (mirror, holding) = ipodScrubMirrorMs(ownedPositionMs = 40_800L, committedMs = 40_000L)
        assertEquals(40_800L, mirror)
        assertFalse(holding)
    }

    @Test
    fun scrubMirror_convergenceWindowIsInclusive() {
        val (_, holdingAt) = ipodScrubMirrorMs(ownedPositionMs = 41_500L, committedMs = 40_000L)
        assertFalse(holdingAt)
        val (_, holdingBeyond) = ipodScrubMirrorMs(ownedPositionMs = 41_501L, committedMs = 40_000L)
        assertTrue(holdingBeyond)
    }

    @Test
    fun scrubMirror_backwardSeek_convergesSymmetrically() {
        // Seeking backwards: owned position ahead of target also counts as not yet converged.
        val (mirror, holding) = ipodScrubMirrorMs(ownedPositionMs = 60_000L, committedMs = 30_000L)
        assertEquals(30_000L, mirror)
        assertTrue(holding)
    }

    // ── ipodDisplayedProgressMs ──

    @Test
    fun displayedProgress_dragOrPending_freezesAtScrubTime() {
        val dragging = ipodDisplayedProgressMs(
            ownedPositionMs = 10_000L,
            scrubTimeMs = 80_000L,
            pendingScrubMs = null,
            dragging = true,
            committedScrubMs = null,
        )
        assertEquals(80_000L, dragging.positionMs)
        assertTrue(dragging.holding)
        val pending = ipodDisplayedProgressMs(
            ownedPositionMs = 10_000L,
            scrubTimeMs = 81_000L,
            pendingScrubMs = 81_000L,
            dragging = false,
            committedScrubMs = null,
        )
        assertEquals(81_000L, pending.positionMs)
        assertTrue(pending.holding)
    }

    @Test
    fun displayedProgress_tapSeekCommit_holdsWhileOwnedStale() {
        val displayed = ipodDisplayedProgressMs(
            ownedPositionMs = 25_000L,
            scrubTimeMs = 201_000L,
            pendingScrubMs = null,
            dragging = false,
            committedScrubMs = 201_000L,
        )
        assertEquals(201_000L, displayed.positionMs)
        assertTrue(displayed.holding)
    }

    @Test
    fun displayedProgress_converged_followsOwned() {
        val displayed = ipodDisplayedProgressMs(
            ownedPositionMs = 201_400L,
            scrubTimeMs = 201_000L,
            pendingScrubMs = null,
            dragging = false,
            committedScrubMs = 201_000L,
        )
        assertEquals(201_400L, displayed.positionMs)
        assertFalse(displayed.holding)
    }

    @Test
    fun displayedProgress_noCommit_followsOwned() {
        val displayed = ipodDisplayedProgressMs(
            ownedPositionMs = 12_000L,
            scrubTimeMs = 99_000L,
            pendingScrubMs = null,
            dragging = false,
            committedScrubMs = null,
        )
        assertEquals(12_000L, displayed.positionMs)
        assertFalse(displayed.holding)
    }

    @Test
    fun displayedProgress_backwardSeek_holdsAtCommitTarget() {
        val displayed = ipodDisplayedProgressMs(
            ownedPositionMs = 60_000L,
            scrubTimeMs = 30_000L,
            pendingScrubMs = null,
            dragging = false,
            committedScrubMs = 30_000L,
        )
        assertEquals(30_000L, displayed.positionMs)
        assertTrue(displayed.holding)
    }

    // ── ipodVisibleControlLane with drag pinning ──

    @Test
    fun visibleLane_pinnedDragWinsOverEverything() {
        assertEquals(
            IpodControlLane.Normal,
            ipodVisibleControlLane(true, true, IpodControlLane.Normal),
        )
        assertEquals(
            IpodControlLane.Scrub,
            ipodVisibleControlLane(true, false, IpodControlLane.Scrub),
        )
    }

    @Test
    fun visibleLane_unpinnedKeepsUpstreamPriority() {
        assertEquals(IpodControlLane.Normal, ipodVisibleControlLane(false, false, null))
        assertEquals(IpodControlLane.Volume, ipodVisibleControlLane(false, true, null))
        assertEquals(IpodControlLane.Scrub, ipodVisibleControlLane(true, true, null))
    }

    // ── IpodNowPlayingControlState drag lifecycle ──

    private fun newState(
        queueId: Long = 7L,
        onSeek: (Long, Long) -> Unit = { _, _ -> },
    ): IpodNowPlayingControlState {
        val seeks = mutableListOf<Pair<Long, Long>>()
        return IpodNowPlayingControlState(
            queueId = queueId,
            scrubbingState = mutableStateOf(false),
            scrubTimeState = mutableStateOf(0L),
            pendingScrubState = mutableStateOf(null),
            volumeUiState = mutableStateOf(IpodVolumeUiState()),
            wheelVolumeState = mutableStateOf(null),
            draggingLaneState = mutableStateOf(null),
            dragEnteredScrubState = mutableStateOf(false),
            committedScrubState = mutableStateOf(null),
            seekInvoker = onSeek,
        ).also { seeks.clear() }
    }

    private fun displayedOf(
        state: IpodNowPlayingControlState,
        ownedPositionMs: Long,
    ): IpodDisplayedProgress = ipodDisplayedProgressMs(
        ownedPositionMs = ownedPositionMs,
        scrubTimeMs = state.scrubTimeMs,
        pendingScrubMs = state.pendingScrubMs,
        dragging = state.dragging,
        committedScrubMs = state.committedScrubMs,
    )

    @Test
    fun startDrag_entersScrubAndPinsLane() {
        val state = newState()
        state.startDrag(IpodControlLane.Normal, 0.5f, 200_000L)
        assertTrue(state.scrubbing)
        assertTrue(state.dragEnteredScrub)
        assertEquals(IpodControlLane.Normal, state.draggingLane)
        assertEquals(100_000L, state.scrubTimeMs)
        assertFalse(state.volumeState.enabled)
    }

    @Test
    fun startDrag_whileWheelScrubbing_doesNotOwnTheExit() {
        val state = newState()
        state.toggleScrub(30_000L) { _, _ -> }
        state.startDrag(IpodControlLane.Scrub, 0.5f, 200_000L)
        assertTrue(state.scrubbing)
        assertFalse(state.dragEnteredScrub)
    }

    @Test
    fun dragTo_movesPreviewWithoutCommit() {
        val state = newState()
        state.startDrag(IpodControlLane.Normal, 0.5f, 200_000L)
        state.dragTo(0.25f, 200_000L)
        assertEquals(50_000L, state.scrubTimeMs)
        assertNull(state.pendingScrubMs)
    }

    @Test
    fun endDrag_releaseCommitsAndExitsDragEnteredScrub() {
        var seeked: Pair<Long, Long>? = null
        val state = newState(onSeek = { pos, owner -> seeked = pos to owner })
        state.startDrag(IpodControlLane.Normal, 0.5f, 200_000L)
        state.dragTo(0.75f, 200_000L)
        state.endDrag(commit = true)
        assertEquals(150_000L to 7L, seeked)
        assertFalse(state.scrubbing)
        assertNull(state.draggingLane)
        assertEquals(150_000L, state.committedScrubMs)
        assertTrue(state.volumeState.enabled)
    }

    @Test
    fun endDrag_releaseInsideWheelScrub_staysScrubbing() {
        var seeked: Pair<Long, Long>? = null
        val state = newState(onSeek = { pos, owner -> seeked = pos to owner })
        state.toggleScrub(30_000L) { _, _ -> }
        state.startDrag(IpodControlLane.Scrub, 0.5f, 200_000L)
        state.endDrag(commit = true)
        assertEquals(100_000L to 7L, seeked)
        // The wheel owned scrub mode before the drag: release must not strand-exit it.
        assertTrue(state.scrubbing)
    }

    @Test
    fun endDrag_cancelled_commitsNothingButStillExits() {
        var seeked: Pair<Long, Long>? = null
        val state = newState(onSeek = { pos, owner -> seeked = pos to owner })
        state.startDrag(IpodControlLane.Normal, 0.5f, 200_000L)
        state.endDrag(commit = false)
        assertNull(seeked)
        assertFalse(state.scrubbing)
        assertNull(state.draggingLane)
        assertNull(state.committedScrubMs)
    }

    @Test
    fun rotateScrub_clampTickDoesNotRearmPendingSeek() {
        val state = newState()
        state.toggleScrub(0L) { _, _ -> }
        assertEquals(0L, state.scrubTimeMs)
        assertNull(state.pendingScrubMs)
        state.rotateScrub(120_000L, -1)
        assertEquals(0L, state.scrubTimeMs)
        assertNull(state.pendingScrubMs)
        state.rotateScrub(120_000L, 1)
        assertEquals(1_000L, state.scrubTimeMs)
        assertEquals(1_000L, state.pendingScrubMs)
        state.pendingScrubMs = null
        state.rotateScrub(120_000L, 1)
        assertEquals(2_000L, state.pendingScrubMs)
    }

    @Test
    fun rotateScrub_duringDrag_isIgnored() {
        val state = newState()
        state.startDrag(IpodControlLane.Normal, 0.5f, 200_000L)
        state.rotateScrub(200_000L, 1)
        assertEquals(100_000L, state.scrubTimeMs)
        assertNull(state.pendingScrubMs)
    }

    @Test
    fun toggleScrub_duringDrag_isIgnored() {
        val state = newState()
        state.startDrag(IpodControlLane.Normal, 0.5f, 200_000L)
        state.toggleScrub(0L) { _, _ -> }
        assertTrue(state.scrubbing)
        assertEquals(IpodControlLane.Normal, state.draggingLane)
    }

    @Test
    fun startDrag_cancelsPendingWheelCommit() {
        val state = newState()
        state.toggleScrub(30_000L) { _, _ -> }
        state.rotateScrub(200_000L, 1)
        assertEquals(31_000L, state.pendingScrubMs)
        state.startDrag(IpodControlLane.Scrub, 0.5f, 200_000L)
        assertNull(state.pendingScrubMs)
    }

    @Test
    fun freshState_isNotScrubbing_ownerIsVolume() {
        val state = newState()
        assertFalse(state.scrubbing)
        assertEquals(
            IpodNowPlayingRotationOwner.Volume,
            ipodNowPlayingRotationOwner(overlayOpen = false, actionsOpen = false, scrubbing = state.scrubbing),
        )
        assertEquals(
            IpodControlLane.Normal,
            ipodVisibleControlLane(state.scrubbing, state.volumeState.active),
        )
    }

    @Test
    fun drag_makesRotationOwnerScrubSoVolumeIsNotSelected() {
        val state = newState()
        state.startDrag(IpodControlLane.Normal, 0.5f, 200_000L)
        assertEquals(
            IpodNowPlayingRotationOwner.Scrub,
            ipodNowPlayingRotationOwner(overlayOpen = false, actionsOpen = false, scrubbing = state.scrubbing),
        )
        state.rotateScrub(200_000L, 1)
        assertEquals(100_000L, state.scrubTimeMs)
        assertNull(state.pendingScrubMs)
    }

    @Test
    fun endDrag_commitTrue_setsCommittedEvenAfterExitingScrub() {
        val state = newState()
        state.startDrag(IpodControlLane.Normal, 0.25f, 200_000L)
        state.dragTo(0.9f, 200_000L)
        state.endDrag(commit = true)
        assertFalse(state.scrubbing)
        assertEquals(180_000L, state.committedScrubMs)
        assertEquals(180_000L, state.scrubTimeMs)
    }

    @Test
    fun endDrag_commitFalse_displayReturnsToOwned() {
        val owned = 25_000L
        val state = newState()
        state.startDrag(IpodControlLane.Normal, 0.9f, 200_000L)
        state.endDrag(commit = false)
        assertNull(state.committedScrubMs)
        val displayed = displayedOf(state, owned)
        assertEquals(owned, displayed.positionMs)
        assertFalse(displayed.holding)
    }

    @Test
    fun tapSeek_normalLaneHoldsCommit_notStaleOwned() {
        val owned = 25_000L
        val state = newState()
        state.startDrag(IpodControlLane.Normal, 0.1f, 216_000L)
        state.dragTo(0.9f, 216_000L)
        state.endDrag(commit = true)
        val displayed = displayedOf(state, owned)
        assertEquals(state.committedScrubMs, displayed.positionMs)
        assertTrue(displayed.holding)
        assertNotEquals(owned, displayed.positionMs)
        assertFalse(state.scrubbing)
        assertNull(state.draggingLane)
    }

    @Test
    fun applyProgressMirror_holdsWhileOwnedStale_thenClearsOnConvergence() {
        val owned = 25_000L
        val state = newState()
        state.startDrag(IpodControlLane.Normal, 0.9f, 200_000L)
        state.endDrag(commit = true)
        val committed = state.committedScrubMs
        assertEquals(180_000L, committed)
        state.applyProgressMirror(owned)
        assertEquals(committed, state.committedScrubMs)
        assertEquals(committed, state.scrubTimeMs)
        val holding = displayedOf(state, owned)
        assertEquals(committed, holding.positionMs)
        assertTrue(holding.holding)

        val convergedOwned = 180_400L
        state.applyProgressMirror(convergedOwned)
        assertNull(state.committedScrubMs)
        assertEquals(convergedOwned, state.scrubTimeMs)
        val live = displayedOf(state, convergedOwned)
        assertEquals(convergedOwned, live.positionMs)
        assertFalse(live.holding)
    }

    @Test
    fun applyProgressMirror_freezeDuringDrag() {
        val state = newState()
        state.startDrag(IpodControlLane.Normal, 0.5f, 200_000L)
        state.applyProgressMirror(0L)
        assertEquals(100_000L, state.scrubTimeMs)
        assertNull(state.committedScrubMs)
    }

    @Test
    fun applyProgressMirror_backwardSeekStillHolds() {
        val state = newState()
        state.startDrag(IpodControlLane.Normal, 0.75f, 200_000L)
        state.dragTo(0.15f, 200_000L)
        state.endDrag(commit = true)
        assertEquals(30_000L, state.committedScrubMs)
        state.applyProgressMirror(60_000L)
        assertEquals(30_000L, state.committedScrubMs)
        assertEquals(30_000L, state.scrubTimeMs)
    }

    @Test
    fun toggleScrub_exitFlushesPending_retargetsCommitted() {
        var seeked: Pair<Long, Long>? = null
        val state = newState(onSeek = { pos, owner -> seeked = pos to owner })
        state.toggleScrub(10_000L) { _, _ -> }
        state.committedScrubMs = 10_000L
        state.scrubTimeMs = 40_000L
        state.pendingScrubMs = 40_000L
        val owned = 10_000L
        state.toggleScrub(owned) { pos, owner -> seeked = pos to owner }
        assertFalse(state.scrubbing)
        assertNull(state.pendingScrubMs)
        assertEquals(40_000L, state.committedScrubMs)
        assertEquals(40_000L to 7L, seeked)
        val displayed = displayedOf(state, owned)
        assertEquals(40_000L, displayed.positionMs)
        assertTrue(displayed.holding)
    }

    @Test
    fun closeScrubAndFlush_retargetsCommittedFromPending() {
        var seeked: Pair<Long, Long>? = null
        val state = newState()
        state.toggleScrub(10_000L) { _, _ -> }
        state.committedScrubMs = 10_000L
        state.scrubTimeMs = 40_000L
        state.pendingScrubMs = 40_000L
        state.closeScrubAndFlush { pos, owner -> seeked = pos to owner }
        assertFalse(state.scrubbing)
        assertNull(state.pendingScrubMs)
        assertEquals(40_000L, state.committedScrubMs)
        assertEquals(40_000L to 7L, seeked)
        val displayed = displayedOf(state, 10_000L)
        assertEquals(40_000L, displayed.positionMs)
        assertTrue(displayed.holding)
    }

    @Test
    fun toggleScrub_exitWithNoPending_keepsCommittedHold() {
        val state = newState()
        state.toggleScrub(10_000L) { _, _ -> }
        state.committedScrubMs = 40_000L
        state.scrubTimeMs = 40_000L
        assertNull(state.pendingScrubMs)
        var seeked: Pair<Long, Long>? = null
        state.toggleScrub(10_000L) { pos, owner -> seeked = pos to owner }
        assertNull(seeked)
        assertEquals(40_000L, state.committedScrubMs)
        val displayed = displayedOf(state, 10_000L)
        assertEquals(40_000L, displayed.positionMs)
        assertTrue(displayed.holding)
    }

    @Test
    fun closeScrubAndFlush_noPending_keepsCommittedHold() {
        val state = newState()
        state.toggleScrub(10_000L) { _, _ -> }
        state.committedScrubMs = 40_000L
        state.scrubTimeMs = 40_000L
        var seeked: Pair<Long, Long>? = null
        state.closeScrubAndFlush { pos, owner -> seeked = pos to owner }
        assertNull(seeked)
        assertEquals(40_000L, state.committedScrubMs)
        val displayed = displayedOf(state, 10_000L)
        assertEquals(40_000L, displayed.positionMs)
        assertTrue(displayed.holding)
    }

    @Test
    fun toggleScrub_enterSeedsDisplayedHold_notStaleOwned() {
        val owned = 25_000L
        val committed = 180_000L
        val state = newState()
        state.committedScrubMs = committed
        state.scrubTimeMs = committed
        state.toggleScrub(owned) { _, _ -> }
        assertTrue(state.scrubbing)
        assertEquals(committed, state.scrubTimeMs)
        assertNotEquals(owned, state.scrubTimeMs)
        state.rotateScrub(200_000L, 1)
        assertEquals(181_000L, state.scrubTimeMs)
        assertEquals(181_000L, state.pendingScrubMs)
    }

    @Test
    fun pinnedDragLane_isTheOnlyDragTarget() {
        assertTrue(
            ipodLaneAcceptsDrag(
                IpodControlLane.Normal,
                ipodVisibleControlLane(true, true, IpodControlLane.Normal),
            ),
        )
        assertFalse(
            ipodLaneAcceptsDrag(
                IpodControlLane.Scrub,
                ipodVisibleControlLane(true, true, IpodControlLane.Normal),
            ),
        )
    }

    // ── Scrub idle auto-exit timeout ──

    @Test
    fun scrubTimeoutThreshold_isExact4000ms() {
        assertEquals(4_000L, IPOD_SCRUB_IDLE_TIMEOUT_MS)
        assertFalse(ipodScrubTimeoutElapsed(3_999L))
        assertTrue(ipodScrubTimeoutElapsed(4_000L))
    }

    @Test
    fun timeoutScrub_activeSerialFlushesAndExits_staleSerialIgnored() {
        var seeked: Pair<Long, Long>? = null
        val state = newState()
        assertEquals(0L, state.scrubInteractionSerial)
        state.toggleScrub(10_000L) { _, _ -> }
        assertEquals(1L, state.scrubInteractionSerial)
        state.rotateScrub(120_000L, 1)
        assertEquals(2L, state.scrubInteractionSerial)
        assertEquals(11_000L, state.pendingScrubMs)

        // Stale serial (1L) and zero serial must not exit or flush.
        state.timeoutScrub(0L) { pos, owner -> seeked = pos to owner }
        state.timeoutScrub(1L) { pos, owner -> seeked = pos to owner }
        assertTrue(state.scrubbing)
        assertNull(seeked)
        assertEquals(11_000L, state.pendingScrubMs)

        // Matching serial (2L) flushes pending seek, retargets committedScrubMs, and exits scrub.
        state.timeoutScrub(2L) { pos, owner -> seeked = pos to owner }
        assertFalse(state.scrubbing)
        assertNull(state.pendingScrubMs)
        assertEquals(11_000L, state.committedScrubMs)
        assertEquals(11_000L to 7L, seeked)
        assertTrue(state.volumeState.enabled)
        assertFalse(state.volumeState.active)
    }

    @Test
    fun timeoutScrub_blockedDuringActiveTouchDrag_andEndDragRefreshesSerial() {
        var seeked: Pair<Long, Long>? = null
        val state = newState(onSeek = { pos, owner -> seeked = pos to owner })
        state.toggleScrub(30_000L) { _, _ -> }
        val enterSerial = state.scrubInteractionSerial
        state.startDrag(IpodControlLane.Scrub, 0.5f, 200_000L)

        // Matching serial while dragging must not close scrub.
        state.timeoutScrub(enterSerial) { _, _ -> }
        assertTrue(state.scrubbing)
        assertTrue(state.dragging)

        // Ending drag while still wheel-scrubbing refreshes serial so timer restarts cleanly.
        state.endDrag(commit = true)
        assertTrue(state.scrubbing)
        assertFalse(state.dragging)
        assertEquals(100_000L to 7L, seeked)
        assertEquals(enterSerial + 1L, state.scrubInteractionSerial)

        // Old serial is now stale; new serial closes scrub.
        state.timeoutScrub(enterSerial) { _, _ -> }
        assertTrue(state.scrubbing)
        state.timeoutScrub(state.scrubInteractionSerial) { _, _ -> }
        assertFalse(state.scrubbing)
    }

    @Test
    fun rotateScrub_boundaryTickBumpsInteractionSerialWithoutRearmingPendingSeek() {
        val state = newState()
        state.toggleScrub(0L) { _, _ -> }
        val afterEnter = state.scrubInteractionSerial
        state.rotateScrub(120_000L, -1)
        assertEquals(0L, state.scrubTimeMs)
        assertNull(state.pendingScrubMs)
        assertEquals(afterEnter + 1L, state.scrubInteractionSerial)
    }

    @Test
    fun timeoutScrub_noPending_preservesCommittedHoldAndExits() {
        val state = newState()
        state.toggleScrub(10_000L) { _, _ -> }
        // Simulate 300ms trailing debounce having already committed and cleared pendingScrubMs.
        state.committedScrubMs = 45_000L
        state.scrubTimeMs = 45_000L
        assertNull(state.pendingScrubMs)

        var seeked: Pair<Long, Long>? = null
        state.timeoutScrub(state.scrubInteractionSerial) { pos, owner -> seeked = pos to owner }
        assertNull(seeked)
        assertFalse(state.scrubbing)
        assertTrue(state.volumeState.enabled)
        assertFalse(state.volumeState.active)
        assertEquals(45_000L, state.committedScrubMs)
        val displayed = displayedOf(state, ownedPositionMs = 10_000L)
        assertEquals(45_000L, displayed.positionMs)
        assertTrue(displayed.holding)
    }
}
