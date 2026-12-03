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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import io.github.aimkiray.meowsync.core.playback.IPOD_VOLUME_VISIBLE_MS
import io.github.aimkiray.meowsync.core.playback.PlaybackUiState
import io.github.aimkiray.meowsync.core.playback.ipodWheelVolume
import kotlinx.coroutines.delay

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
) {
    var scrubbing by scrubbingState
    var scrubTimeMs by scrubTimeState
    var pendingScrubMs by pendingScrubState
    var volumeState by volumeUiState
    var wheelVolume by wheelVolumeState

    /** Raw-direction scrub ownership: exactly one second per wheel tick. */
    fun rotateScrub(durationMs: Long, direction: Int) {
        if (durationMs <= 0L) return
        scrubTimeMs = ipodNowPlayingScrubPositionMs(scrubTimeMs, durationMs, direction)
        pendingScrubMs = scrubTimeMs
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
            val nextVolume = ipodWheelVolume(wheelVolume ?: playbackVolume, direction)
            wheelVolume = nextVolume
            onVolumeChange(nextVolume)
        }
    }

    /** Center toggles scrub; leaving scrub flushes any pending target immediately. */
    fun toggleScrub(ownedPositionMs: Long, onSeek: (Long, Long) -> Unit) {
        if (scrubbing) {
            volumeState = reduceIpodVolumeEvent(volumeState, IpodVolumeEvent.ExitScrub)
            pendingScrubMs?.let { onSeek(it, queueId) }
            pendingScrubMs = null
            scrubbing = false
        } else {
            volumeState = reduceIpodVolumeEvent(volumeState, IpodVolumeEvent.EnterScrub)
            scrubTimeMs = ownedPositionMs
            scrubbing = true
        }
    }

    /** Actions/open-overlay paths leave scrub with the same flush semantics as center-exit. */
    fun closeScrubAndFlush(onSeek: (Long, Long) -> Unit) {
        if (!scrubbing) return
        volumeState = reduceIpodVolumeEvent(volumeState, IpodVolumeEvent.ExitScrub)
        pendingScrubMs?.let { onSeek(it, queueId) }
        pendingScrubMs = null
        scrubbing = false
    }
}

/**
 * Remember control state with the same saveability/timing semantics as the
 * original PlayerScreen implementation: scrub flag/time are saveable, volume
 * state is interaction-scoped, timeout is exactly 3000 ms per serial, and the
 * scrub seek trailing debounce is 300 ms.
 */
@Composable
fun rememberIpodNowPlayingControlState(
    queueId: Long,
    playback: PlaybackUiState,
    ownedPositionMs: Long,
    onSeek: (Long, Long) -> Unit,
): IpodNowPlayingControlState {
    val scrubbingState = rememberSaveable(queueId) { mutableStateOf(false) }
    val scrubTimeState = rememberSaveable(queueId) { mutableStateOf(ownedPositionMs) }
    val pendingScrubState = remember(queueId) { mutableStateOf<Long?>(null) }
    val volumeUiState = remember(queueId) { mutableStateOf(IpodVolumeUiState()) }
    val wheelVolumeState = remember(queueId) { mutableStateOf<Float?>(null) }
    val state = remember(queueId) {
        IpodNowPlayingControlState(
            queueId = queueId,
            scrubbingState = scrubbingState,
            scrubTimeState = scrubTimeState,
            pendingScrubState = pendingScrubState,
            volumeUiState = volumeUiState,
            wheelVolumeState = wheelVolumeState,
        )
    }
    val currentOnSeek by rememberUpdatedState(onSeek)

    LaunchedEffect(playback.volume, queueId) {
        state.wheelVolume = playback.volume
    }
    LaunchedEffect(state.volumeState.interactionSerial, queueId) {
        val serial = state.volumeState.interactionSerial
        if (!state.volumeState.enabled || serial == 0L) return@LaunchedEffect
        delay(IPOD_VOLUME_VISIBLE_MS)
        state.volumeState = reduceIpodVolumeEvent(state.volumeState, IpodVolumeEvent.Timeout(serial))
    }
    LaunchedEffect(ownedPositionMs, state.scrubbing, queueId) {
        if (!state.scrubbing) state.scrubTimeMs = ownedPositionMs
    }
    LaunchedEffect(state.pendingScrubMs, queueId) {
        val target = state.pendingScrubMs ?: return@LaunchedEffect
        delay(300)
        currentOnSeek(target, queueId)
        if (state.pendingScrubMs == target) state.pendingScrubMs = null
    }
    return state
}

/** The overlapping normal/volume/scrub lanes shared by Player and Cover Flow embedded playing. */
@Composable
fun IpodNowPlayingControlLanes(
    state: IpodNowPlayingControlState,
    playback: PlaybackUiState,
    ownedPositionMs: Long,
    modifier: Modifier = Modifier,
) {
    val duration = playback.durationMs
    val visibleLane = ipodVisibleControlLane(state.scrubbing, state.volumeState.active)
    Box(modifier) {
        IpodControlLaneBox(
            lane = IpodControlLane.Normal,
            visibleLane = visibleLane,
            modifier = Modifier.fillMaxSize(),
        ) {
            IpodProgressRow(
                elapsed = ipodNowPlayingFormatDurationMs(ownedPositionMs),
                remaining = if (duration > 0L) {
                    "−${ipodNowPlayingFormatDurationMs((duration - ownedPositionMs).coerceAtLeast(0L))}"
                } else {
                    "--:--"
                },
                fraction = ipodProgressFraction(ownedPositionMs, duration),
                scrubbing = false,
            )
        }
        IpodControlLaneBox(
            lane = IpodControlLane.Volume,
            visibleLane = visibleLane,
            modifier = Modifier.fillMaxSize(),
        ) {
            IpodVolumeRow(volume = playback.volume)
        }
        IpodControlLaneBox(
            lane = IpodControlLane.Scrub,
            visibleLane = visibleLane,
            modifier = Modifier.fillMaxSize(),
        ) {
            IpodProgressRow(
                elapsed = ipodNowPlayingFormatDurationMs(state.scrubTimeMs),
                remaining = if (duration > 0L) {
                    "−${ipodNowPlayingFormatDurationMs((duration - state.scrubTimeMs).coerceAtLeast(0L))}"
                } else {
                    "--:--"
                },
                fraction = ipodProgressFraction(state.scrubTimeMs, duration),
                scrubbing = true,
            )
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
