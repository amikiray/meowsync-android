package io.github.aimkiray.meowsync.ui.ipod

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import io.github.aimkiray.meowsync.ui.components.CoverImage
import io.github.aimkiray.meowsync.ui.components.EmptyState
import io.github.aimkiray.meowsync.ui.pixel.PixelIcons
import kotlin.math.abs

internal val CoverFlowArt = 128.dp
internal val CoverFlowReflect = CoverFlowArt
internal val CoverFlowGap = 48.dp
internal val CoverFlowPadTop = 20.dp
internal const val CoverFlowInactiveAngle = 70f
internal const val CoverFlowVisible = 14
internal const val CoverFlowInactiveAnimMs = 250
internal const val CoverFlowActiveAnimMs = 300
internal const val CoverFlowSelectedAnimMs = 500
internal const val CoverFlowFadeAnimMs = 350

/**
 * RenderNode (API 29+) takes [androidx.compose.ui.graphics.GraphicsLayerScope.cameraDistance]
 * in **pixels**. It must exceed `artPx * sin(angle)` so the far edge stays in
 * front of the camera. `N * density` (~26–52 px, Now Playing's 35° recipe)
 * puts a 65° hinge behind the camera and crushes covers into strips.
 * 1.25× the cover's pixel width matches tannerv `perspective: 500px` on 8em.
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

/**
 * Upstream Cover Flow x transforms are logical CSS-px values. Compose models them
 * as dp end-to-end and converts only the final layout offset to physical pixels.
 */
internal val CoverFlowInactiveMidX = 46.dp
internal val CoverFlowInactiveLeftX = (-48).dp
internal val CoverFlowInactiveRightX = 24.dp
internal val CoverFlowActiveXInset = 60.dp

/** Exact upstream inactive x transform formula (zero offset is handled by the active transform). */
internal fun coverFlowOffsetX(offset: Int, midpoint: Dp): Dp {
    if (offset == 0) return 0.dp
    val valBeforeSide = midpoint - CoverFlowInactiveMidX + CoverFlowGap * offset.toFloat()
    return valBeforeSide + if (offset < 0) CoverFlowInactiveLeftX else CoverFlowInactiveRightX
}

/** Active upstream transform is translate3d(midpoint.x - 60px, 4px, 20px). */
internal fun coverFlowActiveX(midpoint: Dp): Dp = midpoint - CoverFlowActiveXInset

/**
 * Final logical-to-physical placement conversion for one cover. [viewportWidth]
 * is dp, every upstream x term remains dp, and conversion happens exactly once here.
 */
internal fun coverFlowLeftXPx(offset: Int, viewportWidth: Dp, density: Density): Int {
    val midpoint = viewportWidth / 2
    val left = if (offset == 0) coverFlowActiveX(midpoint) else coverFlowOffsetX(offset, midpoint)
    return with(density) { left.roundToPx() }
}

@Composable
fun IpodCoverFlow(
    items: List<CoverFlowItem>,
    selectedIndex: Int,
    onSelectIndex: (Int) -> Unit,
    onOpen: (CoverFlowItem) -> Unit,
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
    val lcd = LocalIpodColors.current
    val current = items[index]
    Box(modifier.fillMaxSize()) {
        BoxWithConstraints(
            Modifier
                .fillMaxSize()
                .zIndex(1f)
                .clipToBounds()
                .semantics { contentDescription = IpodMenuTree.COVER_FLOW_A11Y }
                .pointerInput(items.size) {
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
            for (i in order) {
                val delta = i - index
                val leftPx = coverFlowLeftXPx(delta, maxWidth, density)
                val item = items[i]
                key(item.playlistId) {
                    CoverFlowCard(
                        item = item,
                        delta = delta,
                        modifier = Modifier
                            .zIndex((CoverFlowVisible - abs(delta)).toFloat())
                            // Final dp → px conversion happened in coverFlowLeftXPx,
                            // after every upstream logical-unit transform term.
                            .offset { IntOffset(leftPx, top) }
                            .size(CoverFlowArt)
                            .clickable(
                                interactionSource = remember(item.playlistId) {
                                    MutableInteractionSource()
                                },
                                indication = null,
                            ) {
                                if (i == index) onOpen(item) else onSelectIndex(i)
                            },
                    )
                }
            }
        }
        Column(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .zIndex(2f)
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
    }
}

@Composable
private fun CoverFlowCard(
    item: CoverFlowItem,
    delta: Int,
    modifier: Modifier = Modifier,
) {
    val lcd = LocalIpodColors.current
    val active = delta == 0
    val rot by animateFloatAsState(
        targetValue = when {
            active -> 0f
            delta < 0 -> CoverFlowInactiveAngle
            else -> -CoverFlowInactiveAngle
        },
        animationSpec = tween(if (active) CoverFlowActiveAnimMs else CoverFlowInactiveAnimMs),
        label = "cfRot",
    )
    val lift by animateFloatAsState(
        targetValue = if (active) 4.dp.value else 0f,
        animationSpec = tween(if (active) CoverFlowActiveAnimMs else CoverFlowInactiveAnimMs),
        label = "cfLift",
    )
    val zScale = if (active) {
        coverFlowPerspectiveScale(CoverFlowTranslateZActive)
    } else {
        CoverFlowInactiveScaleBase * coverFlowPerspectiveScale(CoverFlowTranslateZInactive)
    }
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
        CoverImage(
            url = item.coverUrl,
            modifier = Modifier.size(CoverFlowArt),
            steps = 0,
            shape = RectangleShape,
            showBorder = false,
            contentDescription = item.title,
        )
        // Full-height -webkit-box-reflect analogue: outside layout, transparent
        // through 70%, and only rgba(240,240,240,0.2) at the far edge.
        Box(
            Modifier
                .align(Alignment.TopStart)
                .graphicsLayer { translationY = CoverFlowArt.toPx() }
                .width(CoverFlowArt)
                .height(CoverFlowReflect)
                .clipToBounds(),
        ) {
            CoverImage(
                url = item.coverUrl,
                modifier = Modifier
                    .size(CoverFlowArt)
                    .align(Alignment.TopCenter)
                    .graphicsLayer {
                        scaleY = -1f
                        alpha = 0.2f
                        transformOrigin = TransformOrigin(0.5f, 0.5f)
                    },
                steps = 0,
                shape = RectangleShape,
                showBorder = false,
                contentDescription = null,
            )
            Box(
                Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            0f to lcd.background,
                            0.7f to lcd.background,
                            1f to lcd.background.copy(alpha = 0.8f),
                        ),
                    ),
            )
        }
    }
}
