package io.github.aimkiray.meowsync.ui.ipod

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImagePainter
import coil3.compose.LocalPlatformContext
import coil3.compose.rememberAsyncImagePainter
import coil3.request.ImageRequest
import coil3.request.crossfade
import io.github.aimkiray.meowsync.ui.components.CoverPlaceholder

/**
 * Classipod `album_reflective_art.dart` reflection spec. This module deliberately
 * abandons the earlier tannerv `-webkit-box-reflect` full-height masked replica;
 * the strip below is the upstream Flutter composition:
 *
 * - reflection strip height is exactly [IPOD_REFLECTION_HEIGHT_FRACTION] of the
 *   painted cover height (square for Cover Flow; Now Playing may pass a
 *   contained non-square), directly below the cover with zero gap, and is part
 *   of the measured layout (in-bounds), so alpha compositing never clips it;
 * - the strip content is a vertically flipped copy of the same artwork visual,
 *   mirror-aligned so the cover's bottom edge sits at the strip's top edge —
 *   the visible region is the mirror of the cover's bottom 25%;
 * - instead of a DstIn alpha mask, a vertical gradient overlay is painted ON TOP
 *   of the flipped copy via [ipodReflectionOverlayColors]: the active LCD
 *   background at [IPOD_REFLECTION_OVERLAY_TOP_ALPHA] (40%) at the seam fading
 *   to fully opaque LCD background at the strip bottom (Light LCD `#66FFFFFF`
 *   to `#FFFFFFFF`; Dark LCD `#66121418` to `#FF121418`);
 * - artwork fit is `ContentScale.Fit` aligned `BottomCenter`: non-square art
 *   is contained without cropping or stretching, small thumbnails scale up
 *   cleanly with `FilterQuality.Medium`, and the flipped copy uses identical
 *   fit/alignment so the mirror matches; the placeholder is hidden once the
 *   image has loaded so non-square covers never bleed gray backdrop/icons;
 * - covers carry an optional 1 dp physical sleeve border painted tightly around
 *   the fitted artwork rect when [showArtworkBorder] is enabled;
 * - the strip fades in over [IPOD_REFLECTION_FADE_MS] with Flutter's easeIn
 *   cubic when the composable first enters composition.
 */
internal const val IPOD_REFLECTION_HEIGHT_FRACTION = 0.25f
internal const val IPOD_REFLECTION_FADE_MS = 300
internal const val IPOD_REFLECTION_OVERLAY_TOP_ALPHA = 0.4f
internal val IpodReflectionOverlayTop = Color(0x66FFFFFF)
internal val IpodReflectionOverlayBottom = Color(0xFFFFFFFF)

internal fun ipodReflectionOverlayColors(background: Color): List<Color> = listOf(
    background.copy(alpha = IPOD_REFLECTION_OVERLAY_TOP_ALPHA),
    background.copy(alpha = 1f),
)

/** Flutter `Curves.easeIn` = Cubic(0.42, 0.0, 1.0, 1.0). */
internal val IpodReflectionEaseIn = CubicBezierEasing(0.42f, 0f, 1f, 1f)

internal fun ipodReflectionHeight(coverSize: Dp): Dp = coverSize * IPOD_REFLECTION_HEIGHT_FRACTION

/** Cover edge plus the in-bounds reflection strip: `size * 1.25`. */
internal fun ipodReflectedAssemblyHeight(coverSize: Dp): Dp =
    coverSize + ipodReflectionHeight(coverSize)

/**
 * Contain [srcWidth]×[srcHeight] in a [maxEdge] box without cropping or
 * stretching. Extreme banners clamp to `[1/3, 3]` so the painted surface never
 * collapses to a sliver. Invalid source falls back to a square; a non-positive
 * max edge yields a zero slot.
 *
 * Landscape (`aspect ≥ 1`) uses the full width; portrait uses the full height.
 * Cover Flow keeps passing a square source (or equal edges) and is unchanged.
 */
internal fun ipodFitCoverInMax(maxEdge: Dp, srcWidth: Float, srcHeight: Float): Pair<Dp, Dp> {
    val edge = maxEdge.coerceAtLeast(0.dp)
    if (edge == 0.dp) return 0.dp to 0.dp
    if (!srcWidth.isFinite() || !srcHeight.isFinite() || srcWidth <= 0f || srcHeight <= 0f) {
        return edge to edge
    }
    val rawAspect = srcWidth / srcHeight
    if (!rawAspect.isFinite() || rawAspect <= 0f) return edge to edge
    val aspect = rawAspect.coerceIn(1f / 3f, 3f)
    return if (aspect >= 1f) {
        edge to edge / aspect
    } else {
        edge * aspect to edge
    }
}

/**
 * Exact painted rect for the 1 dp artwork sleeve border under `ContentScale.Fit`
 * + `Alignment.BottomCenter`. Non-square covers in a square slot (Cover Flow
 * Browse) hug the decoded image bounds instead of leaving a hollow wireframe;
 * unloaded images fall back to the full box only when [showPlaceholder] draws.
 */
internal fun ipodArtworkBorderRect(
    boxWidth: Float,
    boxHeight: Float,
    srcWidth: Float,
    srcHeight: Float,
    imageLoaded: Boolean,
    showPlaceholder: Boolean,
): Rect? {
    if (boxWidth <= 0f || boxHeight <= 0f) return null
    if (!imageLoaded) {
        return if (showPlaceholder) Rect(0f, 0f, boxWidth, boxHeight) else null
    }
    if (!srcWidth.isFinite() || !srcHeight.isFinite() || srcWidth <= 0f || srcHeight <= 0f) {
        return Rect(0f, 0f, boxWidth, boxHeight)
    }
    val scale = minOf(boxWidth / srcWidth, boxHeight / srcHeight)
    val paintedW = (srcWidth * scale).coerceAtMost(boxWidth)
    val paintedH = (srcHeight * scale).coerceAtMost(boxHeight)
    val left = (boxWidth - paintedW) / 2f
    val top = boxHeight - paintedH
    return Rect(left, top, left + paintedW, top + paintedH)
}

/**
 * Shared iPod artwork plus Classipod strip reflection. The painter is supplied
 * by the caller exactly once and the same painter object is drawn by both
 * halves, so Coil loading/error/crossfade state cannot diverge between them.
 *
 * The measured layout is [coverSize] wide and [coverHeight] * 1.25 tall: the
 * reflection strip is in-bounds, directly below the cover with zero gap. When
 * [reflectionVisible] is false the strip still occupies its height (layout
 * stays stable across Cover Flow modes) but renders nothing. [coverHeight]
 * defaults to [coverSize] so Cover Flow call sites stay square.
 */
@Composable
internal fun IpodReflectedCover(
    painter: Painter,
    coverSize: Dp,
    modifier: Modifier = Modifier,
    contentDescription: String? = null,
    reflectionVisible: Boolean = true,
    reflectionAlphaMultiplier: Float = 1f,
    showPlaceholder: Boolean = true,
    showArtworkBorder: Boolean = false,
    coverHeight: Dp = coverSize,
    reflectionBackground: Color = LocalIpodColors.current.background,
) {
    val coverWidth = coverSize
    val reflectionHeight = ipodReflectionHeight(coverHeight)
    val coverWidthPx = with(LocalDensity.current) { coverWidth.roundToPx() }
    val coverHeightPx = with(LocalDensity.current) { coverHeight.roundToPx() }
    val lcdBackground = reflectionBackground
    val artworkBorderColor = if (lcdBackground.luminance() < 0.5f) {
        Color(0xFF2C3038)
    } else {
        Color(0xFFE5E5E5)
    }
    val painterState = if (painter is AsyncImagePainter) {
        painter.state.collectAsState().value
    } else {
        null
    }
    val imageLoaded = if (painter is AsyncImagePainter) {
        painterState is AsyncImagePainter.State.Success
    } else {
        true
    }
    val (srcW, srcH) = if (showArtworkBorder) {
        ipodCoverSourcePx(painter, painterState)
    } else {
        1f to 1f
    }
    // Upstream AlbumReflectiveArt runs a 300ms easeIn FadeTransition once when
    // the widget is created; keyed composition in the carousel restarts it per
    // cover exactly the way keyed Flutter widgets recreate the state.
    var fadeIn by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { fadeIn = true }
    val reflectionAlpha by animateFloatAsState(
        targetValue = if (fadeIn) 1f else 0f,
        animationSpec = tween(IPOD_REFLECTION_FADE_MS, easing = IpodReflectionEaseIn),
        label = "ipodReflectionFadeIn",
    )
    Column(
        modifier
            .width(coverWidth)
            .height(ipodReflectedAssemblyHeight(coverHeight)),
    ) {
        Box(
            Modifier
                .size(coverWidth, coverHeight)
                .then(
                    if (showArtworkBorder) {
                        Modifier.drawWithContent {
                            drawContent()
                            val rect = ipodArtworkBorderRect(
                                boxWidth = size.width,
                                boxHeight = size.height,
                                srcWidth = srcW,
                                srcHeight = srcH,
                                imageLoaded = imageLoaded,
                                showPlaceholder = showPlaceholder,
                            )
                            if (rect != null) {
                                val strokePx = 1.dp.toPx()
                                val half = strokePx / 2f
                                val insetW = (rect.width - strokePx).coerceAtLeast(0f)
                                val insetH = (rect.height - strokePx).coerceAtLeast(0f)
                                if (insetW > 0f && insetH > 0f) {
                                    drawRect(
                                        color = artworkBorderColor,
                                        topLeft = Offset(rect.left + half, rect.top + half),
                                        size = Size(insetW, insetH),
                                        style = Stroke(width = strokePx),
                                    )
                                }
                            }
                        }
                    } else {
                        Modifier
                    },
                ),
        ) {
            IpodCoverVisual(
                painter = painter,
                contentDescription = contentDescription,
                showPlaceholder = showPlaceholder,
                imageLoaded = imageLoaded,
            )
        }
        Box(
            Modifier
                .size(coverWidth, reflectionHeight)
                .clipToBounds(),
        ) {
            if (reflectionVisible && reflectionAlphaMultiplier > 0.001f) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            alpha = reflectionAlpha * reflectionAlphaMultiplier.coerceIn(0f, 1f)
                            clip = false
                        },
                ) {
                    // Mirror alignment: the copy is a full cover-sized visual
                    // whose top edge is pinned to the strip top, flipped
                    // vertically about its own center, so the cover's bottom
                    // edge content lands exactly at the seam. The visible strip
                    // is the mirror of the cover's bottom 25%.
                    //
                    // The measurement/placement MUST NOT rely on how the
                    // framework aligns constraint-violating children: the copy
                    // is strip-width x cover-height, taller than the strip, and
                    // requiredSize+align(TopCenter) empirically centers such an
                    // oversized child vertically instead of pinning its top —
                    // device-verified on 520dpi hardware, where the copy sat
                    // (coverHeight-stripHeight)/2 above its intended position
                    // and the strip mirrored the artwork's upper middle rather
                    // than its bottom edge. This custom layout instead measures
                    // the copy at exactly the painted cover, reports a
                    // strip-conforming size so no constraint is ever violated,
                    // and pins the copy top edge to the seam with explicit
                    // placement — correct by construction.
                    Box(
                        Modifier
                            .layout { measurable, constraints ->
                                val placeable = measurable.measure(
                                    Constraints.fixed(
                                        coverWidthPx.coerceAtLeast(0),
                                        coverHeightPx.coerceAtLeast(0),
                                    ),
                                )
                                layout(constraints.maxWidth, constraints.maxHeight) {
                                    placeable.place(0, 0)
                                }
                            }
                            .graphicsLayer {
                                scaleY = -1f
                                transformOrigin = TransformOrigin(0.5f, 0.5f)
                                clip = false
                            },
                    ) {
                        IpodCoverVisual(
                            painter = painter,
                            contentDescription = null,
                            showPlaceholder = showPlaceholder,
                            imageLoaded = imageLoaded,
                        )
                    }
                    Box(
                        Modifier
                            .fillMaxSize()
                            .background(
                                Brush.verticalGradient(
                                    ipodReflectionOverlayColors(lcdBackground),
                                ),
                            ),
                    )
                }
            }
        }
    }
}

/**
 * Whether [IpodCoverVisual] should draw the underlying placeholder backdrop.
 * Once the image has loaded, hiding the placeholder prevents its square gray
 * background and icon from bleeding behind non-square covers.
 */
internal fun ipodCoverShouldDrawPlaceholder(
    showPlaceholder: Boolean,
    imageLoaded: Boolean,
): Boolean = showPlaceholder && !imageLoaded

@Composable
private fun IpodCoverVisual(
    painter: Painter,
    contentDescription: String?,
    showPlaceholder: Boolean,
    imageLoaded: Boolean,
) {
    Box(Modifier.fillMaxSize()) {
        if (ipodCoverShouldDrawPlaceholder(showPlaceholder, imageLoaded)) {
            CoverPlaceholder(Modifier.fillMaxSize())
        }
        Image(
            painter = painter,
            contentDescription = contentDescription,
            modifier = Modifier.fillMaxSize(),
            // ContentScale.Fit + BottomCenter keeps non-square art contained
            // flush against the bottom reflection seam while allowing small
            // covers (e.g. 320x180 / 300x300) to upscale smoothly on high-DPI
            // phones with FilterQuality.Medium.
            alignment = Alignment.BottomCenter,
            contentScale = ContentScale.Fit,
        )
    }
}

private fun ipodCoverSourcePx(
    painter: Painter,
    painterState: AsyncImagePainter.State?,
): Pair<Float, Float> {
    val image = (painterState as? AsyncImagePainter.State.Success)?.result?.image
    if (image != null && image.width > 0 && image.height > 0) {
        return image.width.toFloat() to image.height.toFloat()
    }
    val intrinsic = painter.intrinsicSize
    val iw = intrinsic.width
    val ih = intrinsic.height
    if (iw.isFinite() && ih.isFinite() && iw > 0f && ih > 0f) {
        return iw to ih
    }
    return 1f to 1f
}

/** Decoded pixel size for aspect-fitted iPod covers: Coil Success image, else intrinsic, else 1×1. */
@Composable
internal fun rememberIpodCoverSourcePx(painter: Painter): Pair<Float, Float> {
    val state = if (painter is AsyncImagePainter) painter.state.collectAsState().value else null
    return ipodCoverSourcePx(painter, state)
}

/**
 * Whether a Coil error belongs to the candidate URL that currently owns the
 * fallback cursor. Errors from superseded requests must not advance the chain.
 */
internal fun ipodCoverCandidateErrorMatches(
    failedRequestData: Any?,
    candidateUrl: String?,
): Boolean = failedRequestData == candidateUrl

/**
 * iPod-scoped shared cover loader. Unlike `rememberAsyncImagePainter` with an
 * unsized request, the request carries explicit pixel dimensions derived from
 * the fixed cover size, so Coil does not fall back to original-size decoding;
 * this is the painter equivalent of `AsyncImage`'s constraint sizing for these
 * fixed LCD artwork boxes. Crossfade and candidate-chain fallback mirror
 * [io.github.aimkiray.meowsync.ui.components.CoverImage].
 */
@Composable
internal fun rememberIpodCoverPainter(
    urls: List<String>,
    coverSize: Dp,
    contentScale: ContentScale = ContentScale.Crop,
    filterQuality: FilterQuality = FilterQuality.Low,
    fallbackPainter: Painter? = null,
): Painter {
    val context = LocalPlatformContext.current
    val density = LocalDensity.current
    val requestWidthPx = with(density) { coverSize.roundToPx() }.coerceAtLeast(1)
    val candidates = remember(urls) { urls.filter { it.isNotBlank() } }
    var candidateIndex by remember(candidates) { mutableIntStateOf(0) }
    var exhausted by remember(candidates) { mutableStateOf(candidates.isEmpty()) }
    val url = candidates.getOrNull(candidateIndex)
    val model = remember(context, url, requestWidthPx) {
        ImageRequest.Builder(context)
            .data(url)
            .size(requestWidthPx, requestWidthPx)
            .crossfade(true)
            .build()
    }
    val asyncPainter = rememberAsyncImagePainter(
        model = model,
        onError = { state ->
            if (ipodCoverCandidateErrorMatches(state.result.request.data, url)) {
                if (candidateIndex < candidates.lastIndex) {
                    candidateIndex++
                } else {
                    exhausted = true
                }
            }
        },
        contentScale = contentScale,
        filterQuality = filterQuality,
    )
    return if (exhausted && fallbackPainter != null) fallbackPainter else asyncPainter
}
