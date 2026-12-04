package io.github.aimkiray.meowsync.ui.ipod

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.dp
import io.github.aimkiray.meowsync.core.playback.PLAYBACK_VOLUME_MAX
import io.github.aimkiray.meowsync.core.playback.PLAYBACK_VOLUME_MIN
import kotlin.math.abs

/** Timeout/ownership state for the transient iPod volume lane. */
data class IpodVolumeUiState(
    val enabled: Boolean = true,
    val active: Boolean = false,
    val interactionSerial: Long = 0,
)

sealed interface IpodVolumeEvent {
    data object Rotate : IpodVolumeEvent
    data object EnterScrub : IpodVolumeEvent
    data object ExitScrub : IpodVolumeEvent
    data class Timeout(val serial: Long) : IpodVolumeEvent
}

/**
 * Pure volume visibility reducer. Boundary rotations count as interactions;
 * scrub entry hides/disables without resurrecting the lane on exit. A timeout is
 * valid only for the exact interaction serial that scheduled it.
 */
fun reduceIpodVolumeEvent(
    state: IpodVolumeUiState,
    event: IpodVolumeEvent,
): IpodVolumeUiState = when (event) {
    IpodVolumeEvent.Rotate ->
        if (state.enabled) {
            state.copy(active = true, interactionSerial = state.interactionSerial + 1)
        } else {
            state
        }
    IpodVolumeEvent.EnterScrub -> state.copy(enabled = false, active = false)
    IpodVolumeEvent.ExitScrub -> state.copy(enabled = true, active = false)
    is IpodVolumeEvent.Timeout ->
        if (event.serial == state.interactionSerial && state.interactionSerial != 0L) {
            state.copy(active = false)
        } else {
            state
        }
}

/** Single-owner branch inside iPod Now Playing. */
enum class IpodNowPlayingRotationOwner {
    Overlay,
    Actions,
    Scrub,
    Volume,
}

/** Ownership priority: overlay gate, then actions child, then scrub, then volume. */
fun ipodNowPlayingRotationOwner(
    overlayOpen: Boolean,
    actionsOpen: Boolean,
    scrubbing: Boolean,
): IpodNowPlayingRotationOwner = when {
    overlayOpen -> IpodNowPlayingRotationOwner.Overlay
    actionsOpen -> IpodNowPlayingRotationOwner.Actions
    scrubbing -> IpodNowPlayingRotationOwner.Scrub
    else -> IpodNowPlayingRotationOwner.Volume
}

enum class IpodControlLane {
    Normal,
    Volume,
    Scrub,
}

const val IPOD_CONTROL_LANE_ANIMATION_MS = 300
const val IPOD_CONTROL_LANE_HIDDEN_PERCENT = 110f

/** Engine catch-up window for in-flight wheel volume; well below one 0.04 step. */
internal const val IPOD_WHEEL_VOLUME_MIRROR_EPSILON = 0.001f

/** Displayed volume prefers the in-flight wheel scalar, else the engine snapshot. */
fun ipodDisplayedVolume(wheelVolume: Float?, playbackVolume: Float): Float =
    wheelVolume ?: playbackVolume

/**
 * Mirror playback.volume into local wheelVolume only when no wheel step is
 * awaiting the engine, or the engine has caught up to that step. Stale
 * fire-and-forget snapshots must not reorder-jump the bar.
 */
fun ipodShouldAcceptPlaybackVolume(
    playbackVolume: Float,
    wheelVolume: Float?,
    pending: Boolean,
    epsilon: Float = IPOD_WHEEL_VOLUME_MIRROR_EPSILON,
): Boolean = !pending || wheelVolume == null || abs(playbackVolume - wheelVolume) <= epsilon

/**
 * Pointer input belongs only to the visible (or drag-pinned) progress lane.
 * `graphicsLayer` is draw-only and does not move hit-testing.
 */
fun ipodLaneAcceptsDrag(lane: IpodControlLane, visibleLane: IpodControlLane): Boolean =
    lane == visibleLane && lane != IpodControlLane.Volume

/**
 * Upstream lane visibility: scrub wins over volume, volume over normal. A touch
 * drag pins the lane the finger landed on — the dragged composable must never
 * translate mid-gesture or its local x would drift under a stationary finger.
 */
fun ipodVisibleControlLane(
    scrubbing: Boolean,
    volumeActive: Boolean,
    pinnedLane: IpodControlLane? = null,
): IpodControlLane = when {
    pinnedLane != null -> pinnedLane
    scrubbing -> IpodControlLane.Scrub
    volumeActive -> IpodControlLane.Volume
    else -> IpodControlLane.Normal
}

/**
 * Progress side (Normal & Scrub) sits in place at 0% whenever Volume is not
 * visible and exits left (-110%) when Volume is visible; Volume enters from
 * and exits to the right (+110%).
 */
fun ipodControlLaneTranslationPercent(
    lane: IpodControlLane,
    visibleLane: IpodControlLane,
): Float = when (lane) {
    IpodControlLane.Volume ->
        if (visibleLane == IpodControlLane.Volume) 0f else IPOD_CONTROL_LANE_HIDDEN_PERCENT
    IpodControlLane.Normal,
    IpodControlLane.Scrub ->
        if (visibleLane == IpodControlLane.Volume) -IPOD_CONTROL_LANE_HIDDEN_PERCENT else 0f
}

/**
 * One overlapping control lane. Content stays composed while hidden, so the
 * 300 ms translation exit can complete before the lane leaves the visible region.
 */
@Composable
fun IpodControlLaneBox(
    lane: IpodControlLane,
    visibleLane: IpodControlLane,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val target = ipodControlLaneTranslationPercent(lane, visibleLane)
    val translationPercent by animateFloatAsState(
        targetValue = target,
        animationSpec = tween(IPOD_CONTROL_LANE_ANIMATION_MS, easing = IpodCssEase),
    )
    Box(
        modifier
            .clipToBounds()
            .graphicsLayer {
                translationX = size.width * translationPercent / 100f
                clip = true
            },
        contentAlignment = Alignment.Center,
    ) {
        content()
    }
}

/** Upstream volume control: mute icon / glossy flexible bar / full-volume icon; no thumb. */
@Composable
fun IpodVolumeRow(
    volume: Float,
    modifier: Modifier = Modifier,
) {
    val lcd = LocalIpodColors.current
    val fraction = volume.coerceIn(PLAYBACK_VOLUME_MIN, PLAYBACK_VOLUME_MAX)
    Row(
        modifier.fillMaxWidth().height(IpodProgressBarHeight),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = IpodVolumeMuteIcon,
            contentDescription = null,
            tint = IpodVolumeIconColor,
            modifier = Modifier.size(30.dp, IpodProgressBarHeight),
        )
        Box(
            Modifier
                .weight(1f)
                .padding(horizontal = IpodProgressBarSpacing)
                .height(IpodProgressBarHeight),
        ) {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(lcd.progressTrack.copy(alpha = 0.35f))
                    .border(1.dp, lcd.textSecondary.copy(alpha = 0.18f), RectangleShape),
            )
            Box(
                Modifier
                    .fillMaxHeight()
                    .fillMaxWidth(fraction)
                    .background(
                        Brush.verticalGradient(
                            colorStops = arrayOf(
                                0f to Color(0xFF3C94DE),
                                0.45f to Color(0xFF17A1E9),
                                0.55f to Color(0xFF2DD7FF),
                                1f to Color(0xFF18A0EA),
                            ),
                        ),
                    ),
            )
            Box(
                Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            colorStops = arrayOf(
                                0f to Color(0x38575757),
                                0.48f to Color(0x12FFFFFF),
                                0.55f to Color(0x3B242424),
                                1f to Color(0x00FBFBFB),
                            ),
                        ),
                    ),
            )
        }
        Icon(
            imageVector = IpodVolumeFullIcon,
            contentDescription = null,
            tint = IpodVolumeIconColor,
            modifier = Modifier.size(30.dp, IpodProgressBarHeight),
        )
    }
}

private val IpodVolumeIconColor = Color(0xFF797979)

private val speakerPath =
    "M1.5 12.866C0.833334 12.4811 0.833333 11.5189 1.5 11.134L16.5 2.47372C17.1667 2.08882 18 2.56995 18 3.33975L18 20.6603C18 21.4301 17.1667 21.9112 16.5 21.5263L1.5 12.866Z"
private val speakerBasePath =
    "M2 8h7a1 1 0 0 1 1 1v7a1 1 0 0 1-1 1H2a1 1 0 0 1-1-1V9a1 1 0 0 1 1-1z"

private val IpodVolumeMuteIcon: ImageVector by lazy {
    volumeIcon("IpodVolumeMute", 24f, speakerPath, speakerBasePath)
}

private val IpodVolumeFullIcon: ImageVector by lazy {
    volumeIcon(
        "IpodVolumeFull",
        33f,
        speakerPath,
        speakerBasePath,
        "M20.3302 8.94211C19.8603 8.10881 20.3994 7 21.3561 7C21.756 7 22.1299 7.20873 22.3304 7.55481C24.293 10.9427 24.4447 13.0638 22.3495 16.4539C22.1373 16.7972 21.7572 17 21.3536 17C20.3726 17 19.8045 15.8818 20.2725 15.0197C21.5057 12.748 21.5035 11.0232 20.3302 8.94211Z",
        "M24.158 5.95787C23.6978 5.09111 24.2924 4 25.2737 4C25.7222 4 26.1382 4.24282 26.3496 4.63845C29.1448 9.87165 29.0551 13.079 26.358 18.3204C26.1421 18.74 25.7057 19 25.2338 19C24.2437 19 23.6274 17.9229 24.0721 17.0383C26.1559 12.8933 26.2872 9.96881 24.158 5.95787Z",
        "M27.286 2.05134C26.7591 1.15904 27.3809 0 28.4171 0C28.8929 0 29.3332 0.261806 29.5563 0.682041C34.1398 9.31352 34.1507 14.2548 29.5718 22.3351C29.3383 22.7472 28.8977 23 28.424 23C27.3728 23 26.7343 21.8346 27.2566 20.9224C31.3469 13.7792 31.4223 9.05554 27.286 2.05134Z",
    )
}

private fun volumeIcon(name: String, viewportWidth: Float, vararg paths: String): ImageVector {
    val builder = ImageVector.Builder(
        name = name,
        defaultWidth = viewportWidth.dp,
        defaultHeight = 24.dp,
        viewportWidth = viewportWidth,
        viewportHeight = 24f,
    )
    for (path in paths) {
        builder.addPath(
            pathData = PathParser().parsePathString(path).toNodes(),
            fill = SolidColor(Color.Black),
        )
    }
    return builder.build()
}
