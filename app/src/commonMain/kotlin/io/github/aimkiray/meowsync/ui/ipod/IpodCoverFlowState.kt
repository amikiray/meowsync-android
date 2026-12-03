package io.github.aimkiray.meowsync.ui.ipod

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

/** Clamp/normalize after playlist shrink or ordering changes. */
fun normalizeCoverFlowSelection(
    state: CoverFlowSelectionState,
    playlistIds: List<String>,
): CoverFlowSelectionState {
    val clampedIndex = if (playlistIds.isEmpty()) {
        0
    } else {
        state.activeIndex.coerceIn(0, playlistIds.lastIndex)
    }
    val selectionAlive = state.selectedPlaylistId?.let { it in playlistIds } == true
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

/** Backside rows are normal list rows, so [delta] may already carry velocity skipping. */
fun stepCoverFlowBacksideIndex(rowCount: Int, current: Int, delta: Int): Int {
    if (rowCount <= 0) return 0
    if (delta == 0) return current.coerceIn(0, rowCount - 1)
    val enabled = List(rowCount) { true }
    return stepSelection(enabled, current.coerceIn(0, rowCount - 1), delta).coerceAtLeast(0)
}

fun clampCoverFlowBacksideIndex(rowCount: Int, current: Int): Int =
    if (rowCount <= 0) 0 else current.coerceIn(0, rowCount - 1)
