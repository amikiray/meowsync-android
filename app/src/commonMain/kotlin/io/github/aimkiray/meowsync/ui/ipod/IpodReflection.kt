package io.github.aimkiray.meowsync.ui.ipod

import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.LocalPlatformContext
import coil3.compose.rememberAsyncImagePainter
import coil3.request.ImageRequest
import coil3.request.crossfade
import io.github.aimkiray.meowsync.ui.components.CoverPlaceholder

internal const val IPOD_REFLECTION_TRANSPARENT_STOP = 0.7f
internal const val IPOD_REFLECTION_MAX_ALPHA = 0.2f

/** Fraction measured downward from the seam at which the flipped mask reaches zero. */
internal const val IPOD_REFLECTION_VISIBLE_SEAM_FRACTION = 0.3f

/**
 * Exact upstream `-webkit-box-reflect` mask stops. These are mask colors, not an
 * LCD-colored overlay: only their alpha participates through `BlendMode.DstIn`.
 */
internal val IpodReflectionMaskStops: List<Pair<Float, Color>> = listOf(
    0f to Color.Transparent,
    IPOD_REFLECTION_TRANSPARENT_STOP to Color.Transparent,
    1f to Color(0xFFF0F0F0).copy(alpha = IPOD_REFLECTION_MAX_ALPHA),
)

/** Alpha of the CSS gradient in the unflipped replica coordinate space. */
internal fun ipodReflectionMaskAlpha(unflippedFraction: Float): Float {
    val fraction = unflippedFraction.coerceIn(0f, 1f)
    if (fraction <= IPOD_REFLECTION_TRANSPARENT_STOP) return 0f
    val fade = (fraction - IPOD_REFLECTION_TRANSPARENT_STOP) /
        (1f - IPOD_REFLECTION_TRANSPARENT_STOP)
    return IPOD_REFLECTION_MAX_ALPHA * fade.coerceIn(0f, 1f)
}

/**
 * Alpha after the whole replica is flipped. [seamDistanceFraction] is measured
 * downward from the artwork/reflection seam as a fraction of replica height.
 */
internal fun ipodReflectionScreenAlpha(seamDistanceFraction: Float): Float {
    val seamDistance = seamDistanceFraction.coerceIn(0f, 1f)
    if (seamDistance >= IPOD_REFLECTION_VISIBLE_SEAM_FRACTION) return 0f
    return IPOD_REFLECTION_MAX_ALPHA *
        (1f - seamDistance / IPOD_REFLECTION_VISIBLE_SEAM_FRACTION)
}

internal data class IpodReflectionLayoutGeometry(
    val reportedWidth: Int,
    val reportedHeight: Int,
    val replicaX: Int,
    val replicaY: Int,
    val replicaWidth: Int,
    val replicaHeight: Int,
)

/**
 * WebKit box reflections do not participate in layout. The measured layout is
 * exactly the source box, while the full-height replica starts at the first
 * pixel below it (`below 0px`).
 */
internal fun ipodReflectionLayoutGeometry(
    sourceWidth: Int,
    sourceHeight: Int,
): IpodReflectionLayoutGeometry = IpodReflectionLayoutGeometry(
    reportedWidth = sourceWidth,
    reportedHeight = sourceHeight,
    replicaX = 0,
    replicaY = sourceHeight,
    replicaWidth = sourceWidth,
    replicaHeight = sourceHeight,
)

/**
 * Alpha-masked vertically flipped replica. The gradient is deliberately drawn
 * in the replica's unflipped coordinate space inside the same graphics layer
 * that applies `scaleY = -1`; after that layer transform, the unflipped bottom
 * maximum of 20% alpha becomes the strongest alpha at the seam. Do not add a
 * second 0.2 multiplier here — the mask already supplies that maximum.
 */
private fun Modifier.ipodReflectionMask(alpha: Float): Modifier =
    graphicsLayer {
        compositingStrategy = CompositingStrategy.Offscreen
        this.alpha = alpha
        scaleY = -1f
        transformOrigin = TransformOrigin(0.5f, 0.5f)
        clip = false
    }.drawWithContent {
        drawContent()
        drawRect(
            brush = Brush.verticalGradient(
                *IpodReflectionMaskStops.toTypedArray(),
                startY = 0f,
                endY = size.height,
            ),
            blendMode = BlendMode.DstIn,
        )
    }

/** Apply opacity only inside a subtree whose measured bounds exactly contain it. */
private fun Modifier.ipodExactBoundsAlpha(alpha: Float): Modifier =
    if (alpha == 1f) {
        this
    } else {
        graphicsLayer {
            this.alpha = alpha
            clip = false
        }
    }

/**
 * Shared iPod artwork plus CSS-style reflection. The painter is supplied by the
 * caller exactly once and the same painter object is drawn by both halves, so
 * Coil loading/error/crossfade state cannot diverge between them.
 *
 * The custom [Layout] reports only the source dimensions. Its replica is an
 * internally built Image/placeholder/border subtree with null content
 * description and no clickable/pointer-input/focusable slot; because the
 * replica is measured full height and placed at `source.height`, it neither
 * changes layout nor intercepts input.
 *
 * [alpha] multiplies the artwork and reflection by the same factor, matching
 * the way CSS opacity on the reflected element would be captured by
 * `-webkit-box-reflect` (Cover Flow uses this for its combined card/front
 * alpha). It is deliberately not applied to this source-sized [Layout]: in
 * Compose, fractional alpha promotes that ancestor to an offscreen layer whose
 * measured bounds omit the deliberately out-of-bounds replica even when
 * `clip = false`. Instead the source and replica each receive the alpha in
 * exact-bounds leaf layers. They are adjacent rather than overlapping, so
 * compositing the halves separately is visually equivalent to group opacity.
 */
@Composable
internal fun IpodReflectedCover(
    painter: Painter,
    coverSize: Dp,
    modifier: Modifier = Modifier,
    contentDescription: String? = null,
    contentScale: ContentScale = ContentScale.Crop,
    reflectionVisible: Boolean = true,
    alpha: Float = 1f,
    showPlaceholder: Boolean = true,
    borderWidth: Dp = 0.dp,
    borderColor: Color = Color.Unspecified,
) {
    Layout(
        modifier = modifier,
        content = {
            Box(Modifier.ipodExactBoundsAlpha(alpha)) {
                IpodCoverVisual(
                    painter = painter,
                    contentDescription = contentDescription,
                    contentScale = contentScale,
                    showPlaceholder = showPlaceholder,
                    borderWidth = borderWidth,
                    borderColor = borderColor,
                )
            }
            if (reflectionVisible) {
                Box(Modifier.ipodReflectionMask(alpha)) {
                    IpodCoverVisual(
                        painter = painter,
                        contentDescription = null,
                        contentScale = contentScale,
                        showPlaceholder = showPlaceholder,
                        borderWidth = borderWidth,
                        borderColor = borderColor,
                    )
                }
            }
        },
    ) { measurables, constraints ->
        val coverPx = coverSize.roundToPx().coerceAtLeast(1)
        val width = coverPx.coerceIn(constraints.minWidth, constraints.maxWidth)
        val height = coverPx.coerceIn(constraints.minHeight, constraints.maxHeight)
        val geometry = ipodReflectionLayoutGeometry(width, height)
        val childConstraints = Constraints.fixed(geometry.replicaWidth, geometry.replicaHeight)
        val source = measurables[0].measure(childConstraints)
        val replica = measurables.getOrNull(1)?.measure(childConstraints)
        layout(geometry.reportedWidth, geometry.reportedHeight) {
            source.place(0, 0)
            replica?.place(geometry.replicaX, geometry.replicaY)
        }
    }
}

@Composable
private fun IpodCoverVisual(
    painter: Painter,
    contentDescription: String?,
    contentScale: ContentScale,
    showPlaceholder: Boolean,
    borderWidth: Dp,
    borderColor: Color,
) {
    Box(Modifier.fillMaxSize()) {
        if (showPlaceholder) {
            CoverPlaceholder(Modifier.fillMaxSize())
        }
        Image(
            painter = painter,
            contentDescription = contentDescription,
            modifier = Modifier.fillMaxSize(),
            contentScale = contentScale,
        )
        if (borderWidth > 0.dp) {
            Spacer(Modifier.fillMaxSize().border(borderWidth, borderColor))
        }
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
