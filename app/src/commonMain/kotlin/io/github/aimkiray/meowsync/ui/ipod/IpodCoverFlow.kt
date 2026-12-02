package io.github.aimkiray.meowsync.ui.ipod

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
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.aimkiray.meowsync.ui.components.CoverImage
import io.github.aimkiray.meowsync.ui.components.EmptyState
import io.github.aimkiray.meowsync.ui.pixel.PixelIcons
import kotlin.math.abs
import kotlin.math.roundToInt

private val CoverFlowArt = 128.dp
private val CoverFlowPerspective = 500.dp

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
    Column(modifier.fillMaxSize()) {
        BoxWithConstraints(
            Modifier
                .weight(1f)
                .fillMaxWidth()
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
            val widthPx = with(density) { maxWidth.toPx() }
            val heightPx = with(density) { maxHeight.toPx() }
            val coverPx = with(density) { CoverFlowArt.toPx() }
            val reflectPx = coverPx * 0.42f
            val midX = widthPx / 2f
            val step = with(density) { 48.dp.toPx() }
            val nudge = with(density) { 46.dp.toPx() }
            val perspective = with(density) { CoverFlowPerspective.toPx() }
            val top = ((heightPx - coverPx - reflectPx) / 2f).coerceAtLeast(0f)
            val from = (index - 6).coerceAtLeast(0)
            val to = (index + 6).coerceAtMost(items.lastIndex)
            val order = (from..to).sortedByDescending { abs(it - index) }
            for (i in order) {
                val delta = i - index
                val left = if (delta == 0) {
                    midX - coverPx / 2f
                } else {
                    val base = midX - nudge + delta * step
                    val extra = if (delta < 0) -step else step * 0.5f
                    base + extra
                }
                val item = items[i]
                key(item.playlistId) {
                CoverFlowCard(
                    item = item,
                    delta = delta,
                    perspective = perspective,
                    modifier = Modifier
                        .offset { IntOffset(left.roundToInt(), top.roundToInt()) }
                        .size(CoverFlowArt, CoverFlowArt + CoverFlowArt * 0.42f)
                        .clickable(
                            interactionSource = remember(i) { MutableInteractionSource() },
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
                .fillMaxWidth()
                .padding(bottom = 16.dp, top = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = current.title,
                modifier = Modifier.padding(horizontal = 16.dp),
                color = lcd.text,
                fontFamily = FontFamily.SansSerif,
                fontWeight = FontWeight.Bold,
                fontSize = 16.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
            )
            Text(
                text = current.subtitle,
                modifier = Modifier.padding(horizontal = 16.dp),
                color = lcd.textSecondary,
                fontFamily = FontFamily.SansSerif,
                fontWeight = FontWeight.Normal,
                fontSize = 12.sp,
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
    perspective: Float,
    modifier: Modifier = Modifier,
) {
    val lcd = LocalIpodColors.current
    val active = delta == 0
    Box(
        modifier.graphicsLayer {
            rotationY = when {
                active -> 0f
                delta < 0 -> 70f
                else -> -70f
            }
            val z = if (active) 20f else -65f
            val depth = (perspective / (perspective - z)).coerceIn(0.4f, 1.8f)
            val base = if (active) 1f else 1.1f
            scaleX = base * depth
            scaleY = base * depth
            translationY = if (active) 4.dp.toPx() else 0f
            cameraDistance = perspective
            transformOrigin = TransformOrigin(0.5f, 0.5f)
        },
    ) {
        Column {
            CoverImage(
                url = item.coverUrl,
                modifier = Modifier.size(CoverFlowArt),
                steps = 0,
                shape = RectangleShape,
                contentDescription = item.title,
            )
            Box(
                Modifier
                    .width(CoverFlowArt)
                    .height(CoverFlowArt * 0.42f)
                    .clipToBounds(),
            ) {
                CoverImage(
                    url = item.coverUrl,
                    modifier = Modifier
                        .size(CoverFlowArt)
                        .align(Alignment.TopCenter)
                        .graphicsLayer {
                            scaleY = -1f
                            transformOrigin = TransformOrigin(0.5f, 0f)
                        },
                    steps = 0,
                    shape = RectangleShape,
                    contentDescription = null,
                )
                Box(
                    Modifier
                        .fillMaxSize()
                        .background(
                            Brush.verticalGradient(
                                0f to Color.Transparent,
                                0.7f to Color.Transparent,
                                1f to lcd.background.copy(alpha = 0.92f),
                            ),
                        ),
                )
            }
        }
    }
}
