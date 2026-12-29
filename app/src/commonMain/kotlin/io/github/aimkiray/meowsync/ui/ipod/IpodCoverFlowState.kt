package io.github.aimkiray.meowsync.ui.ipod

import io.github.aimkiray.meowsync.core.playback.QueuePlayer

/** Cover Flow page mode: carousel browse, flipped playlist backside, or embedded playing. */
enum class CoverFlowMode {
    Browse,
    Backside,
    Playing,
}

/** Saveable Cover Flow selection state owned by the Home menu layer. */
data class CoverFlowSelectionState(
    val activeIndex: Int = 0,
    val selectedPlaylistId: String? = null,
    val playing: Boolean = false,
    val backsideIndex: Int = 0,
) {
    val mode: CoverFlowMode
        get() = when {
            playing && selectedPlaylistId != null -> CoverFlowMode.Playing
            selectedPlaylistId != null -> CoverFlowMode.Backside
            else -> CoverFlowMode.Browse
        }
}

sealed interface CoverFlowEvent {
    /**
     * One raw wheel tick. [direction] is never velocity-multiplied; [rowDelta]
     * is the row-selection delta already computed by `wheelSelectionDelta` and
     * is consumed only in Backside mode.
     */
    data class Wheel(val direction: Int, val rowDelta: Int) : CoverFlowEvent
    data object Center : CoverFlowEvent
    data object Menu : CoverFlowEvent
    data object PlaybackAccepted : CoverFlowEvent

    /**
     * Natural playback completion reached the end of the queue while Playing.
     * Mirrors the upstream embedded NowPlaying `onHide` (the audio element's
     * `ended` event): unwind Playing → Backside without discarding the
     * selected playlist.
     */
    data object PlaybackCompleted : CoverFlowEvent
}

sealed interface CoverFlowEffect {
    data object None : CoverFlowEffect
    data object CloseCoverFlow : CoverFlowEffect
    data class SelectBackside(val playlistId: String) : CoverFlowEffect
    data class StartPlayback(val trackIndex: Int) : CoverFlowEffect
    data object OpenPlaylistFallback : CoverFlowEffect
    data object EmbeddedControlCenter : CoverFlowEffect
}

data class CoverFlowTransition(
    val state: CoverFlowSelectionState,
    val effect: CoverFlowEffect = CoverFlowEffect.None,
)

/**
 * Pure Cover Flow input state machine. Playback entry is deliberately split:
 * center only emits [CoverFlowEffect.StartPlayback]; the UI applies
 * [CoverFlowEvent.PlaybackAccepted] after the controller command succeeds.
 */
fun reduceCoverFlowEvent(
    state: CoverFlowSelectionState,
    event: CoverFlowEvent,
    playlistIds: List<String>,
    backsideRowCount: Int,
    backsideHasPlayableTracks: Boolean,
): CoverFlowTransition {
    when (event) {
        CoverFlowEvent.PlaybackAccepted -> {
            if (state.mode != CoverFlowMode.Backside) return CoverFlowTransition(state)
            return CoverFlowTransition(state.copy(playing = true))
        }
        CoverFlowEvent.PlaybackCompleted -> {
            if (state.mode != CoverFlowMode.Playing) return CoverFlowTransition(state)
            return CoverFlowTransition(state.copy(playing = false))
        }
        CoverFlowEvent.Menu -> return when (state.mode) {
            CoverFlowMode.Playing -> CoverFlowTransition(state.copy(playing = false))
            CoverFlowMode.Backside -> CoverFlowTransition(
                state.copy(selectedPlaylistId = null, playing = false, backsideIndex = 0),
            )
            CoverFlowMode.Browse -> CoverFlowTransition(state, CoverFlowEffect.CloseCoverFlow)
        }
        CoverFlowEvent.Center -> return when (state.mode) {
            CoverFlowMode.Browse -> {
                val id = playlistIds.getOrNull(state.activeIndex)
                    ?: return CoverFlowTransition(state)
                CoverFlowTransition(
                    state.copy(selectedPlaylistId = id, playing = false, backsideIndex = 0),
                    CoverFlowEffect.SelectBackside(id),
                )
            }
            CoverFlowMode.Backside -> {
                if (backsideRowCount <= 0 || state.backsideIndex !in 0 until backsideRowCount) {
                    CoverFlowTransition(state)
                } else if (backsideHasPlayableTracks) {
                    CoverFlowTransition(state, CoverFlowEffect.StartPlayback(state.backsideIndex))
                } else {
                    CoverFlowTransition(state, CoverFlowEffect.OpenPlaylistFallback)
                }
            }
            CoverFlowMode.Playing -> CoverFlowTransition(state, CoverFlowEffect.EmbeddedControlCenter)
        }
        is CoverFlowEvent.Wheel -> return when (state.mode) {
            CoverFlowMode.Browse -> CoverFlowTransition(
                state.copy(activeIndex = stepCoverIndex(playlistIds.size, state.activeIndex, event.direction)),
            )
            CoverFlowMode.Backside -> CoverFlowTransition(
                state.copy(backsideIndex = stepCoverFlowBacksideIndex(backsideRowCount, state.backsideIndex, event.rowDelta)),
            )
            // Playing has no carousel movement. Embedded scrub/volume ownership
            // consumes the raw rotation outside this page-state reducer.
            CoverFlowMode.Playing -> CoverFlowTransition(state)
        }
    }
}

/**
 * Keep a saved backside identity while the library is still Loading. Normalizing
 * against the empty-loading list would clear [CoverFlowSelectionState.selectedPlaylistId]
 * and write Browse back over a surviving saveable restore.
 */
fun coverFlowSelectionForLibrary(
    state: CoverFlowSelectionState,
    libraryReady: Boolean,
    playlistIds: List<String>,
): CoverFlowSelectionState =
    if (!libraryReady) state else normalizeCoverFlowSelection(state, playlistIds)

/**
 * Clamp/normalize after playlist shrink or ordering changes.
 *
 * The flipped/playing cover is rendered at `activeIndex`, so when the
 * selection survives a sync reorder the index must follow the selected
 * playlist identity to its new position — otherwise a different playlist's
 * cover flips/shows playing while the backside data still belongs to the
 * original selection.
 */
fun normalizeCoverFlowSelection(
    state: CoverFlowSelectionState,
    playlistIds: List<String>,
): CoverFlowSelectionState {
    val selectionAlive = state.selectedPlaylistId?.let { it in playlistIds } == true
    val baseIndex = if (selectionAlive) {
        playlistIds.indexOf(state.selectedPlaylistId)
    } else {
        state.activeIndex
    }
    val clampedIndex = if (playlistIds.isEmpty()) {
        0
    } else {
        baseIndex.coerceIn(0, playlistIds.lastIndex)
    }
    return if (state.selectedPlaylistId == null || selectionAlive) {
        state.copy(activeIndex = clampedIndex)
    } else {
        state.copy(
            activeIndex = clampedIndex,
            selectedPlaylistId = null,
            playing = false,
            backsideIndex = 0,
        )
    }
}

/**
 * Natural playback completion, mirroring the upstream audio `ended` event.
 * ENDED is structural queue-end only: repeat modes never reach it and
 * continuous mid-queue track transitions stay READY/BUFFERING on both player
 * implementations. iOS failure-derived ENDED (`endedIsFailure`) is an error
 * surface, not completion — upstream fires `error`, not `ended`, for those.
 */
fun coverFlowPlaybackCompleted(playbackState: Int, endedIsFailure: Boolean): Boolean =
    playbackState == QueuePlayer.STATE_ENDED && !endedIsFailure

/** Backside rows are normal list rows, so [delta] may already carry velocity skipping. */
fun stepCoverFlowBacksideIndex(rowCount: Int, current: Int, delta: Int): Int {
    if (rowCount <= 0) return 0
    val clamped = current.coerceIn(0, rowCount - 1)
    if (delta == 0) return clamped
    return (clamped + delta).coerceIn(0, rowCount - 1)
}

fun clampCoverFlowBacksideIndex(rowCount: Int, current: Int): Int =
    if (rowCount <= 0) 0 else current.coerceIn(0, rowCount - 1)

/**
 * Leaving Cover Flow (e.g. Long-MENU → Main) drops backside/playing state so
 * the backside loader unsubscribes immediately and re-entering Cover Flow
 * starts cleanly in Browse at the preserved [CoverFlowSelectionState.activeIndex].
 */
internal fun resetCoverFlowOnPageLeave(
    state: CoverFlowSelectionState,
    page: IpodHomePage,
): CoverFlowSelectionState =
    if (page == IpodHomePage.CoverFlow) {
        state
    } else {
        state.copy(selectedPlaylistId = null, playing = false, backsideIndex = 0)
    }

/**
 * Unwind embedded Playing back to Backside whenever the playback queue has no
 * current track (e.g. queue cleared externally or restored empty), preventing
 * a half-blank Playing screen with no controls.
 */
internal fun unwindCoverFlowPlayingWithoutQueue(
    state: CoverFlowSelectionState,
    hasCurrentTrack: Boolean,
): CoverFlowSelectionState =
    if (state.mode == CoverFlowMode.Playing && !hasCurrentTrack) {
        state.copy(playing = false)
    } else {
        state
    }
