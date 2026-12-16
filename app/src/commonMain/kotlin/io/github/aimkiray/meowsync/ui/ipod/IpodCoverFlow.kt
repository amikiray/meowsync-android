package io.github.aimkiray.meowsync.ui.ipod

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected as semanticsSelected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import io.github.aimkiray.meowsync.core.model.Track
import io.github.aimkiray.meowsync.core.playback.PlaybackUiState
import io.github.aimkiray.meowsync.core.playback.QueueItem
import io.github.aimkiray.meowsync.core.playback.playingIntent
import io.github.aimkiray.meowsync.feature.home.CoverFlowBacksideResult
import io.github.aimkiray.meowsync.ui.components.EmptyState
import io.github.aimkiray.meowsync.ui.components.formatDurationMs
import io.github.aimkiray.meowsync.ui.components.trackCoverUrls
import io.github.aimkiray.meowsync.ui.pixel.PixelIcons
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sign
import kotlin.math.sin

/**
 * Classipod Cover Flow spec (`cover_flow_carousel.dart` / `cover_flow_motion.dart`
 * / `album_reflective_art.dart`, github.com/adeeteya/Classipod). This module
 * deliberately abandons the earlier tannerv.com/ipod web geometry (70° rotation,
 * ±14 window, full-height masked reflections); every geometric constant below is
 * the upstream Flutter value.
 *
 * The carousel is driven by a continuous page position animating over
 * [CoverFlowPageAnimMs] with easeOutSine, matching the upstream PageView
 * `animateToPage` clock. Per-cover geometry is then a pure function of
 * `pos = index - page`: x offset proportional to carousel WIDTH, uniform scale,
 * rotationY clamped at ±0.95 rad, opacity fading over the last unit of the
 * `|pos| < 4` window. Covers are z-ordered farthest-first so the active cover
 * draws on top.
 */
internal const val CoverFlowWidthFraction = 0.34f
internal const val CoverFlowHeightDivisor = 1.3f
internal const val CoverFlowVisibleWindow = 4f
internal const val CoverFlowRotationRadians = 0.95f
internal const val CoverFlowScaleDrop = 0.22f
internal const val CoverFlowOffsetNearFraction = 0.25f
internal const val CoverFlowOffsetFarFraction = 0.085f
internal const val CoverFlowOffsetFarRange = 3f
internal const val CoverFlowPageAnimMs = 400
internal const val CoverFlowSelectedAnimMs = 450
internal const val CoverFlowActiveAnimMs = 360
internal const val CoverFlowNeighborFadeAnimMs = 240
internal const val CoverFlowNeighborPartAnimMs = 260
internal const val CoverFlowReflectionFadeAnimMs = 180
internal const val CoverFlowCaptionFadeAnimMs = 200
internal val CoverFlowNeighborPartOffset = 24.dp

internal const val CoverFlowSelectedRotation = -180f
internal const val CoverFlowPlayingRotation = 35f
internal val CoverFlowPlayingY = 8.dp
internal val CoverFlowPlayingVerticalPadding = 10.dp
internal const val CoverFlowPlayingXDivisor = 9f
internal val CoverFlowPadTop = 20.dp
internal val CoverFlowCaptionGap = 8.dp
internal val CoverFlowCaptionTitleLine = 19.2.dp
internal val CoverFlowCaptionSubtitleLine = 16.8.dp
internal val CoverFlowCaptionBottomMargin = 6.dp

/** Title + subtitle line heights plus gap under the assembly and bottom bezel breathing room. */
internal fun coverFlowCaptionReserve(): Dp =
    CoverFlowCaptionGap + CoverFlowCaptionTitleLine + CoverFlowCaptionSubtitleLine +
        CoverFlowCaptionBottomMargin

/**
 * Top of the cover+reflection assembly when captions are reserved beneath it.
 * Centers the assembly+caption group so both caption lines stay in-bounds.
 */
internal fun coverFlowAssemblyTop(
    carouselHeight: Dp,
    assemblyHeight: Dp,
    captionReserve: Dp = coverFlowCaptionReserve(),
): Dp = ((carouselHeight - assemblyHeight - captionReserve) / 2).coerceAtLeast(0.dp)

/** Shrink the cover when the natural size would leave captions clipped. */
internal fun coverFlowFittedCoverSize(
    carouselWidth: Dp,
    carouselHeight: Dp,
    captionReserve: Dp = coverFlowCaptionReserve(),
): Dp {
    val natural = coverFlowCoverSize(carouselWidth, carouselHeight)
    val maxAssembly = (carouselHeight - captionReserve).coerceAtLeast(0.dp)
    val maxCover = maxAssembly / (1f + IPOD_REFLECTION_HEIGHT_FRACTION)
    return minOf(natural, maxCover).coerceAtLeast(0.dp)
}

/**
 * Cap the embedded Playing cover edge so the cover + 25% reflection assembly
 * fits inside the 70% metadata row with symmetric [CoverFlowPlayingVerticalPadding]
 * (mirroring standalone `ipodNowPlayingCoverSize`) and clears the 30% control
 * lane even under `+35°` perspective projection.
 */
internal fun coverFlowPlayingCoverSize(
    browseCoverSize: Dp,
    carouselHeight: Dp,
): Dp {
    val metadataRowHeight = (carouselHeight - CoverFlowPadTop).coerceAtLeast(0.dp) * 0.7f
    val rowCap = (metadataRowHeight - CoverFlowPlayingVerticalPadding * 2) /
        (1f + IPOD_REFLECTION_HEIGHT_FRACTION)
    return minOf(browseCoverSize, rowCap).coerceAtLeast(0.dp)
}

/**
 * Vertical translation aligning the active cover assembly center with the 70%
 * embedded Playing metadata row center (`[CoverFlowPadTop, rowBottom]`).
 */
internal fun coverFlowPlayingOffsetY(
    assemblyTop: Dp,
    assemblyHeight: Dp,
    carouselHeight: Dp,
): Dp {
    val metadataRowHeight = (carouselHeight - CoverFlowPadTop).coerceAtLeast(0.dp) * 0.7f
    val rowCenterY = CoverFlowPadTop + metadataRowHeight / 2f
    val assemblyCenterY = assemblyTop + assemblyHeight / 2f
    return rowCenterY - assemblyCenterY
}

/** `sin(x * pi/2)`: Flutter `Curves.easeOutSine`, not built into Compose. */
internal val CoverFlowEaseOutSine = Easing { fraction -> sin(fraction * PI / 2).toFloat() }

/**
 * Backside panel sizing as a fraction of the CAROUSEL (not the cover). Sizing
 * to 90% of carousel width and height gives an authentic iPod Classic tracklist
 * card with symmetric 5% margins on all four sides.
 */
internal const val CoverFlowBacksideWidthFraction = 0.90f
internal const val CoverFlowBacksideHeightFraction = 0.90f

/**
 * Sibling stacking: carousel covers above the embedded Now Playing panel above
 * the caption. Cover z is [CoverFlowAlbumsZ] plus a within-window fraction so
 * the active cover (smallest |pos|) is always topmost; in Backside mode a
 * tap-to-dismiss scrim sits above neighbors and strictly beneath the active card.
 */
internal const val CoverFlowCaptionZ = 0f
internal const val CoverFlowNowPlayingZ = 1f
internal const val CoverFlowAlbumsZ = 2f
internal const val CoverFlowBacksideScrimZ = 3.5f
internal const val CoverFlowActiveBacksideZ = 4f

/** Upstream cover edge: `min(carouselWidth * 0.34, carouselHeight / 1.3)`. */
internal fun coverFlowCoverSize(carouselWidth: Dp, carouselHeight: Dp): Dp =
    minOf(carouselWidth * CoverFlowWidthFraction, carouselHeight / CoverFlowHeightDivisor)
        .coerceAtLeast(0.dp)

/** Upstream renders only covers with `|pos| < 4`. */
internal fun coverFlowInWindow(pos: Float): Boolean = abs(pos) < CoverFlowVisibleWindow

/** Upstream opacity `(4 - |pos|).clamp(0, 1)` on the whole cover+reflection assembly. */
internal fun coverFlowOpacity(pos: Float): Float =
    (CoverFlowVisibleWindow - abs(pos)).coerceIn(0f, 1f)

/** Upstream uniform scale `1 - 0.22 * min(|pos|, 1)`. */
internal fun coverFlowScale(pos: Float): Float =
    1f - CoverFlowScaleDrop * minOf(abs(pos), 1f)

/** Upstream rotation magnitude in degrees: `0.95 rad` clamped at one cover of travel. */
internal fun coverFlowRotationDegrees(): Float =
    (CoverFlowRotationRadians * 180.0 / PI).toFloat()

/**
 * Compose rotationY for the browse carousel. Upstream Flutter rotates by
 * `clamp(pos, -1, 1) * 0.95 rad`; the sign is inverted here because the
 * established Compose mirror convention already renders right-side covers with
 * the right edge receding (negative Compose rotationY for positive pos).
 */
internal fun coverFlowRotationY(pos: Float): Float =
    -pos.coerceIn(-1f, 1f) * coverFlowRotationDegrees()

/**
 * Upstream horizontal offset as a fraction of carousel WIDTH:
 * `sign(pos) * (0.25 * min(d, 1) + 0.085 * clamp(d - 1, 0, 3))`.
 */
internal fun coverFlowOffsetFraction(pos: Float): Float {
    val d = abs(pos)
    return sign(pos) * (
        CoverFlowOffsetNearFraction * minOf(d, 1f) +
            CoverFlowOffsetFarFraction * (d - 1f).coerceIn(0f, CoverFlowOffsetFarRange)
        )
}

internal fun coverFlowOffsetX(pos: Float, carouselWidth: Dp): Dp =
    carouselWidth * coverFlowOffsetFraction(pos)

/**
 * Compose `cameraDistance` for the upstream Flutter perspective
 * `setEntry(3, 2, 0.35 / sizePx)`, whose effective divisor is
 * `w = 1 + z * (0.35 / sizePx)` — an effective camera depth of `sizePx / 0.35`.
 *
 * Derivation (verified against AOSP + CMP 1.10.2 sources): on Android the
 * graphics layer value passes verbatim into `RenderNode.setCameraDistance`
 * (`GraphicsLayerV29.cameraDistance`), which negates it into the native
 * `Sk3DView.setCameraLocation` — an API documented as taking INCHES and
 * multiplying by 72 into points (`skia/src/utils/SkCamera.cpp`), while patch
 * coordinates are raw pixels. The resulting homogeneous divisor is
 * `w = 1 + z / (72 * cameraDistance)`, so the effective pixel depth is
 * `72 * cameraDistance` (this is exactly why `DefaultCameraDistance = 8`
 * reproduces the framework default camera at z = -576pt). The skiko RenderNode
 * used on iOS/desktop copies the same hwui math. Matching the Flutter divisor
 * therefore requires `72 * cameraDistance = sizePx / 0.35`, i.e.
 * `cameraDistance = sizePx / 25.2`.
 */
internal const val CoverFlowPerspectiveFraction = 0.35f
internal const val CoverFlowCameraInchPoints = 72f
internal fun coverFlowCameraDistance(coverSizePx: Float): Float =
    (coverSizePx / (CoverFlowPerspectiveFraction * CoverFlowCameraInchPoints)).coerceAtLeast(0.1f)

internal fun coverFlowBacksideWidth(carouselWidth: Dp): Dp =
    carouselWidth * CoverFlowBacksideWidthFraction
internal fun coverFlowBacksideHeight(carouselHeight: Dp): Dp =
    carouselHeight * CoverFlowBacksideHeightFraction

/**
 * Vertical translation centering the expanded backside panel dead-center inside
 * the carousel viewport (`carouselHeight / 2`), compensating for the cover
 * square's Browse anchor at `assemblyTop + coverSize / 2`.
 */
internal fun coverFlowBacksideOffsetY(
    assemblyTop: Dp,
    coverSize: Dp,
    carouselHeight: Dp,
): Dp = carouselHeight / 2f - (assemblyTop + coverSize / 2f)

/** Strict 90° knife-edge backface culling: backside renders at `|rot| >= 90°`. */
internal fun coverFlowShowsBacksideFace(modeRotationDeg: Float): Boolean =
    abs(modeRotationDeg) >= 90f

/** Strict 90° knife-edge frontface visibility: front cover renders at `|rot| < 90°`. */
internal fun coverFlowShowsFrontFace(modeRotationDeg: Float): Boolean =
    !coverFlowShowsBacksideFace(modeRotationDeg)

/** Normalized `[0, 1]` expansion across the backside arc (`0` at 90°, `1` at 180°). */
internal fun coverFlowBacksideExpandProgress(modeRotationDeg: Float): Float =
    ((abs(modeRotationDeg) - 90f) / 90f).coerceIn(0f, 1f)

private fun coverFlowEaseOutQuad(t: Float): Float {
    val c = t.coerceIn(0f, 1f)
    return 1f - (1f - c) * (1f - c)
}

/**
 * Horizontal unfold scale for the backside panel: starts at the album cover's
 * exact width ratio at the 90° knife-edge and unfolds smoothly to `1f` at 180°.
 */
internal fun coverFlowBacksideScaleX(
    coverSize: Dp,
    backsideWidth: Dp,
    expandProgress: Float,
): Float {
    val startScale = if (backsideWidth > 0.dp) {
        (coverSize / backsideWidth).coerceIn(0.35f, 1f)
    } else {
        1f
    }
    val eased = coverFlowEaseOutQuad(expandProgress)
    return startScale + (1f - startScale) * eased
}

/**
 * Vertical unfold scale for the backside panel: starts at the album cover's
 * exact height ratio at the 90° knife-edge and unfolds smoothly to `1f` at 180°.
 */
internal fun coverFlowBacksideScaleY(
    coverSize: Dp,
    backsideHeight: Dp,
    expandProgress: Float,
): Float {
    val startScale = if (backsideHeight > 0.dp) {
        (coverSize / backsideHeight).coerceIn(0.45f, 1f)
    } else {
        1f
    }
    val eased = coverFlowEaseOutQuad(expandProgress)
    return startScale + (1f - startScale) * eased
}

/** Neighbor covers part and fade out in BOTH Backside and Playing modes. */
internal fun coverFlowNeighborHidden(
    mode: CoverFlowMode,
    isSelectedCard: Boolean,
): Boolean = mode != CoverFlowMode.Browse && !isSelectedCard

/**
 * Center-relative x offset of the embedded-playing active cover. The preserved
 * transform positions the cover's LEFT edge at `midpoint / 9`; converting to
 * the center-relative placement used by the carousel adds half the cover edge
 * and subtracts the midpoint.
 */
internal fun coverFlowPlayingCenterOffsetX(coverSize: Dp, carouselWidth: Dp): Dp {
    val midpoint = carouselWidth / 2
    return midpoint / CoverFlowPlayingXDivisor + coverSize / 2 - midpoint
}

internal fun coverFlowBacksideRowCount(result: CoverFlowBacksideResult?): Int = when (result) {
    is CoverFlowBacksideResult.Ready -> if (result.tracks.isEmpty()) 1 else result.tracks.size
    is CoverFlowBacksideResult.Unavailable -> 1
    else -> 0
}

internal fun coverFlowBacksideHasPlayableTracks(result: CoverFlowBacksideResult?): Boolean =
    (result as? CoverFlowBacksideResult.Ready)?.tracks?.isNotEmpty() == true

/**
 * Artwork source for a cover card. Browse/Backside always use the playlist
 * cover (album-centric carousel per Classipod); the embedded Playing front
 * surface switches to the PLAYING TRACK's canonical chain — playback surfaces
 * show per-track artwork, a deliberate product deviation from Classipod's
 * album-centric spec driven by user feedback. Empty track chains (no picUrl
 * anywhere, no file artifact) fall back to the playlist cover rather than
 * rendering the placeholder.
 */
/**
 * Whether a Cover Flow card renders its reflection strip. Reflections stay
 * visible in Browse and embedded Playing, and hide only while flipped to
 * Backside (where the strip keeps occupying its in-bounds height).
 */
internal fun ipodCoverFlowReflectionVisible(
    selected: Boolean,
    playingActive: Boolean,
): Boolean = !selected || playingActive

internal fun coverFlowCardClickEnabled(
    mode: CoverFlowMode,
    playingActive: Boolean,
): Boolean = mode == CoverFlowMode.Browse || playingActive

internal fun coverFlowArtworkUrls(
    playlistUrls: List<String>,
    playingTrackUrls: List<String>,
): List<String> = playingTrackUrls.ifEmpty { playlistUrls }

/**
 * Lazy row keys must be unique per list instance, but a playlist may contain
 * the same song twice — bare `track.id` keys crash LazyColumn with duplicate
 * key collisions. Every row is keyed by its per-id occurrence ordinal, which
 * is injective by construction (the key embeds the full id) and keeps unique
 * ids on the same stable key (`"0:<id>"`) across reorder/insertion.
 */
internal fun coverFlowBacksideRowKeys(trackIds: List<String>): List<String> {
    val seen = mutableMapOf<String, Int>()
    return trackIds.map { id ->
        val occurrence = seen.getOrElse(id) { 0 }
        seen[id] = occurrence + 1
        "$occurrence:$id"
    }
}

@Composable
fun IpodCoverFlow(
    items: List<CoverFlowItem>,
    selectedIndex: Int,
    mode: CoverFlowMode,
    backside: CoverFlowBacksideResult?,
    backsideSelectedIndex: Int,
    playback: PlaybackUiState?,
    currentQueueItem: QueueItem?,
    nowPlayingControls: IpodNowPlayingControlState?,
    onSelectIndex: (Int) -> Unit,
    onSelectActive: () -> Unit,
    onActivateBacksideIndex: (Int) -> Unit,
    onSelectBacksideIndex: (Int) -> Unit,
    onDismissBackside: () -> Unit = {},
    playingTrackId: String? = currentQueueItem?.track?.id,
    isPlaying: Boolean = playback?.playingIntent == true,
    onPlayingCoverClick: () -> Unit = {},
    modifier: Modifier = Modifier,
    onCoverSizePx: (Int) -> Unit = {},
) {
    if (items.isEmpty()) {
        EmptyState(
            icon = PixelIcons.Image,
            title = "没有可显示的封面",
            subtitle = "同步歌单后可在此浏览",
            modifier = modifier.fillMaxSize(),
        )
        return
    }
    val index = selectedIndex.coerceIn(0, items.lastIndex)
    val selectLatest = rememberUpdatedState(onSelectIndex)
    val indexLatest = rememberUpdatedState(index)
    val modeLatest = rememberUpdatedState(mode)
    val lcd = LocalIpodColors.current
    val current = items[index]
    BoxWithConstraints(
        modifier
            .fillMaxSize()
            .clipToBounds()
            .semantics { contentDescription = IpodMenuTree.COVER_FLOW_A11Y }
            .pointerInput(items.size, mode) {
                if (modeLatest.value != CoverFlowMode.Browse) return@pointerInput
                val stepPx = 48.dp.toPx()
                var acc = 0f
                var liveIndex = indexLatest.value
                detectHorizontalDragGestures(
                    onDragStart = {
                        acc = 0f
                        liveIndex = indexLatest.value
                    },
                    onDragEnd = { acc = 0f },
                    onDragCancel = { acc = 0f },
                ) { change, dragAmount ->
                    change.consume()
                    acc += dragAmount
                    while (acc <= -stepPx) {
                        acc += stepPx
                        val next = stepCoverIndex(items.size, liveIndex, 1)
                        if (next == liveIndex) {
                            acc = 0f
                            break
                        }
                        liveIndex = next
                        selectLatest.value(next)
                    }
                    while (acc >= stepPx) {
                        acc -= stepPx
                        val next = stepCoverIndex(items.size, liveIndex, -1)
                        if (next == liveIndex) {
                            acc = 0f
                            break
                        }
                        liveIndex = next
                        selectLatest.value(next)
                    }
                }
            },
    ) {
        val density = LocalDensity.current
        val captionReserve = coverFlowCaptionReserve()
        val coverSize = coverFlowFittedCoverSize(maxWidth, maxHeight, captionReserve)
        val playingCoverSize = coverFlowPlayingCoverSize(coverSize, maxHeight)
        val assemblyHeight = ipodReflectedAssemblyHeight(coverSize)
        val assemblyTop = coverFlowAssemblyTop(maxHeight, assemblyHeight, captionReserve)
        val coverPx = with(density) { coverSize.roundToPx() }
        LaunchedEffect(coverPx) {
            if (coverPx > 0) onCoverSizePx(coverPx)
        }
        // Continuous page position: keep State<Float> un-delegated so page
        // animation ticks only invalidate visible-window membership + card
        // layout/draw scopes, never recomposing the full CoverFlow tree each frame.
        val pageState = animateFloatAsState(
            targetValue = index.toFloat(),
            animationSpec = tween(CoverFlowPageAnimMs, easing = CoverFlowEaseOutSine),
            label = "cfPage",
        )
        val visibleIndices by remember(items.size, index) {
            derivedStateOf {
                val p = pageState.value
                items.indices.filter { i -> i == index || coverFlowInWindow(i - p) }
            }
        }
        val playing = mode == CoverFlowMode.Playing
        if (mode == CoverFlowMode.Backside) {
            // Transparent backdrop scrim behind the active flipped card so
            // tapping the LCD margin around the panel flips it smoothly back.
            Box(
                Modifier
                    .fillMaxSize()
                    .zIndex(CoverFlowBacksideScrimZ)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClickLabel = "返回封面浏览",
                        onClick = onDismissBackside,
                    ),
            )
        }
        for (i in visibleIndices) {
            val delta = i - index
            val item = items[i]
            val selected = item.playlistId == items.getOrNull(index)?.playlistId &&
                mode != CoverFlowMode.Browse && delta == 0
            val playingActive = playing && delta == 0 && selected
            val neighborHidden = coverFlowNeighborHidden(mode, isSelectedCard = delta == 0)
            key(item.playlistId) {
                // Half-step quantized zIndex only changes at the 0.5 midpoint when
                // cards swap front order, avoiding 60fps recomposition of every card.
                val cardZ by remember(i, selected, playingActive, pageState) {
                    derivedStateOf {
                        if (selected && !playingActive) {
                            CoverFlowActiveBacksideZ
                        } else {
                            val halfSteps = (abs(i - pageState.value) * 2f).toInt() / 2f
                            CoverFlowAlbumsZ +
                                (CoverFlowVisibleWindow - halfSteps) / CoverFlowVisibleWindow
                        }
                    }
                }
                CoverFlowCard(
                    item = item,
                    cardIndex = i,
                    pageState = pageState,
                    delta = delta,
                    coverSize = coverSize,
                    carouselWidth = maxWidth,
                    carouselHeight = maxHeight,
                    assemblyTop = assemblyTop,
                    selected = selected,
                    playingActive = playingActive,
                    playingTrack = currentQueueItem?.track.takeIf { playingActive },
                    playingTrackId = playingTrackId,
                    isPlaying = isPlaying,
                    neighborHidden = neighborHidden,
                    backside = backside.takeIf { selected && !playing },
                    backsideSelectedIndex = backsideSelectedIndex,
                    onBacksideRowClick = { row ->
                        onSelectBacksideIndex(row)
                        onActivateBacksideIndex(row)
                    },
                    onDismissBackside = onDismissBackside,
                    clickEnabled = coverFlowCardClickEnabled(mode, playingActive),
                    onClick = {
                        when {
                            playingActive -> onPlayingCoverClick()
                            i == index -> onSelectActive()
                            else -> onSelectIndex(i)
                        }
                    },
                    modifier = Modifier.zIndex(cardZ),
                )
            }
        }
        val captionAlphaState = animateFloatAsState(
            targetValue = if (mode == CoverFlowMode.Browse) 1f else 0f,
            animationSpec = tween(CoverFlowCaptionFadeAnimMs),
            label = "cfCaptionAlpha",
        )
        val showCaption by remember(mode) {
            derivedStateOf { mode == CoverFlowMode.Browse || captionAlphaState.value > 0.001f }
        }
        if (showCaption) {
            // Classipod caption: centered in the lower area directly beneath the
            // cover+reflection assembly, bold black album line over a smaller
            // artist line (here playlist name over track count). Fades smoothly
            // out when flipping open or entering Playing instead of snapping off.
            Column(
                Modifier
                    .align(Alignment.TopCenter)
                    .offset(y = assemblyTop + assemblyHeight + CoverFlowCaptionGap)
                    .fillMaxWidth()
                    .zIndex(CoverFlowCaptionZ)
                    .graphicsLayer { alpha = captionAlphaState.value },
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                IpodOverflowText(
                    text = current.title,
                    color = lcd.text,
                    style = IpodTypography.coverTitle,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                    textAlign = TextAlign.Center,
                    marqueeEnabled = mode == CoverFlowMode.Browse,
                )
                IpodText(
                    text = current.subtitle,
                    color = lcd.text,
                    style = IpodTypography.coverSubtitle,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                )
            }
        }
        val showEmbeddedNowPlaying = mode == CoverFlowMode.Playing &&
            currentQueueItem != null &&
            playback != null &&
            nowPlayingControls != null
        var lastNowPlayingSnapshot by remember {
            mutableStateOf<Triple<QueueItem, PlaybackUiState, IpodNowPlayingControlState>?>(null)
        }
        val currentNowPlayingSnapshot = if (showEmbeddedNowPlaying) {
            Triple(currentQueueItem, playback, nowPlayingControls)
        } else {
            null
        }
        SideEffect {
            if (currentNowPlayingSnapshot != null) {
                lastNowPlayingSnapshot = currentNowPlayingSnapshot
            }
        }
        AnimatedVisibility(
            visible = showEmbeddedNowPlaying,
            enter = fadeIn(tween(260, delayMillis = 120)),
            exit = fadeOut(tween(140)),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxSize()
                .padding(top = CoverFlowPadTop)
                .zIndex(CoverFlowNowPlayingZ),
        ) {
            DisposableEffect(Unit) {
                onDispose { lastNowPlayingSnapshot = null }
            }
            val snapshot = currentNowPlayingSnapshot ?: lastNowPlayingSnapshot
            if (snapshot != null) {
                CoverFlowEmbeddedNowPlaying(
                    item = snapshot.first,
                    playback = snapshot.second,
                    controls = snapshot.third,
                    coverSize = playingCoverSize,
                    marqueeEnabled = mode == CoverFlowMode.Playing,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
    }
}

@Composable
private fun CoverFlowCard(
    item: CoverFlowItem,
    cardIndex: Int,
    pageState: State<Float>,
    delta: Int,
    coverSize: Dp,
    carouselWidth: Dp,
    carouselHeight: Dp,
    assemblyTop: Dp,
    selected: Boolean,
    playingActive: Boolean,
    playingTrack: Track?,
    playingTrackId: String?,
    isPlaying: Boolean,
    neighborHidden: Boolean,
    backside: CoverFlowBacksideResult?,
    backsideSelectedIndex: Int,
    onBacksideRowClick: (Int) -> Unit,
    onDismissBackside: () -> Unit,
    clickEnabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // Browse/Backside paint the playlist cover; the Playing front surface
    // paints the playing track's own artwork through the full canonical chain
    // (downloaded file:// head, file_ server artifact, picUrl ?: al.picUrl,
    // ytimg degradation). The chain is resolution-matched to the carousel's
    // density-aware large-cover policy, and rememberIpodCoverPainter's
    // crossfade carries the artwork gracefully across mode switches and
    // track advances. The reflection shares this painter by design, so it
    // always mirrors the same image; Backside fades the strip out gracefully
    // while Browse and embedded Playing keep it visible.
    val playingTrackUrls = if (playingTrack != null) {
        trackCoverUrls(
            playingTrack,
            ipodLargeCoverRequestPx(with(LocalDensity.current) { coverSize.roundToPx() }),
        )
    } else {
        emptyList()
    }
    val coverPainter = rememberIpodCoverPainter(
        urls = coverFlowArtworkUrls(listOfNotNull(item.coverUrl), playingTrackUrls),
        coverSize = coverSize,
        contentScale = ContentScale.Fit,
        filterQuality = FilterQuality.Medium,
    )
    val (srcW, srcH) = rememberIpodCoverSourcePx(coverPainter)
    val playingMaxEdge = coverFlowPlayingCoverSize(coverSize, carouselHeight)
    val (fittedW, fittedH) = if (playingActive) {
        ipodFitCoverInMax(playingMaxEdge, srcW, srcH)
    } else {
        coverSize to coverSize
    }
    val animMs = if (selected) CoverFlowSelectedAnimMs else CoverFlowActiveAnimMs
    val flipEasing = FastOutSlowInEasing
    // Mode-driven corrections compose additively/multiplicatively over the pure
    // pos-driven browse geometry. Modes lock carousel scrolling, so they only
    // ever engage at pos == 0 where the browse terms are identity (offset 0,
    // scale 1, rotation 0), making the composition exact in every reachable
    // state. rotationY values about one axis add; scale multiplies.
    val modeRotState = animateFloatAsState(
        targetValue = when {
            playingActive -> CoverFlowPlayingRotation
            selected -> CoverFlowSelectedRotation
            else -> 0f
        },
        animationSpec = tween(animMs, easing = flipEasing),
        label = "cfModeRot",
    )
    val modeXState = animateDpAsState(
        targetValue = if (playingActive) {
            coverFlowPlayingCenterOffsetX(playingMaxEdge, carouselWidth)
        } else {
            0.dp
        },
        animationSpec = tween(animMs, easing = flipEasing),
        label = "cfModeX",
    )
    val modeYState = animateDpAsState(
        targetValue = when {
            playingActive -> coverFlowPlayingOffsetY(
                assemblyTop = assemblyTop,
                assemblyHeight = ipodReflectedAssemblyHeight(coverSize),
                carouselHeight = carouselHeight,
            )
            selected -> coverFlowBacksideOffsetY(
                assemblyTop = assemblyTop,
                coverSize = coverSize,
                carouselHeight = carouselHeight,
            )
            else -> 0.dp
        },
        animationSpec = tween(animMs, easing = flipEasing),
        label = "cfModeY",
    )
    val cardAlphaState = animateFloatAsState(
        targetValue = if (neighborHidden) 0f else 1f,
        animationSpec = tween(CoverFlowNeighborFadeAnimMs),
        label = "cfAlpha",
    )
    val partDirection = if (delta != 0) sign(delta.toFloat()) else 0f
    val neighborPartXState = animateDpAsState(
        targetValue = if (neighborHidden) CoverFlowNeighborPartOffset * partDirection else 0.dp,
        animationSpec = tween(CoverFlowNeighborPartAnimMs, easing = FastOutSlowInEasing),
        label = "cfNeighborPartX",
    )
    val showsBacksideFace by remember(cardIndex) {
        derivedStateOf {
            val totalRot = coverFlowRotationY(cardIndex - pageState.value) + modeRotState.value
            coverFlowShowsBacksideFace(totalRot)
        }
    }
    val backsideWidth = coverFlowBacksideWidth(carouselWidth)
    val backsideHeight = coverFlowBacksideHeight(carouselHeight)
    // Backside fades the reflection strip smoothly away as the cover lifts;
    // Browse and embedded Playing keep it visible.
    val reflectionTargetVisible = ipodCoverFlowReflectionVisible(selected, playingActive)
    val reflectionFadeAlpha by animateFloatAsState(
        targetValue = if (reflectionTargetVisible) 1f else 0f,
        animationSpec = tween(CoverFlowReflectionFadeAnimMs),
        label = "cfReflectionAlpha",
    )
    val isBacksideActive = selected && !playingActive
    var lastBackside by remember(item.playlistId) { mutableStateOf<CoverFlowBacksideResult?>(null) }
    var lastBacksideSelectedIndex by remember(item.playlistId) { mutableIntStateOf(0) }
    SideEffect {
        if (isBacksideActive) {
            if (backside != null) lastBackside = backside
            lastBacksideSelectedIndex = backsideSelectedIndex
        }
    }
    LaunchedEffect(isBacksideActive, showsBacksideFace) {
        if (!isBacksideActive && !showsBacksideFace) {
            lastBackside = null
        }
    }
    Box(
        modifier
            .offset {
                val pos = cardIndex - pageState.value
                val centerX = carouselWidth.toPx() / 2f
                val xPx = centerX + coverFlowOffsetX(pos, carouselWidth).toPx() +
                    modeXState.value.toPx() + neighborPartXState.value.toPx() - coverSize.toPx() / 2f
                IntOffset(xPx.roundToInt(), assemblyTop.roundToPx())
            }
            .size(width = coverSize, height = ipodReflectedAssemblyHeight(coverSize))
            .graphicsLayer {
                val pos = cardIndex - pageState.value
                val totalRot = coverFlowRotationY(pos) + modeRotState.value
                rotationY = totalRot
                val totalScale = coverFlowScale(pos)
                scaleX = totalScale
                scaleY = totalScale
                translationY = modeYState.value.toPx()
                // Browse/Playing use exact cover edge width; when showing the
                // backside face past 90°, track the panel's actual scaled width
                // so cameraDistance stays strictly continuous across ±90° and
                // prevents extreme perspective distortion as it unfolds.
                val cameraWidthPx = if (coverFlowShowsBacksideFace(totalRot)) {
                    val expandProgress = coverFlowBacksideExpandProgress(totalRot)
                    val backsideScaleX = coverFlowBacksideScaleX(coverSize, backsideWidth, expandProgress)
                    maxOf(size.width, backsideWidth.toPx() * backsideScaleX)
                } else {
                    size.width
                }
                cameraDistance = coverFlowCameraDistance(cameraWidthPx)
                transformOrigin = TransformOrigin(0.5f, 0.5f)
                clip = false
            }
            .then(
                if (playingActive) {
                    Modifier.semantics { contentDescription = "查看歌词" }
                } else {
                    Modifier
                },
            )
            .clickable(
                enabled = clickEnabled && !showsBacksideFace,
                interactionSource = remember(item.playlistId) {
                    MutableInteractionSource()
                },
                indication = null,
                role = if (playingActive) Role.Button else null,
                onClick = onClick,
            ),
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer {
                    val pos = cardIndex - pageState.value
                    val totalRot = coverFlowRotationY(pos) + modeRotState.value
                    val frontAlpha = if (coverFlowShowsFrontFace(totalRot)) 1f else 0f
                    alpha = coverFlowOpacity(pos) * cardAlphaState.value * frontAlpha
                    clip = false
                },
            contentAlignment = if (playingActive) Alignment.Center else Alignment.BottomCenter,
        ) {
            IpodReflectedCover(
                painter = coverPainter,
                coverSize = fittedW,
                coverHeight = fittedH,
                contentDescription = item.title,
                reflectionVisible = reflectionTargetVisible || reflectionFadeAlpha > 0.001f,
                reflectionAlphaMultiplier = reflectionFadeAlpha,
                showPlaceholder = true,
                showArtworkBorder = true,
            )
        }
        // The backside panel anchors to the cover square (the top coverSize x
        // coverSize of the assembly): requiredSize auto-centering centers the
        // carousel-proportional panel on that square, and modeY translates that
        // square's center to carouselHeight / 2 so the panel sits dead-center.
        if (isBacksideActive || showsBacksideFace) {
            val pos = cardIndex - pageState.value
            val totalRot = coverFlowRotationY(pos) + modeRotState.value
            val expandProgress = coverFlowBacksideExpandProgress(totalRot)
            val backsideScaleX = coverFlowBacksideScaleX(coverSize, backsideWidth, expandProgress)
            val backsideScaleY = coverFlowBacksideScaleY(coverSize, backsideHeight, expandProgress)
            val cardVisibilityAlpha = coverFlowOpacity(pos) * cardAlphaState.value
            Box(
                Modifier
                    .size(coverSize)
                    .align(Alignment.TopCenter),
            ) {
                CoverFlowBackside(
                    item = item,
                    result = if (isBacksideActive) backside else lastBackside,
                    selectedIndex = if (isBacksideActive) backsideSelectedIndex else lastBacksideSelectedIndex,
                    playingTrackId = playingTrackId,
                    isPlaying = isPlaying,
                    showsBacksideFace = showsBacksideFace,
                    interactive = isBacksideActive && showsBacksideFace,
                    visibilityAlpha = cardVisibilityAlpha,
                    expandProgress = expandProgress,
                    scaleX = backsideScaleX,
                    scaleY = backsideScaleY,
                    onRowClick = onBacksideRowClick,
                    onDismissBackside = onDismissBackside,
                    carouselWidth = carouselWidth,
                    carouselHeight = carouselHeight,
                )
            }
        }
    }
}

@Composable
private fun CoverFlowBackside(
    item: CoverFlowItem,
    result: CoverFlowBacksideResult?,
    selectedIndex: Int,
    playingTrackId: String?,
    isPlaying: Boolean,
    showsBacksideFace: Boolean,
    interactive: Boolean,
    visibilityAlpha: Float,
    expandProgress: Float,
    scaleX: Float,
    scaleY: Float,
    onRowClick: (Int) -> Unit,
    onDismissBackside: () -> Unit,
    carouselWidth: Dp,
    carouselHeight: Dp,
) {
    val width = coverFlowBacksideWidth(carouselWidth)
    val lcd = LocalIpodColors.current
    val height = coverFlowBacksideHeight(carouselHeight)
    val title = (result as? CoverFlowBacksideResult.Ready)?.title ?: item.title
    val subtitle = (result as? CoverFlowBacksideResult.Ready)?.subtitle ?: item.subtitle
    val cardShape = RoundedCornerShape(2.dp)
    Column(
        Modifier
            // requiredSize is load-bearing: the overlay box enforces exact
            // cover-size constraints on its children, so ordinary .size() is
            // coerced back to the cover box. requiredSize ignores the incoming
            // maximum constraints, making the panel geometry real measured
            // layout centered symmetrically on the cover square.
            .requiredSize(width, height)
            .graphicsLayer {
                // Counter-rotation is explicit: Compose has no CSS preserve-3d
                // backface model, and backside text must never render mirrored.
                rotationY = 180f
                this.scaleX = scaleX
                this.scaleY = scaleY
                alpha = if (showsBacksideFace) visibilityAlpha else 0f
                transformOrigin = TransformOrigin(0.5f, 0.5f)
                shadowElevation = if (showsBacksideFace) 6.dp.toPx() * expandProgress * visibilityAlpha else 0f
                shape = cardShape
                clip = true
                ambientShadowColor = Color.Black.copy(alpha = 0.28f)
                spotShadowColor = Color.Black.copy(alpha = 0.28f)
            }
            .background(lcd.background, cardShape)
            .border(1.dp, lcd.divider, cardShape)
            .clickable(
                enabled = interactive,
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = {},
            ),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .background(Brush.verticalGradient(listOf(Color(0xFF6585AD), Color(0xFF52739B))))
                .drawBehind {
                    val h = 1.dp.toPx()
                    drawRect(Color.White.copy(alpha = 0.22f), Offset.Zero, Size(size.width, h))
                    drawRect(Color(0xFF476486), Offset(0f, size.height - h), Size(size.width, h))
                }
                .clickable(
                    enabled = interactive,
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    role = Role.Button,
                    onClickLabel = "返回封面浏览",
                    onClick = onDismissBackside,
                )
                .padding(horizontal = 8.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IpodText(
                text = "‹",
                color = Color.White.copy(alpha = 0.85f),
                style = IpodTypography.coverTitle,
            )
            Spacer(Modifier.width(6.dp))
            Column(Modifier.weight(1f)) {
                IpodOverflowText(
                    text = title,
                    color = Color.White,
                    style = IpodTypography.coverTitle,
                    modifier = Modifier.fillMaxWidth(),
                    marqueeEnabled = interactive,
                )
                IpodText(
                    text = subtitle,
                    color = Color.White.copy(alpha = 0.88f),
                    style = IpodTypography.coverSubtitle,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            when (result) {
                null, is CoverFlowBacksideResult.Loading -> {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text("加载中…", color = LocalIpodColors.current.textSecondary, fontSize = 14.sp)
                    }
                }
                is CoverFlowBacksideResult.Ready -> if (result.tracks.isNotEmpty()) {
                    val listState = rememberLazyListState()
                    LaunchedEffect(selectedIndex, result.tracks.size) {
                        listState.jumpToSelectedIfHidden(selectedIndex)
                    }
                    // A playlist may list the same song more than once; bare
                    // track.id keys crash LazyColumn with a duplicate-key
                    // IllegalArgumentException. Occurrence-aware keys are
                    // unique by construction and stable for unique ids.
                    val rowKeys = remember(result.tracks) {
                        coverFlowBacksideRowKeys(result.tracks.map { it.id })
                    }
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        state = listState,
                        userScrollEnabled = interactive,
                    ) {
                        itemsIndexed(result.tracks, key = { index, _ -> rowKeys[index] }) { index, track ->
                            CoverFlowTrackRow(
                                track = track,
                                selected = index == selectedIndex,
                                isCurrentTrack = playingTrackId != null && track.id == playingTrackId,
                                isPlaying = isPlaying,
                                interactive = interactive,
                                onClick = { onRowClick(index) },
                            )
                        }
                    }
                } else {
                    CoverFlowBacksideFallback(
                        message = "歌单为空",
                        selectedIndex = selectedIndex,
                        interactive = interactive,
                        onOpen = { onRowClick(0) },
                    )
                }
                is CoverFlowBacksideResult.Unavailable -> {
                    CoverFlowBacksideFallback(
                        message = result.reason?.takeIf { it.isNotBlank() } ?: "歌单不可用",
                        selectedIndex = selectedIndex,
                        interactive = interactive,
                        onOpen = { onRowClick(0) },
                    )
                }
            }
        }
    }
}

@Composable
private fun CoverFlowTrackRow(
    track: Track,
    selected: Boolean,
    isCurrentTrack: Boolean,
    isPlaying: Boolean,
    interactive: Boolean,
    onClick: () -> Unit,
) {
    val lcd = LocalIpodColors.current
    val fg = if (selected) lcd.selectedForeground else lcd.text
    val secondaryFg = if (selected) lcd.selectedForeground.copy(alpha = 0.9f) else lcd.textSecondary
    Row(
        Modifier
            .fillMaxWidth()
            .height(IpodMenuRowHeight)
            .then(if (selected) Modifier.background(lcd.selectedBrush) else Modifier)
            .drawBehind {
                if (!selected) {
                    val h = 0.5.dp.toPx().coerceAtLeast(1f)
                    drawRect(
                        lcd.divider.copy(alpha = 0.35f),
                        Offset(0f, size.height - h),
                        Size(size.width, h),
                    )
                }
            }
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                enabled = interactive,
                role = Role.Button,
                onClick = onClick,
            )
            .padding(horizontal = 8.dp)
            .semantics { semanticsSelected = selected },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IpodOverflowText(
            text = track.name.ifBlank { "(未命名)" },
            color = fg,
            style = IpodTypography.menu,
            modifier = Modifier.weight(1f),
            marqueeEnabled = selected && interactive,
        )
        if (isCurrentTrack) {
            Spacer(Modifier.width(6.dp))
            Icon(
                imageVector = if (isPlaying) IpodIcons.Play else IpodIcons.Pause,
                contentDescription = if (isPlaying) "正在播放" else "已暂停",
                tint = if (selected) lcd.selectedForeground else lcd.playbackIcon,
                modifier = Modifier.size(11.dp),
            )
        }
        if (track.durationMs > 0L) {
            Spacer(Modifier.width(6.dp))
            IpodText(
                text = formatDurationMs(track.durationMs),
                color = secondaryFg,
                style = IpodTypography.duration,
                maxLines = 1,
                softWrap = false,
                textAlign = TextAlign.End,
                modifier = Modifier.widthIn(min = 38.dp),
            )
        }
    }
}

@Composable
private fun CoverFlowBacksideFallback(
    message: String,
    selectedIndex: Int,
    interactive: Boolean,
    onOpen: () -> Unit,
) {
    Column(Modifier.fillMaxSize()) {
        Text(
            text = message,
            color = LocalIpodColors.current.textSecondary,
            fontSize = 14.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
        )
        IpodMenuRow(
            label = IpodMenuTree.OPEN_TITLE,
            selected = selectedIndex == 0,
            enabled = true,
            onClick = { if (interactive) onOpen() },
        )
    }
}

/** Embedded Now Playing composition with artwork hidden but layout preserved. */
@Composable
private fun CoverFlowEmbeddedNowPlaying(
    item: QueueItem,
    playback: PlaybackUiState,
    controls: IpodNowPlayingControlState,
    coverSize: Dp,
    marqueeEnabled: Boolean,
    modifier: Modifier = Modifier,
) {
    val lcd = LocalIpodColors.current
    val track = item.track
    val ownedPositionMs = if (playback.progressOwnerQueueId == item.queueId) playback.positionMs else 0L
    Column(modifier) {
        Row(
            Modifier
                .weight(7f)
                .fillMaxWidth()
                .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // hideArtwork preserves the metadata grid slot for the dynamic cover
            // edge; the rotated active cover behind this panel remains the artwork.
            Spacer(Modifier.size(coverSize))
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                IpodOverflowText(
                    text = track.name.ifBlank { "(未命名)" },
                    color = lcd.text,
                    style = IpodTypography.nowPlayingTitle,
                    modifier = Modifier.fillMaxWidth(),
                    marqueeEnabled = marqueeEnabled,
                )
                Spacer(Modifier.height(4.dp))
                IpodText(
                    text = track.artistsText,
                    color = lcd.textSecondary,
                    style = IpodTypography.nowPlayingMeta,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.fillMaxWidth(),
                )
                track.albumName?.takeIf { it.isNotBlank() }?.let { album ->
                    Spacer(Modifier.height(4.dp))
                    IpodText(
                        text = album,
                        color = lcd.textSecondary,
                        style = IpodTypography.nowPlayingMeta,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
        IpodNowPlayingControlLanes(
            state = controls,
            playback = playback,
            ownedPositionMs = ownedPositionMs,
            modifier = Modifier
                .weight(3f)
                .fillMaxWidth()
                .padding(horizontal = 12.dp),
        )
    }
}
