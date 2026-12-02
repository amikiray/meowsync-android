package io.github.aimkiray.meowsync.ui.ipod

import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import io.github.aimkiray.meowsync.ui.components.CoverImage
import io.github.aimkiray.meowsync.ui.components.EmptyState
import io.github.aimkiray.meowsync.ui.pixel.PixelIcons
import kotlin.math.abs
import kotlin.math.roundToInt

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
    BoxWithConstraints(
        modifier
            .fillMaxSize()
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
        contentAlignment = Alignment.Center,
    ) {
        val cover = minOf(maxWidth * 0.42f, maxHeight * 0.62f)
        val density = LocalDensity.current
        val widthPx = with(density) { maxWidth.toPx() }
        val coverPx = with(density) { cover.toPx() }
        val from = (index - 3).coerceAtLeast(0)
        val to = (index + 3).coerceAtMost(items.lastIndex)
        val order = (from..to).sortedByDescending { abs(it - index) }
        for (i in order) {
            val delta = i - index
            val absD = abs(delta).toFloat()
            val x = delta * coverPx * 0.42f
            val tilt = delta.coerceIn(-1, 1) * -28f
            val scale = 1f - 0.18f * absD.coerceAtMost(1f)
            val item = items[i]
            Box(
                Modifier
                    .offset { IntOffset(x.roundToInt(), 0) }
                    .size(cover)
                    .graphicsLayer {
                        rotationY = tilt
                        scaleX = scale
                        scaleY = scale
                        cameraDistance = 8 * density.density
                        transformOrigin = TransformOrigin(0.5f, 0.5f)
                        alpha = (4f - absD).coerceIn(0.35f, 1f)
                    }
                    .clickable(
                        interactionSource = remember(i) { MutableInteractionSource() },
                        indication = null,
                    ) {
                        if (i == index) onOpen(item) else onSelectIndex(i)
                    },
            ) {
                CoverImage(
                    url = item.coverUrl,
                    modifier = Modifier.fillMaxSize(),
                    steps = 0,
                    shape = RectangleShape,
                    contentDescription = item.title,
                )
            }
        }
        // keep widthPx referenced so the compiler does not warn on unused
        @Suppress("UNUSED_EXPRESSION")
        widthPx
    }
}
