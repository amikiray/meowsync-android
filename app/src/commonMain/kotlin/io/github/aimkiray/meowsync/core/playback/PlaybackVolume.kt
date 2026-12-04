package io.github.aimkiray.meowsync.core.playback

/** Normalized player-media volume domain (not the hardware stream volume). */
const val PLAYBACK_VOLUME_DEFAULT = 0.5f
/** Pixel chrome unset default — native full gain. iPod unset stays [PLAYBACK_VOLUME_DEFAULT]. */
const val PIXEL_PLAYBACK_VOLUME_DEFAULT = 1.0f
const val PLAYBACK_VOLUME_MIN = 0f
const val PLAYBACK_VOLUME_MAX = 1f

/** Upstream iPod wheel volume semantics: one raw tick is one 0.04 step. */
const val IPOD_WHEEL_VOLUME_STEP = 0.04f
const val IPOD_WHEEL_VOLUME_MIN = 0.01f
const val IPOD_VOLUME_VISIBLE_MS = 3_000L

/** Clamp a player-media volume into the normalized [0, 1] domain; NaN falls back to default. */
fun clampPlaybackVolume(volume: Float): Float =
    if (volume.isNaN()) PLAYBACK_VOLUME_DEFAULT else volume.coerceIn(PLAYBACK_VOLUME_MIN, PLAYBACK_VOLUME_MAX)

/**
 * Upstream wheel volume step: forward increases by exactly 0.04 up to 1;
 * backward decreases by exactly 0.04 but never below the wheel floor 0.01.
 * Velocity is deliberately absent—one raw wheel tick is always one step.
 */
fun ipodWheelVolume(current: Float, direction: Int): Float {
    val base = clampPlaybackVolume(current)
    return when {
        direction > 0 -> minOf(base + IPOD_WHEEL_VOLUME_STEP, PLAYBACK_VOLUME_MAX)
        direction < 0 -> maxOf(base - IPOD_WHEEL_VOLUME_STEP, IPOD_WHEEL_VOLUME_MIN)
        else -> base
    }
}

/** Exact visibility threshold helper: the lane is hidden only once the full 3000 ms elapsed. */
fun ipodVolumeTimeoutElapsed(elapsedMs: Long): Boolean = elapsedMs >= IPOD_VOLUME_VISIBLE_MS
