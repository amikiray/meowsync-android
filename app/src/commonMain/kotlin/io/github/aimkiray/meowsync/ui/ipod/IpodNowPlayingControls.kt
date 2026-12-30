package io.github.aimkiray.meowsync.ui.ipod

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import io.github.aimkiray.meowsync.core.playback.IPOD_VOLUME_VISIBLE_MS
import io.github.aimkiray.meowsync.core.playback.PlaybackUiState
import io.github.aimkiray.meowsync.core.playback.ipodWheelVolume
import kotlin.math.abs
import kotlinx.coroutines.delay

/** Authentic iPod Classic idle timeout before scrub mode auto-exits to normal playback. */
internal const val IPOD_SCRUB_IDLE_TIMEOUT_MS = 4_000L

/** Safety release timeout for a committed seek that never converges (matches PlayerSeekBar). */
internal const val IPOD_COMMITTED_SCRUB_TIMEOUT_MS = 1_500L

internal fun ipodScrubTimeoutElapsed(elapsedMs: Long): Boolean =
    elapsedMs >= IPOD_SCRUB_IDLE_TIMEOUT_MS

/**
 * Shared scrub/volume control state for iPod Now Playing surfaces. It owns no
 * wheel registration by itself: callers remain responsible for their single
 * frame owner and branch into these methods from that owner.
 */
class IpodNowPlayingControlState internal constructor(
    val queueId: Long,
    scrubbingState: MutableState<Boolean>,
    scrubTimeState: MutableState<Long>,
    pendingScrubState: MutableState<Long?>,
    volumeUiState: MutableState<IpodVolumeUiState>,
    wheelVolumeState: MutableState<Float?>,
    draggingLaneState: MutableState<IpodControlLane?>,
    dragEnteredScrubState: MutableState<Boolean>,
    committedScrubState: MutableState<Long?>,
    /**
     * Stable self-updating seek invoker captured at remember time (reads the
     * latest callback through rememberUpdatedState), so touch-drag commits need
     * no callback plumbing through the lane composables.
     */
    private val seekInvoker: (Long, Long) -> Unit,
    scrubInteractionSerialState: MutableState<Long> = mutableStateOf(0L),
    committedScrubSerialState: MutableState<Long> = mutableStateOf(0L),
) {
    var scrubbing by scrubbingState
    var scrubTimeMs by scrubTimeState
    var pendingScrubMs by pendingScrubState
    var volumeState by volumeUiState
    var wheelVolume by wheelVolumeState
    var scrubInteractionSerial by scrubInteractionSerialState
    internal var committedScrubSerial by committedScrubSerialState

    /** True while a local wheel volume step has not yet been mirrored by playback.volume. */
    var wheelVolumePending: Boolean = false

    /**
     * Last fired commit target awaiting playback convergence. Upstream clears
     * `isActive` only after `await seekToTime` resolves, so its mirror never
     * snaps backwards; our seek is fire-and-forget with a polled position, so
     * the mirror holds at the commit target until the owned position catches up.
     */
    var committedScrubMs by committedScrubState

    /** Lane the active touch drag pinned, null when no finger is on a bar. */
    var draggingLane by draggingLaneState

    /** Whether the active drag itself entered scrub mode (vs. wheel already scrubbing). */
    var dragEnteredScrub by dragEnteredScrubState

    val dragging: Boolean get() = draggingLane != null

    /**
     * Raw-direction scrub ownership: exactly one second per wheel tick. Wheel
     * rotation during a touch drag is ignored — the finger owns the scrub
     * position for the duration of the gesture (documented arbitration).
     */
    fun rotateScrub(durationMs: Long, direction: Int) {
        if (durationMs <= 0L) return
        if (dragging) return
        scrubInteractionSerial += 1
        val next = ipodNowPlayingScrubPositionMs(scrubTimeMs, durationMs, direction)
        if (next == scrubTimeMs) return
        scrubTimeMs = next
        pendingScrubMs = next
    }

    /** Raw-direction volume ownership: exactly one 0.04 step per wheel tick. */
    fun rotateVolume(
        playbackVolume: Float,
        direction: Int,
        onVolumeChange: (Float) -> Unit,
    ) {
        val wasEnabled = volumeState.enabled
        volumeState = reduceIpodVolumeEvent(volumeState, IpodVolumeEvent.Rotate)
        if (wasEnabled) {
            val current = wheelVolume ?: playbackVolume
            val nextVolume = ipodWheelVolume(current, direction)
            wheelVolume = nextVolume
            if (nextVolume != current) wheelVolumePending = true
            onVolumeChange(nextVolume)
        }
    }

    /**
     * Touch drag start on one lane's bar. Entering scrub mode reuses the exact
     * wheel-scrub ownership semantics (volume disabled+hidden), but the gesture
     * is self-contained: if the drag itself entered scrub, [endDrag] exits it
     * again on release. Any pending wheel trailing seek is cancelled — the
     * finger supersedes it (keying the debounce effect off the nullable value
     * makes the null assignment itself the cancellation).
     */
    fun startDrag(lane: IpodControlLane, fraction: Float, durationMs: Long) {
        if (durationMs <= 0L) return
        if (dragging) return
        pendingScrubMs = null
        dragEnteredScrub = !scrubbing
        if (!scrubbing) {
            volumeState = reduceIpodVolumeEvent(volumeState, IpodVolumeEvent.EnterScrub)
            scrubbing = true
        }
        draggingLane = lane
        scrubTimeMs = ipodBarDragPositionMs(fraction, durationMs)
    }

    /** Touch drag move: live preview only — never arms a trailing commit. */
    fun dragTo(fraction: Float, durationMs: Long) {
        if (!dragging || durationMs <= 0L) return
        scrubTimeMs = ipodBarDragPositionMs(fraction, durationMs)
    }

    /**
     * Touch drag end: a normal release commits the final position immediately
     * (no debounce — the gesture itself is the commit signal); a cancelled
     * gesture commits nothing. A drag that itself entered scrub mode exits it
     * here, so pure-touch users never strand the wheel in scrub ownership.
     */
    fun endDrag(commit: Boolean) {
        if (!dragging) return
        draggingLane = null
        if (commit) {
            pendingScrubMs = null
            commitScrub(scrubTimeMs)
            seekInvoker(scrubTimeMs, queueId)
        }
        if (dragEnteredScrub) {
            volumeState = reduceIpodVolumeEvent(volumeState, IpodVolumeEvent.ExitScrub)
            scrubbing = false
        } else if (scrubbing) {
            scrubInteractionSerial += 1
        }
        dragEnteredScrub = false
    }

    /** Center toggles scrub; leaving scrub flushes any pending target immediately. */
    fun toggleScrub(ownedPositionMs: Long, onSeek: (Long, Long) -> Unit) {
        // Center presses mid-drag would corrupt the gesture's lane pinning and
        // self-contained exit bookkeeping; the finger owns scrub until release.
        if (dragging) return
        if (scrubbing) {
            volumeState = reduceIpodVolumeEvent(volumeState, IpodVolumeEvent.ExitScrub)
            flushPendingSeek(onSeek)
            scrubbing = false
        } else {
            volumeState = reduceIpodVolumeEvent(volumeState, IpodVolumeEvent.EnterScrub)
            // Seed from the displayed hold, never raw owned: a tap-seek commit
            // can still be in flight with owned sitting at the old poll.
            scrubTimeMs = ipodDisplayedProgressMs(
                ownedPositionMs = ownedPositionMs,
                scrubTimeMs = scrubTimeMs,
                pendingScrubMs = pendingScrubMs,
                dragging = dragging,
                committedScrubMs = committedScrubMs,
            ).positionMs
            scrubbing = true
            scrubInteractionSerial += 1
        }
    }

    /**
     * Idle auto-exit for wheel scrub: closes scrub and flushes any pending seek
     * only when still scrubbing, not touch-dragging, and [serial] matches the
     * latest scrub interaction.
     */
    fun timeoutScrub(serial: Long, onSeek: (Long, Long) -> Unit) {
        if (!scrubbing || dragging || serial == 0L || serial != scrubInteractionSerial) return
        closeScrubAndFlush(onSeek)
    }

    /** Actions/open-overlay paths leave scrub with the same flush semantics as center-exit. */
    fun closeScrubAndFlush(onSeek: (Long, Long) -> Unit) {
        if (!scrubbing) return
        volumeState = reduceIpodVolumeEvent(volumeState, IpodVolumeEvent.ExitScrub)
        flushPendingSeek(onSeek)
        scrubbing = false
    }

    /** Record a fired seek target and bump its serial so safety timeouts restart cleanly. */
    internal fun commitScrub(targetMs: Long) {
        committedScrubMs = targetMs
        committedScrubSerial += 1
    }

    /**
     * Safety release for [committedScrubMs]: when playback is detached, a seek
     * fails, or the player clamps outside the convergence window, drop the hold
     * and refresh the mirror from live [ownedPositionMs].
     */
    internal fun releaseStaleCommittedScrub(
        ownedPositionMs: Long,
        expectedSerial: Long? = null,
    ) {
        if (committedScrubMs == null) return
        if (expectedSerial != null && expectedSerial != committedScrubSerial) return
        committedScrubMs = null
        applyProgressMirror(ownedPositionMs)
    }

    /**
     * Immediate flush of a trailing wheel seek. Retargets [committedScrubMs] so
     * the displayed hold follows the flushed position, not a leftover earlier
     * commit. A clean exit with nothing pending leaves the last fired hold.
     */
    private fun flushPendingSeek(onSeek: (Long, Long) -> Unit) {
        val pending = pendingScrubMs ?: return
        commitScrub(pending)
        onSeek(pending, queueId)
        pendingScrubMs = null
    }
}

/**
 * Remember control state scoped to this Now Playing / Cover Flow Playing
 * interaction: returning to the surface always starts in volume ownership with
 * the normal progress lane. Volume timeout is exactly 3000 ms per serial, and
 * the scrub seek trailing debounce is 300 ms.
 */
@Composable
fun rememberIpodNowPlayingControlState(
    queueId: Long,
    playback: PlaybackUiState,
    ownedPositionMs: Long,
    onSeek: (Long, Long) -> Unit,
): IpodNowPlayingControlState {
    val scrubbingState = remember(queueId) { mutableStateOf(false) }
    val scrubTimeState = remember(queueId) { mutableStateOf(ownedPositionMs) }
    val pendingScrubState = remember(queueId) { mutableStateOf<Long?>(null) }
    val volumeUiState = remember(queueId) { mutableStateOf(IpodVolumeUiState()) }
    val wheelVolumeState = remember(queueId) { mutableStateOf<Float?>(null) }
    val draggingLaneState = remember(queueId) { mutableStateOf<IpodControlLane?>(null) }
    val dragEnteredScrubState = remember(queueId) { mutableStateOf(false) }
    val committedScrubState = remember(queueId) { mutableStateOf<Long?>(null) }
    val scrubInteractionSerialState = remember(queueId) { mutableStateOf(0L) }
    val committedScrubSerialState = remember(queueId) { mutableStateOf(0L) }
    // Non-delegated State object: the invoker lambda is captured once inside
    // remember(queueId) and must read the latest callback through the stable
    // state instance, never close over the first composition's callback.
    val onSeekState = rememberUpdatedState(onSeek)
    val state = remember(queueId) {
        IpodNowPlayingControlState(
            queueId = queueId,
            scrubbingState = scrubbingState,
            scrubTimeState = scrubTimeState,
            pendingScrubState = pendingScrubState,
            volumeUiState = volumeUiState,
            wheelVolumeState = wheelVolumeState,
            draggingLaneState = draggingLaneState,
            dragEnteredScrubState = dragEnteredScrubState,
            committedScrubState = committedScrubState,
            seekInvoker = { pos, owner -> onSeekState.value(pos, owner) },
            scrubInteractionSerialState = scrubInteractionSerialState,
            committedScrubSerialState = committedScrubSerialState,
        )
    }

    LaunchedEffect(playback.volume, queueId) {
        if (ipodShouldAcceptPlaybackVolume(
                playback.volume,
                state.wheelVolume,
                state.wheelVolumePending,
            )
        ) {
            state.wheelVolume = playback.volume
            state.wheelVolumePending = false
        }
    }
    // Safety release: if the player is detached or a volume write fails without echoing
    // playback.volume, never keep wheelVolumePending latched forever.
    val latestPlaybackVolume = rememberUpdatedState(playback.volume)
    LaunchedEffect(state.volumeState.interactionSerial, queueId) {
        if (!state.wheelVolumePending) return@LaunchedEffect
        delay(1_500L)
        if (state.wheelVolumePending) {
            state.wheelVolumePending = false
            state.wheelVolume = latestPlaybackVolume.value
        }
    }
    LaunchedEffect(state.volumeState.interactionSerial, queueId) {
        val serial = state.volumeState.interactionSerial
        if (!state.volumeState.enabled || serial == 0L) return@LaunchedEffect
        delay(IPOD_VOLUME_VISIBLE_MS)
        state.volumeState = reduceIpodVolumeEvent(state.volumeState, IpodVolumeEvent.Timeout(serial))
    }
    // Upstream `isActive` semantics exactly: the scrubber position mirrors live
    // playback whenever no commit is in flight — even while scrub mode stays
    // engaged — so continued rotation after a committed seek increments from the
    // advancing playback position, never from the stale last target. A pending
    // trailing seek or an active touch drag freezes the mirror, and a fired
    // commit (wheel or touch-drag) holds until the polled playback position
    // converges (upstream awaits the seek; ours is fire-and-forget).
    LaunchedEffect(
        ownedPositionMs,
        state.pendingScrubMs,
        state.draggingLane,
        state.committedScrubMs,
        queueId,
    ) {
        state.applyProgressMirror(ownedPositionMs)
    }
    val latestOwnedPositionMs = rememberUpdatedState(ownedPositionMs)
    LaunchedEffect(state.committedScrubMs, state.committedScrubSerial, queueId) {
        if (state.committedScrubMs == null) return@LaunchedEffect
        val serial = state.committedScrubSerial
        delay(IPOD_COMMITTED_SCRUB_TIMEOUT_MS)
        state.releaseStaleCommittedScrub(latestOwnedPositionMs.value, expectedSerial = serial)
    }
    LaunchedEffect(state.pendingScrubMs, queueId) {
        val target = state.pendingScrubMs ?: return@LaunchedEffect
        delay(300)
        state.commitScrub(target)
        onSeekState.value(target, queueId)
        if (state.pendingScrubMs == target) state.pendingScrubMs = null
    }
    LaunchedEffect(state.scrubbing, state.scrubInteractionSerial, state.dragging, queueId) {
        val serial = state.scrubInteractionSerial
        if (!state.scrubbing || state.dragging || serial <= 0L) return@LaunchedEffect
        delay(IPOD_SCRUB_IDLE_TIMEOUT_MS)
        state.timeoutScrub(serial) { pos, owner -> onSeekState.value(pos, owner) }
    }
    return state
}

/**
 * Post-commit mirror decision for fire-and-forget seeks (wheel-scrub and
 * touch-drag). Until owned playback converges within the window the mirror
 * holds at the commit target; once converged it follows live playback.
 * Returns mirrorMs to holding-flag.
 */
internal fun ipodScrubMirrorMs(
    ownedPositionMs: Long,
    committedMs: Long,
    windowMs: Long = IPOD_SCRUB_CONVERGENCE_WINDOW_MS,
): Pair<Long, Boolean> =
    if (abs(ownedPositionMs - committedMs) <= windowMs) {
        ownedPositionMs to false
    } else {
        committedMs to true
    }

internal const val IPOD_SCRUB_CONVERGENCE_WINDOW_MS = 1_500L

/**
 * Displayed progress for both Now Playing lanes: freeze at the finger or
 * trailing-seek target, hold at a fire-and-forget commit until owned
 * playback converges, otherwise follow live owned. Callers clear
 * [IpodNowPlayingControlState.committedScrubMs] only when [holding] is false.
 */
internal data class IpodDisplayedProgress(
    val positionMs: Long,
    val holding: Boolean,
)

internal fun ipodDisplayedProgressMs(
    ownedPositionMs: Long,
    scrubTimeMs: Long,
    pendingScrubMs: Long?,
    dragging: Boolean,
    committedScrubMs: Long?,
): IpodDisplayedProgress {
    if (dragging || pendingScrubMs != null) {
        return IpodDisplayedProgress(positionMs = scrubTimeMs, holding = true)
    }
    val committed = committedScrubMs ?: return IpodDisplayedProgress(
        positionMs = ownedPositionMs,
        holding = false,
    )
    val (mirror, holding) = ipodScrubMirrorMs(ownedPositionMs, committed)
    return IpodDisplayedProgress(positionMs = mirror, holding = holding)
}

/** Apply [ipodDisplayedProgressMs] to scrub state. Freeze while pending or dragging. */
internal fun IpodNowPlayingControlState.applyProgressMirror(ownedPositionMs: Long) {
    if (pendingScrubMs != null || dragging) return
    val displayed = ipodDisplayedProgressMs(
        ownedPositionMs = ownedPositionMs,
        scrubTimeMs = scrubTimeMs,
        pendingScrubMs = pendingScrubMs,
        dragging = dragging,
        committedScrubMs = committedScrubMs,
    )
    scrubTimeMs = displayed.positionMs
    if (!displayed.holding) committedScrubMs = null
}

/**
 * Authentic 3-lane control strip (Normal / Scrub / Volume) with 300 ms horizontal
 * slide transitions shared by Player and Cover Flow embedded playing.
 */
@Composable
fun IpodNowPlayingControlLanes(
    state: IpodNowPlayingControlState,
    playback: PlaybackUiState,
    ownedPositionMs: Long,
    modifier: Modifier = Modifier,
) {
    val duration = playback.durationMs
    val latestDuration by rememberUpdatedState(duration)
    val visibleLane = ipodVisibleControlLane(
        scrubbing = state.scrubbing,
        volumeActive = state.volumeState.active,
        pinnedLane = state.draggingLane,
    )
    // Touch drag wiring: pinnedLane keeps whichever lane the finger landed on
    // stationary at 0% for the duration of the gesture so local x never drifts.
    // Callback instances are keyed only on state (reading latestDuration inside)
    // so pointerInput never restarts mid-gesture when playback duration updates.
    val normalDragCallbacks = remember(state) {
        IpodBarDragCallbacks(
            onDown = { fraction -> state.startDrag(IpodControlLane.Normal, fraction, latestDuration) },
            onDrag = { fraction -> state.dragTo(fraction, latestDuration) },
            onEnd = { commit -> state.endDrag(commit) },
        )
    }
    val scrubDragCallbacks = remember(state) {
        IpodBarDragCallbacks(
            onDown = { fraction -> state.startDrag(IpodControlLane.Scrub, fraction, latestDuration) },
            onDrag = { fraction -> state.dragTo(fraction, latestDuration) },
            onEnd = { commit -> state.endDrag(commit) },
        )
    }
    val displayedPositionMs = ipodDisplayedProgressMs(
        ownedPositionMs = ownedPositionMs,
        scrubTimeMs = state.scrubTimeMs,
        pendingScrubMs = state.pendingScrubMs,
        dragging = state.dragging,
        committedScrubMs = state.committedScrubMs,
    ).positionMs
    val elapsedText = ipodNowPlayingFormatDurationMs(displayedPositionMs)
    val remainingText = if (duration > 0L) {
        "−${ipodNowPlayingFormatDurationMs((duration - displayedPositionMs).coerceAtLeast(0L))}"
    } else {
        "--:--"
    }
    val progressFraction = ipodProgressFraction(displayedPositionMs, duration)
    // Snap the fill/diamond to the finger or commit target; resume the 100 ms
    // transition only for live owned playback after the hold clears.
    val animateProgressFraction = !state.dragging && state.committedScrubMs == null
    Box(modifier.clipToBounds()) {
        IpodControlLaneBox(
            lane = IpodControlLane.Normal,
            visibleLane = visibleLane,
            modifier = Modifier.fillMaxSize(),
        ) {
            IpodProgressRow(
                elapsed = elapsedText,
                remaining = remainingText,
                fraction = progressFraction,
                scrubbing = false,
                labelWidth = IpodProgressLabelWidth,
                animateFraction = animateProgressFraction,
                dragCallbacks = if (ipodLaneAcceptsDrag(IpodControlLane.Normal, visibleLane)) {
                    normalDragCallbacks
                } else {
                    null
                },
            )
        }
        IpodControlLaneBox(
            lane = IpodControlLane.Scrub,
            visibleLane = visibleLane,
            modifier = Modifier.fillMaxSize(),
        ) {
            IpodProgressRow(
                elapsed = elapsedText,
                remaining = remainingText,
                fraction = progressFraction,
                scrubbing = true,
                labelWidth = IpodProgressLabelWidth,
                animateFraction = animateProgressFraction,
                dragCallbacks = if (ipodLaneAcceptsDrag(IpodControlLane.Scrub, visibleLane)) {
                    scrubDragCallbacks
                } else {
                    null
                },
            )
        }
        IpodControlLaneBox(
            lane = IpodControlLane.Volume,
            visibleLane = visibleLane,
            modifier = Modifier.fillMaxSize(),
        ) {
            IpodVolumeRow(volume = ipodDisplayedVolume(state.wheelVolume, playback.volume))
        }
    }
}

/** "m:ss" / "h:mm:ss", matching the existing player formatter exactly. */
internal fun ipodNowPlayingFormatDurationMs(ms: Long): String {
    val totalSec = ms.coerceAtLeast(0L) / 1000
    val h = totalSec / 3600
    val m = (totalSec % 3600) / 60
    val s = totalSec % 60
    fun pad2(v: Long) = v.toString().padStart(2, '0')
    return if (h > 0) "$h:${pad2(m)}:${pad2(s)}" else "$m:${pad2(s)}"
}
