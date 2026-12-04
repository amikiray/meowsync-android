package io.github.aimkiray.meowsync.ui.ipod

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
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
import io.github.aimkiray.meowsync.feature.home.CoverFlowBacksideResult
import io.github.aimkiray.meowsync.ui.components.EmptyState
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
internal const val CoverFlowSelectedAnimMs = 500
internal const val CoverFlowActiveAnimMs = 300
internal const val CoverFlowBacksideExitAnimMs = 300
internal const val CoverFlowFadeAnimMs = 350

internal const val CoverFlowSelectedRotation = -180f
internal const val CoverFlowPlayingRotation = 35f
internal const val CoverFlowSelectedTranslateYFraction = 0.25f
internal val CoverFlowPlayingY = 8.dp
internal val CoverFlowPlayingVerticalPadding = 10.dp
internal const val CoverFlowPlayingXDivisor = 9f
internal val CoverFlowPadTop = 20.dp
internal val CoverFlowCaptionGap = 8.dp
internal val CoverFlowCaptionTitleLine = 19.2.dp
internal val CoverFlowCaptionSubtitleLine = 16.8.dp

/** Title + subtitle line heights plus the gap under the assembly. */
internal fun coverFlowCaptionReserve(): Dp =
    CoverFlowCaptionGap + CoverFlowCaptionTitleLine + CoverFlowCaptionSubtitleLine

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
 * Backside panel sizing as a fraction of the CAROUSEL (not the cover). The
 * panel is meowsync's own feature with no Classipod/tannerv spec: at the
 * dynamic cover sizes (~102dp) the retired cover-proportional panel fit only
 * ~4 rows and clipped them at the bottom edge. Sizing to the carousel fits the
 * title header plus as many rows as reasonably fit in the carousel area.
 */
internal const val CoverFlowBacksideWidthFraction = 0.85f
internal const val CoverFlowBacksideHeightFraction = 0.85f

/**
 * Sibling stacking: carousel covers above the embedded Now Playing panel above
 * the caption. Cover z is [CoverFlowAlbumsZ] plus a within-window fraction so
 * the active cover (smallest |pos|) is always topmost.
 */
internal const val CoverFlowCaptionZ = 0f
internal const val CoverFlowNowPlayingZ = 1f
internal const val CoverFlowAlbumsZ = 2f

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
                var acc = 0f
                detectDragGestures(
                    onDragEnd = { acc = 0f },
                    onDragCancel = { acc = 0f },
                ) { change, dragAmount ->
                    change.consume()
                    acc += dragAmount.x
                    if (acc <= -48f) {
                        acc = 0f
                        selectLatest.value(stepCoverIndex(items.size, indexLatest.value, 1))
                    } else if (acc >= 48f) {
                        acc = 0f
                        selectLatest.value(stepCoverIndex(items.size, indexLatest.value, -1))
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
        // Continuous page position: every per-tick transition runs on the
        // upstream 400ms easeOutSine clock, and cover geometry is a pure
        // function of pos = index - page evaluated each frame.
        val page by animateFloatAsState(
            targetValue = index.toFloat(),
            animationSpec = tween(CoverFlowPageAnimMs, easing = CoverFlowEaseOutSine),
            label = "cfPage",
        )
        val playing = mode == CoverFlowMode.Playing
        for (i in items.indices) {
            val pos = i - page
            if (!coverFlowInWindow(pos)) continue
            val delta = i - index
            val item = items[i]
            val selected = item.playlistId == items.getOrNull(index)?.playlistId &&
                mode != CoverFlowMode.Browse && delta == 0
            val playingActive = playing && delta == 0 && selected
            key(item.playlistId) {
                CoverFlowCard(
                    item = item,
                    pos = pos,
                    coverSize = coverSize,
                    carouselWidth = maxWidth,
                    carouselHeight = maxHeight,
                    assemblyTop = assemblyTop,
                    selected = selected,
                    playingActive = playingActive,
                    playingTrack = currentQueueItem?.track.takeIf { playingActive },
                    neighborFaded = playing && !playingActive,
                    backside = backside.takeIf { selected && !playing },
                    backsideSelectedIndex = backsideSelectedIndex,
                    onBacksideRowClick = { row ->
                        onSelectBacksideIndex(row)
                        onActivateBacksideIndex(row)
                    },
                    clickEnabled = coverFlowCardClickEnabled(mode, playingActive),
                    onClick = {
                        when {
                            playingActive -> onPlayingCoverClick()
                            i == index -> onSelectActive()
                            else -> onSelectIndex(i)
                        }
                    },
                    modifier = Modifier.zIndex(
                        CoverFlowAlbumsZ +
                            (CoverFlowVisibleWindow - abs(pos)) / CoverFlowVisibleWindow,
                    ),
                )
            }
        }
        if (mode == CoverFlowMode.Browse) {
            // Classipod caption: centered in the lower area directly beneath the
            // cover+reflection assembly, bold black album line over a smaller
            // artist line (here playlist name over track count). Browse-only:
            // in Backside the flipped panel owns the visual focus (the caption
            // bled through beneath the panel bottom on device), and Playing
            // replaces it with the embedded Now Playing panel.
            Column(
                Modifier
                    .align(Alignment.TopCenter)
                    .offset(y = assemblyTop + assemblyHeight + CoverFlowCaptionGap)
                    .fillMaxWidth()
                    .zIndex(CoverFlowCaptionZ),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                IpodOverflowText(
                    text = current.title,
                    color = lcd.text,
                    style = IpodTypography.coverTitle,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                    textAlign = TextAlign.Center,
                    marqueeEnabled = true,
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
        } else if (currentQueueItem != null && playback != null && nowPlayingControls != null) {
            CoverFlowEmbeddedNowPlaying(
                item = currentQueueItem,
                playback = playback,
                controls = nowPlayingControls,
                coverSize = playingCoverSize,
                marqueeEnabled = mode == CoverFlowMode.Playing,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxSize()
                    .padding(top = CoverFlowPadTop)
                    .zIndex(CoverFlowNowPlayingZ),
            )
        }
    }
}

@Composable
private fun CoverFlowCard(
    item: CoverFlowItem,
    pos: Float,
    coverSize: Dp,
    carouselWidth: Dp,
    carouselHeight: Dp,
    assemblyTop: Dp,
    selected: Boolean,
    playingActive: Boolean,
    playingTrack: Track?,
    neighborFaded: Boolean,
    backside: CoverFlowBacksideResult?,
    backsideSelectedIndex: Int,
    onBacksideRowClick: (Int) -> Unit,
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
    // always mirrors the same image; Backside hides the strip while Browse and
    // embedded Playing keep it visible (reflectionVisible below).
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
    // Mode-driven corrections compose additively/multiplicatively over the pure
    // pos-driven browse geometry. Modes lock carousel scrolling, so they only
    // ever engage at pos == 0 where the browse terms are identity (offset 0,
    // scale 1, rotation 0), making the composition exact in every reachable
    // state. rotationY values about one axis add; scale multiplies.
    val modeRot by animateFloatAsState(
        targetValue = when {
            playingActive -> CoverFlowPlayingRotation
            selected -> CoverFlowSelectedRotation
            else -> 0f
        },
        animationSpec = tween(animMs),
        label = "cfModeRot",
    )
    val modeX by animateDpAsState(
        targetValue = if (playingActive) {
            coverFlowPlayingCenterOffsetX(playingMaxEdge, carouselWidth)
        } else {
            0.dp
        },
        animationSpec = tween(animMs),
        label = "cfModeX",
    )
    val modeY by animateDpAsState(
        targetValue = when {
            playingActive -> coverFlowPlayingOffsetY(
                assemblyTop = assemblyTop,
                assemblyHeight = ipodReflectedAssemblyHeight(coverSize),
                carouselHeight = carouselHeight,
            )
            selected -> coverSize * CoverFlowSelectedTranslateYFraction
            else -> 0.dp
        },
        animationSpec = tween(animMs),
        label = "cfModeY",
    )
    val cardAlpha by animateFloatAsState(
        targetValue = if (neighborFaded) 0f else 1f,
        animationSpec = tween(CoverFlowFadeAnimMs),
        label = "cfAlpha",
    )
    // Front face hides only for the Backside flip; embedded Playing keeps the
    // active cover visible as the artwork surface (rotated +35°, with reflection).
    val frontAlpha by animateFloatAsState(
        targetValue = if (selected && !playingActive) 0f else 1f,
        animationSpec = tween(CoverFlowSelectedAnimMs),
        label = "cfFrontAlpha",
    )
    // Backside hides the reflection; Browse and embedded Playing keep it. The
    // strip stays in-bounds either way, so assembly alpha never clips it.
    val reflectionVisible = ipodCoverFlowReflectionVisible(selected, playingActive)
    Box(
        modifier
            .offset {
                val centerX = carouselWidth.toPx() / 2f
                val xPx = centerX + coverFlowOffsetX(pos, carouselWidth).toPx() +
                    modeX.toPx() - coverSize.toPx() / 2f
                IntOffset(xPx.roundToInt(), assemblyTop.roundToPx())
            }
            .size(width = coverSize, height = ipodReflectedAssemblyHeight(coverSize))
            .graphicsLayer {
                rotationY = coverFlowRotationY(pos) + modeRot
                val totalScale = coverFlowScale(pos)
                scaleX = totalScale
                scaleY = totalScale
                translationY = modeY.toPx()
                // Frame width in px IS the cover edge in px: the frame is exactly
                // coverSize wide. See coverFlowCameraDistance for the /25.2 derivation.
                cameraDistance = coverFlowCameraDistance(size.width)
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
                enabled = clickEnabled,
                interactionSource = remember(item.playlistId) {
                    MutableInteractionSource()
                },
                indication = null,
                role = if (playingActive) Role.Button else null,
                onClick = onClick,
            ),
    ) {
        val assemblyAlpha = coverFlowOpacity(pos) * cardAlpha * frontAlpha
        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer {
                    alpha = assemblyAlpha
                    clip = false
                },
            contentAlignment = if (playingActive) Alignment.Center else Alignment.BottomCenter,
        ) {
            IpodReflectedCover(
                painter = coverPainter,
                coverSize = fittedW,
                coverHeight = fittedH,
                contentDescription = item.title,
                reflectionVisible = reflectionVisible,
                showPlaceholder = true,
            )
        }
        // The backside panel anchors to the cover square (the top coverSize x
        // coverSize of the assembly): requiredSize auto-centering centers the
        // carousel-proportional panel on that square, so it stays glued to the
        // flipping card while sizing itself from the carousel dimensions.
        Box(
            Modifier
                .size(coverSize)
                .align(Alignment.TopCenter),
        ) {
            AnimatedVisibility(
                visible = selected && !playingActive,
                enter = fadeIn(tween(CoverFlowSelectedAnimMs)) +
                    scaleIn(tween(CoverFlowSelectedAnimMs), initialScale = 0.3f),
                exit = fadeOut(tween(CoverFlowBacksideExitAnimMs)) +
                    scaleOut(tween(CoverFlowBacksideExitAnimMs), targetScale = 0.3f),
            ) {
                CoverFlowBackside(
                    item = item,
                    result = backside,
                    selectedIndex = backsideSelectedIndex,
                    onRowClick = onBacksideRowClick,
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
    onRowClick: (Int) -> Unit,
    carouselWidth: Dp,
    carouselHeight: Dp,
) {
    val width = coverFlowBacksideWidth(carouselWidth)
    val lcd = LocalIpodColors.current
    val height = coverFlowBacksideHeight(carouselHeight)
    val title = (result as? CoverFlowBacksideResult.Ready)?.title ?: item.title
    val subtitle = (result as? CoverFlowBacksideResult.Ready)?.subtitle ?: item.subtitle
    Column(
        Modifier
            // requiredSize is load-bearing: the overlay box enforces exact
            // cover-size constraints on its children, so ordinary .size() is
            // coerced back to the cover box. requiredSize ignores the incoming
            // maximum constraints, making the panel geometry real measured
            // layout. The constraint violation triggers framework auto-centering:
            // the parent only ever sees the coerced apparent size, and at
            // placement time the real layout is centered on that apparent
            // space — the panel is symmetric about the cover box in both axes,
            // so no manual offset correction is needed. rotationY spins about
            // the vertical axis, so neither the card rotation nor the
            // counter-rotation below disturbs vertical offsets.
            //
            // Hit testing the overflow region is sound by Compose hit-test
            // construction: child recursion is pruned only by clipping layers,
            // never by intermediate parent bounds, and no ancestor of this node
            // clips (the card graphicsLayer sets clip = false and the
            // AnimatedVisibility enter/exit is fade+scale only).
            .requiredSize(width, height)
            .graphicsLayer {
                // Counter-rotation is explicit: Compose has no CSS preserve-3d
                // backface model, and backside text must never render mirrored.
                rotationY = 180f
            }
            .border(1.dp, lcd.divider, RectangleShape)
            .background(lcd.background),
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .background(Brush.verticalGradient(listOf(Color(0xFF6585AD), Color(0xFF789AB3))))
                .drawBehind {
                    val h = 1.dp.toPx()
                    drawRect(Color(0xFF6D87A3), Offset(0f, size.height - h), Size(size.width, h))
                }
                .padding(horizontal = 8.dp, vertical = 4.dp),
        ) {
            IpodOverflowText(
                text = title,
                color = Color.White,
                style = IpodTypography.coverTitle,
                modifier = Modifier.fillMaxWidth(),
                marqueeEnabled = true,
            )
            IpodText(
                text = subtitle,
                color = Color.White,
                style = IpodTypography.coverSubtitle,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth(),
            )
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
                    LazyColumn(Modifier.fillMaxSize(), state = listState) {
                        itemsIndexed(result.tracks, key = { index, _ -> rowKeys[index] }) { index, track ->
                            IpodMenuRow(
                                label = track.name.ifBlank { "(未命名)" },
                                selected = index == selectedIndex,
                                onClick = { onRowClick(index) },
                            )
                        }
                    }
                } else {
                    CoverFlowBacksideFallback(
                        message = "歌单为空",
                        selectedIndex = selectedIndex,
                        onOpen = { onRowClick(0) },
                    )
                }
                is CoverFlowBacksideResult.Unavailable -> {
                    CoverFlowBacksideFallback(
                        message = result.reason?.takeIf { it.isNotBlank() } ?: "歌单不可用",
                        selectedIndex = selectedIndex,
                        onOpen = { onRowClick(0) },
                    )
                }
            }
        }
    }
}

@Composable
private fun CoverFlowBacksideFallback(
    message: String,
    selectedIndex: Int,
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
            onClick = onOpen,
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
