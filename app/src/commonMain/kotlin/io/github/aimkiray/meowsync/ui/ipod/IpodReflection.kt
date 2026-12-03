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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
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
 *   square cover edge, directly below the cover with zero gap, and is part of
 *   the measured layout (in-bounds), so alpha compositing never clips it;
 * - the strip content is a vertically flipped copy of the same artwork visual,
 *   mirror-aligned so the cover's bottom edge sits at the strip's top edge —
 *   the visible region is the mirror of the cover's bottom 25%;
 * - instead of a DstIn alpha mask, a vertical gradient overlay is painted ON TOP
 *   of the flipped copy: [IpodReflectionOverlayTop] at the seam fading to
 *   [IpodReflectionOverlayBottom] at the strip bottom. The iPod LCD is always
 *   light-themed, so no dark variant is needed;
 * - artwork fit is `ContentScale.Inside` aligned `BottomCenter` — the exact
 *   Compose equivalent of upstream `BoxFit.scaleDown`/`bottomCenter`: non-square
 *   art is contained, never cropped, never upscaled, and the flipped copy uses
 *   identical fit/alignment so the mirror matches;
 * - covers carry no border (upstream border widths are all 0);
 * - the strip fades in over [IPOD_REFLECTION_FADE_MS] with Flutter's easeIn
 *   cubic when the composable first enters composition.
 */
internal const val IPOD_REFLECTION_HEIGHT_FRACTION = 0.25f
internal const val IPOD_REFLECTION_FADE_MS = 300
internal val IpodReflectionOverlayTop = Color(0x66FFFFFF)
internal val IpodReflectionOverlayBottom = Color(0xFFFFFFFF)

/** Flutter `Curves.easeIn` = Cubic(0.42, 0.0, 1.0, 1.0). */
internal val IpodReflectionEaseIn = CubicBezierEasing(0.42f, 0f, 1f, 1f)

internal fun ipodReflectionHeight(coverSize: Dp): Dp = coverSize * IPOD_REFLECTION_HEIGHT_FRACTION

/** Cover edge plus the in-bounds reflection strip: `size * 1.25`. */
internal fun ipodReflectedAssemblyHeight(coverSize: Dp): Dp =
    coverSize + ipodReflectionHeight(coverSize)

/**
 * Shared iPod artwork plus Classipod strip reflection. The painter is supplied
 * by the caller exactly once and the same painter object is drawn by both
 * halves, so Coil loading/error/crossfade state cannot diverge between them.
 *
 * The measured layout is [coverSize] wide and `coverSize * 1.25` tall: the
 * reflection strip is in-bounds, directly below the cover with zero gap. When
 * [reflectionVisible] is false the strip still occupies its height (layout
 * stays stable across Cover Flow modes) but renders nothing.
 */
@Composable
internal fun IpodReflectedCover(
    painter: Painter,
    coverSize: Dp,
    modifier: Modifier = Modifier,
    contentDescription: String? = null,
    reflectionVisible: Boolean = true,
    showPlaceholder: Boolean = true,
) {
    val reflectionHeight = ipodReflectionHeight(coverSize)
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
            .width(coverSize)
            .height(ipodReflectedAssemblyHeight(coverSize)),
    ) {
        Box(Modifier.size(coverSize)) {
            IpodCoverVisual(
                painter = painter,
                contentDescription = contentDescription,
                showPlaceholder = showPlaceholder,
            )
        }
        Box(
            Modifier
                .size(coverSize, reflectionHeight)
                .clipToBounds(),
        ) {
            if (reflectionVisible) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            alpha = reflectionAlpha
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
                    // the copy at exactly the cover square, reports a
                    // strip-conforming size so no constraint is ever violated,
                    // and pins the copy top edge to the seam with explicit
                    // placement — correct by construction.
                    Box(
                        Modifier
                            .layout { measurable, constraints ->
                                val coverEdgePx = constraints.maxWidth
                                val placeable = measurable.measure(
                                    Constraints.fixed(coverEdgePx, coverEdgePx),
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
                        )
                    }
                    Box(
                        Modifier
                            .fillMaxSize()
                            .background(
                                Brush.verticalGradient(
                                    listOf(IpodReflectionOverlayTop, IpodReflectionOverlayBottom),
                                ),
                            ),
                    )
                }
            }
        }
    }
}

@Composable
private fun IpodCoverVisual(
    painter: Painter,
    contentDescription: String?,
    showPlaceholder: Boolean,
) {
    Box(Modifier.fillMaxSize()) {
        if (showPlaceholder) {
            CoverPlaceholder(Modifier.fillMaxSize())
        }
        Image(
            painter = painter,
            contentDescription = contentDescription,
            modifier = Modifier.fillMaxSize(),
            // Upstream fit is BoxFit.scaleDown + bottomCenter: art is scaled
            // down to fit inside but never scaled UP — small artwork stays at
            // intrinsic size, letterboxed against the bottom edge. Compose
            // ContentScale.Inside is the exact equivalent (Fit would upscale).
            alignment = Alignment.BottomCenter,
            contentScale = ContentScale.Inside,
        )
    }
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
