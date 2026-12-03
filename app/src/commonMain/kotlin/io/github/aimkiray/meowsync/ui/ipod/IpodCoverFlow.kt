package io.github.aimkiray.meowsync.ui.ipod

import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import io.github.aimkiray.meowsync.core.playback.PlaybackUiState
import io.github.aimkiray.meowsync.core.playback.QueueItem
import io.github.aimkiray.meowsync.feature.home.CoverFlowBacksideResult
import io.github.aimkiray.meowsync.ui.components.EmptyState
import io.github.aimkiray.meowsync.ui.pixel.PixelIcons
import kotlin.math.abs

internal val CoverFlowArt = 128.dp
internal val CoverFlowGap = 48.dp
internal val CoverFlowPadTop = 20.dp
internal const val CoverFlowInactiveAngle = 70f
internal const val CoverFlowVisible = 14
internal const val CoverFlowInactiveAnimMs = 250
internal const val CoverFlowActiveAnimMs = 300
internal const val CoverFlowSelectedAnimMs = 500
internal const val CoverFlowBacksideExitAnimMs = 300
internal const val CoverFlowFadeAnimMs = 350

internal const val CoverFlowSelectedRotation = -180f
internal const val CoverFlowPlayingRotation = 35f
internal const val CoverFlowSelectedScale = 0.96f
internal val CoverFlowSelectedTranslateY = 32.dp
internal val CoverFlowActiveLift = 4.dp
internal val CoverFlowPlayingY = 8.dp
internal const val CoverFlowPlayingXDivisor = 9f

internal const val CoverFlowBacksideHorizontalInsetFraction = 0.50f
internal const val CoverFlowBacksideTopInsetFraction = 0.28f
internal const val CoverFlowBacksideBottomInsetFraction = 0.38f

/**
 * Upstream CoverFlow.tsx sibling stacking: AlbumsContainer z-index 2,
 * NowPlayingContainer z-index 1, InfoContainer z-index 0. Higher Compose
 * zIndex draws later (on top), matching the CSS order verbatim.
 */
internal const val CoverFlowCaptionZ = 0f
internal const val CoverFlowNowPlayingZ = 1f
internal const val CoverFlowAlbumsZ = 2f

internal fun coverFlowBacksideWidth(art: Dp): Dp =
    art * (1f + CoverFlowBacksideHorizontalInsetFraction * 2f)
internal fun coverFlowBacksideTopInset(art: Dp): Dp = -art * CoverFlowBacksideTopInsetFraction
internal fun coverFlowBacksideBottomExtension(art: Dp): Dp = art * CoverFlowBacksideBottomInsetFraction
internal fun coverFlowBacksideHeight(art: Dp): Dp =
    art + (art * CoverFlowBacksideTopInsetFraction) + coverFlowBacksideBottomExtension(art)

/**
 * Residual vertical offset after constraint auto-centering. Centering already
 * overhangs the panel symmetrically by (height - art) / 2 top and bottom, but
 * the upstream insets are asymmetric (28% top, 38% bottom), so the panel must
 * shift down by half the difference: for 128dp art, topInset is -35.84dp and
 * bottomExtension is +48.64dp, making this exactly +6.4dp (positive = down).
 */
internal fun coverFlowBacksideYOffset(art: Dp): Dp =
    (coverFlowBacksideBottomExtension(art) + coverFlowBacksideTopInset(art)) / 2

/**
 * RenderNode camera distance is in pixels. 1.25× the cover width matches the
 * upstream `perspective: 500px` recipe for 128px art.
 */
internal const val CoverFlowCameraMul = 500f / 128f

internal fun coverFlowCameraDistancePx(artPx: Float): Float =
    (artPx * CoverFlowCameraMul).coerceAtLeast(1f)

/** CSS perspective scale equivalence for translateZ(z) at a 500px camera. */
internal fun coverFlowPerspectiveScale(zPx: Float, perspectivePx: Float = 500f): Float =
    perspectivePx / (perspectivePx - zPx)

internal const val CoverFlowTranslateZInactive = -65f
internal const val CoverFlowTranslateZActive = 20f
internal const val CoverFlowInactiveScaleBase = 1.1f

/** Upstream x transforms are logical CSS-px values; Compose keeps them in dp. */
internal val CoverFlowInactiveMidX = 46.dp
internal val CoverFlowInactiveLeftX = (-48).dp
internal val CoverFlowInactiveRightX = 24.dp
internal val CoverFlowActiveXInset = 60.dp

internal fun coverFlowOffsetX(offset: Int, midpoint: Dp): Dp {
    if (offset == 0) return 0.dp
    val valBeforeSide = midpoint - CoverFlowInactiveMidX + CoverFlowGap * offset.toFloat()
    return valBeforeSide + if (offset < 0) CoverFlowInactiveLeftX else CoverFlowInactiveRightX
}

/** Active upstream transform is translate3d(midpoint.x - 60px, 4px, 20px). */
internal fun coverFlowActiveX(midpoint: Dp): Dp = midpoint - CoverFlowActiveXInset

/** Embedded-playing active transform begins at translate(midpoint.x / 9, 8px). */
internal fun coverFlowPlayingX(midpoint: Dp): Dp = midpoint / CoverFlowPlayingXDivisor

/**
 * Logical (dp) left edge of a cover before density scaling. The playing-active
 * transform replaces the whole active transform upstream, so its x term is
 * `midpoint.x / 9` rather than `midpoint - 60`.
 */
internal fun coverFlowLeftXDp(
    offset: Int,
    viewportWidth: Dp,
    playingActive: Boolean = false,
): Dp {
    val midpoint = viewportWidth / 2
    return if (playingActive && offset == 0) {
        coverFlowPlayingX(midpoint)
    } else if (offset == 0) {
        coverFlowActiveX(midpoint)
    } else {
        coverFlowOffsetX(offset, midpoint)
    }
}

internal fun coverFlowLeftXPx(offset: Int, viewportWidth: Dp, density: Density): Int =
    with(density) { coverFlowLeftXDp(offset, viewportWidth).roundToPx() }

/**
 * Perspective-scale equivalence of the upstream translateZ terms. The playing
 * transform replaces the entire active transform upstream (no translateZ(20px)
 * survives), so the playing-active card renders at its bare scale multiplier.
 */
internal fun coverFlowZScale(active: Boolean, playingActive: Boolean, scaleMultiplier: Float): Float =
    when {
        active && playingActive -> scaleMultiplier
        active -> coverFlowPerspectiveScale(CoverFlowTranslateZActive) * scaleMultiplier
        else -> CoverFlowInactiveScaleBase * coverFlowPerspectiveScale(CoverFlowTranslateZInactive)
    }

internal data class CoverFlowCardTarget(
    val rotationY: Float,
    val scaleMultiplier: Float,
    val translateY: Dp,
    val cardAlpha: Float,
    val frontAlpha: Float,
    val reflectionVisible: Boolean,
)

/** Final visual targets for the Compose preserve-3d/backface emulation. */
internal fun coverFlowCardTarget(
    active: Boolean,
    selected: Boolean,
    playing: Boolean,
    delta: Int,
): CoverFlowCardTarget = when {
    active && playing -> CoverFlowCardTarget(
        rotationY = CoverFlowPlayingRotation,
        scaleMultiplier = 1f,
        translateY = CoverFlowPlayingY,
        cardAlpha = 1f,
        frontAlpha = 1f,
        // Upstream's selected cascade removes `-webkit-box-reflect`; the
        // playing cascade overrides transform/opacity but never restores it.
        reflectionVisible = false,
    )
    active && selected -> CoverFlowCardTarget(
        rotationY = CoverFlowSelectedRotation,
        scaleMultiplier = CoverFlowSelectedScale,
        translateY = CoverFlowSelectedTranslateY,
        cardAlpha = 1f,
        frontAlpha = 0f,
        reflectionVisible = false,
    )
    active -> CoverFlowCardTarget(
        rotationY = 0f,
        scaleMultiplier = 1f,
        translateY = CoverFlowActiveLift,
        cardAlpha = 1f,
        frontAlpha = 1f,
        reflectionVisible = true,
    )
    else -> CoverFlowCardTarget(
        rotationY = if (delta < 0) CoverFlowInactiveAngle else -CoverFlowInactiveAngle,
        scaleMultiplier = 1f,
        translateY = 0.dp,
        cardAlpha = if (playing) 0f else 1f,
        frontAlpha = 1f,
        reflectionVisible = true,
    )
}

/**
 * Product opacity applied inside the reflected cover's exact-bounds leaf layers.
 * It must not be re-applied to the card ancestor: fractional ancestor alpha
 * creates an offscreen layer bounded by the source cover and clips the replica.
 */
internal fun coverFlowReflectedCoverAlpha(cardAlpha: Float, frontAlpha: Float): Float =
    cardAlpha * frontAlpha

internal fun coverFlowBacksideRowCount(result: CoverFlowBacksideResult?): Int = when (result) {
    is CoverFlowBacksideResult.Ready -> if (result.tracks.isEmpty()) 1 else result.tracks.size
    is CoverFlowBacksideResult.Unavailable -> 1
    else -> 0
}

internal fun coverFlowBacksideHasPlayableTracks(result: CoverFlowBacksideResult?): Boolean =
    (result as? CoverFlowBacksideResult.Ready)?.tracks?.isNotEmpty() == true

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
    modifier: Modifier = Modifier,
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
    Box(modifier.fillMaxSize()) {
        BoxWithConstraints(
            Modifier
                .fillMaxSize()
                .zIndex(CoverFlowAlbumsZ)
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
            val top = with(density) { CoverFlowPadTop.roundToPx() }
            val from = (index - CoverFlowVisible).coerceAtLeast(0)
            val to = (index + CoverFlowVisible).coerceAtMost(items.lastIndex)
            val order = (from..to).sortedByDescending { abs(it - index) }
            val playing = mode == CoverFlowMode.Playing
            for (i in order) {
                val delta = i - index
                val item = items[i]
                val selected = item.playlistId == items.getOrNull(index)?.playlistId &&
                    mode != CoverFlowMode.Browse && delta == 0
                val playingActive = playing && delta == 0 && selected
                key(item.playlistId) {
                    // x is a transform term upstream, so it animates on the same
                    // clock as rotation/translation instead of jumping layout
                    // offsets — most visible on playing entry, where the active
                    // cover glides from midpoint - 60 to midpoint / 9.
                    val animMs = if (selected) {
                        CoverFlowSelectedAnimMs
                    } else if (delta == 0) {
                        CoverFlowActiveAnimMs
                    } else {
                        CoverFlowInactiveAnimMs
                    }
                    val leftDp by animateDpAsState(
                        targetValue = coverFlowLeftXDp(delta, maxWidth, playingActive),
                        animationSpec = tween(animMs),
                        label = "cfX",
                    )
                    CoverFlowCard(
                        item = item,
                        delta = delta,
                        selected = selected,
                        playing = playing,
                        backside = backside.takeIf { selected && !playing },
                        backsideSelectedIndex = backsideSelectedIndex,
                        onBacksideRowClick = { row ->
                            onSelectBacksideIndex(row)
                            onActivateBacksideIndex(row)
                        },
                        modifier = Modifier
                            .zIndex((CoverFlowVisible - abs(delta)).toFloat())
                            .offset { IntOffset(leftDp.roundToPx(), top) }
                            .size(CoverFlowArt)
                            .clickable(
                                enabled = mode == CoverFlowMode.Browse,
                                interactionSource = remember(item.playlistId) {
                                    MutableInteractionSource()
                                },
                                indication = null,
                            ) {
                                if (i == index) onSelectActive() else onSelectIndex(i)
                            },
                    )
                }
            }
        }
        if (mode != CoverFlowMode.Playing) {
            Column(
                Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .zIndex(CoverFlowCaptionZ)
                    .padding(bottom = 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text = current.title,
                    modifier = Modifier.padding(horizontal = 16.dp),
                    color = lcd.text,
                    style = IpodTypography.coverTitle,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                )
                Text(
                    text = current.subtitle,
                    modifier = Modifier.padding(horizontal = 16.dp),
                    color = lcd.text,
                    style = IpodTypography.coverTitle,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                )
            }
        } else if (currentQueueItem != null && playback != null && nowPlayingControls != null) {
            CoverFlowEmbeddedNowPlaying(
                item = currentQueueItem,
                playback = playback,
                controls = nowPlayingControls,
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
    delta: Int,
    selected: Boolean,
    playing: Boolean,
    backside: CoverFlowBacksideResult?,
    backsideSelectedIndex: Int,
    onBacksideRowClick: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val active = delta == 0
    val target = coverFlowCardTarget(active, selected, playing, delta)
    val coverPainter = rememberIpodCoverPainter(
        urls = listOfNotNull(item.coverUrl),
        coverSize = CoverFlowArt,
        contentScale = ContentScale.Crop,
        filterQuality = FilterQuality.Medium,
    )
    val rot by animateFloatAsState(
        targetValue = target.rotationY,
        animationSpec = tween(
            if (selected) CoverFlowSelectedAnimMs else if (active) CoverFlowActiveAnimMs else CoverFlowInactiveAnimMs,
        ),
        label = "cfRot",
    )
    val cardAlpha by animateFloatAsState(
        targetValue = target.cardAlpha,
        animationSpec = tween(CoverFlowFadeAnimMs),
        label = "cfAlpha",
    )
    val frontAlpha by animateFloatAsState(
        targetValue = target.frontAlpha,
        animationSpec = tween(CoverFlowSelectedAnimMs),
        label = "cfFrontAlpha",
    )
    // Upstream's playing transform replaces the entire active transform, so
    // the translateZ(20px) perspective scale must not survive into Playing.
    val zScale = coverFlowZScale(active, playingActive = active && playing, target.scaleMultiplier)
    val renderedTranslateY = if (active && selected && !playing) {
        // The upstream 25% selected translation is appended to the active
        // translate3d(..., 4px, ...) transform; the pure visual target keeps
        // the appended 32dp term separate so transform-order semantics remain explicit.
        CoverFlowActiveLift + target.translateY
    } else {
        target.translateY
    }
    val lift by animateFloatAsState(
        targetValue = renderedTranslateY.value,
        animationSpec = tween(
            if (selected) CoverFlowSelectedAnimMs else if (active) CoverFlowActiveAnimMs else CoverFlowInactiveAnimMs,
        ),
        label = "cfLift",
    )
    Box(
        modifier.graphicsLayer {
            rotationY = rot
            translationY = lift * density
            scaleX = zScale
            scaleY = zScale
            cameraDistance = coverFlowCameraDistancePx(
                if (size.width > 1f) size.width else CoverFlowArt.toPx(),
            )
            transformOrigin = TransformOrigin(0.5f, 0.5f)
            clip = false
        },
    ) {
        IpodReflectedCover(
            painter = coverPainter,
            coverSize = CoverFlowArt,
            contentDescription = item.title,
            contentScale = ContentScale.Crop,
            reflectionVisible = target.reflectionVisible,
            alpha = coverFlowReflectedCoverAlpha(cardAlpha, frontAlpha),
            showPlaceholder = true,
        )
        AnimatedVisibility(
            visible = selected && !playing,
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
            )
        }
    }
}

@Composable
private fun CoverFlowBackside(
    item: CoverFlowItem,
    result: CoverFlowBacksideResult?,
    selectedIndex: Int,
    onRowClick: (Int) -> Unit,
) {
    val width = coverFlowBacksideWidth(CoverFlowArt)
    val height = coverFlowBacksideHeight(CoverFlowArt)
    val title = (result as? CoverFlowBacksideResult.Ready)?.title ?: item.title
    val subtitle = (result as? CoverFlowBacksideResult.Ready)?.subtitle ?: item.subtitle
    Column(
        Modifier
            .offset(x = 0.dp, y = coverFlowBacksideYOffset(CoverFlowArt))
            // requiredSize is load-bearing: the card enforces exact 128dp
            // constraints on its children, so ordinary .size(256dp, 212.48dp)
            // is coerced back to the 128dp cover box (the geometry defect that
            // compressed the backside onto the cover). requiredSize ignores
            // the incoming maximum constraints, making the 256 x 212.48dp
            // geometry real measured layout.
            //
            // The constraint violation also triggers framework auto-centering:
            // the parent only ever sees the coerced apparent size, and at
            // placement time the real layout is centered on that apparent
            // space — androidx.compose.ui.layout.Placeable.apparentToRealOffset:
            // "the real layout will be centered on the space assigned by the
            // parent, which computed the child's position only seeing its
            // apparent size". The explicit offset above is therefore only the
            // residual the centering does not already supply:
            //
            // x is exactly zero because the horizontal insets are symmetric
            // (±50%): centering alone already produces the upstream 64dp
            // overhang per side. A nonzero x would double-shift, mirrored on
            // screen by the card's rotationY(-180) because this offset node
            // sits inside the card frame. y is +(48.64 - 35.84) / 2 = +6.4dp
            // because centering overhangs a symmetric (212.48 - 128) / 2 =
            // 42.24dp top and bottom, while upstream wants asymmetric 28% top
            // (35.84dp) versus 38% bottom (48.64dp); shifting down by half
            // the difference corrects the asymmetry. rotationY spins about
            // the vertical axis, so neither the card rotation nor the
            // counter-rotation below disturbs vertical offsets, and the zero
            // x offset has no mirror-image sign to worry about.
            //
            // Hit testing the overflow region is sound by Compose hit-test
            // construction (verified against NodeCoordinator/InnerNodeCoordinator):
            // child recursion is pruned only by clipping layers, never by
            // intermediate parent bounds — a miss on the 128dp card falls
            // through speculativeHit into children, where the backside node's
            // own 256dp measured bounds are what isPointerInBounds checks.
            // No ancestor of this node clips: the card graphicsLayer sets
            // clip = false, the AnimatedVisibility enter/exit is fade+scale
            // only, and the carousel clipToBounds merely bounds the viewport,
            // which the inset geometry fits inside. Pointer coordinates are
            // inverse-mapped through both rotateY layers (card -180, backside
            // counter-rotation 180), so row hit targets land where rows render.
            .requiredSize(width, height)
            .graphicsLayer {
                // Counter-rotation is explicit: Compose has no CSS preserve-3d
                // backface model, and backside text must never render mirrored.
                rotationY = 180f
            }
            .border(1.dp, Color(0xFFD3D3D3), RectangleShape)
            .background(Color.White),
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
            Text(
                text = title,
                color = Color.White,
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = subtitle,
                color = Color.White,
                fontSize = 14.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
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

/** Embedded upstream Now Playing composition with artwork hidden but layout preserved. */
@Composable
private fun CoverFlowEmbeddedNowPlaying(
    item: QueueItem,
    playback: PlaybackUiState,
    controls: IpodNowPlayingControlState,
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
            // hideArtwork preserves the upstream 128dp metadata grid slot; the
            // rotated active cover behind this panel remains the visible artwork.
            Spacer(Modifier.size(128.dp))
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                IpodText(
                    text = track.name.ifBlank { "(未命名)" },
                    style = IpodTypography.nowPlayingTitle,
                    color = lcd.text,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(4.dp))
                IpodText(
                    text = track.artistsText,
                    style = IpodTypography.nowPlayingMeta,
                    color = lcd.textSecondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                track.albumName?.takeIf { it.isNotBlank() }?.let { album ->
                    Spacer(Modifier.height(4.dp))
                    IpodText(
                        text = album,
                        style = IpodTypography.nowPlayingMeta,
                        color = lcd.textSecondary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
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
                .padding(horizontal = 12.dp, vertical = 8.dp),
        )
    }
}
