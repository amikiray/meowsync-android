package io.github.aimkiray.meowsync.feature.player

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

private const val AUTO_SCROLL_ZONE_DP = 56
private const val AUTO_SCROLL_MAX_PX = 18f

/**
 * 长按拖动状态机：等行高简化位移模型——`offsetY / rowHeight` 即跨行数。
 * `startIndex` 记拖起时刻的 items 下标；`pointerY` 跟踪手指在视口内的实时 Y，
 * 供被拖行滚动出视口后自动滚动继续工作。
 */
internal class QueueDragState(val rowHeightPx: Float) {
    var draggingQueueId by mutableStateOf<Long?>(null); private set
    var startIndex by mutableIntStateOf(-1); private set
    var offsetY by mutableFloatStateOf(0f); private set
    var pointerY by mutableFloatStateOf(Float.NaN); private set

    val isDragging: Boolean get() = draggingQueueId != null

    fun begin(queueId: Long, index: Int, startPointerY: Float = Float.NaN) {
        draggingQueueId = queueId
        startIndex = index
        offsetY = 0f
        pointerY = startPointerY
    }

    fun dragBy(dy: Float, movePointer: Boolean = true) {
        offsetY += dy
        if (movePointer && !pointerY.isNaN()) {
            pointerY += dy
        }
    }

    /** 预览落点（拖动中邻行位移的依据）；未在拖 → -1 */
    fun previewTarget(minIndex: Int, maxIndex: Int): Int =
        if (startIndex < 0 || maxIndex < minIndex) {
            -1
        } else {
            dragTargetIndex(startIndex, offsetY, rowHeightPx, minIndex, maxIndex)
        }

    /**
     * 松手结算：`from` 按 queueId 实时解析（拖动间隙自动连播/外部编辑可能
     * 让捕获下标漂移），`to` = from + 整行位移后夹取合法域。
     */
    fun finish(resolveIndex: (Long) -> Int, minIndex: Int, maxIndex: Int): Pair<Int, Int>? {
        val id = draggingQueueId
        val from = id?.let(resolveIndex) ?: -1
        val shift = (offsetY / rowHeightPx).roundToInt()
        reset()
        if (from < minIndex || maxIndex < minIndex) return null
        val to = (from + shift).coerceIn(minIndex, maxIndex)
        return if (from != to) from to to else null
    }

    fun reset() {
        draggingQueueId = null
        startIndex = -1
        offsetY = 0f
        pointerY = Float.NaN
    }
}

/** 落点下标纯函数：`shift = round(offsetY/rowHeight)`，`[minIndex, maxIndex]` 夹取。 */
internal fun dragTargetIndex(
    startIndex: Int,
    offsetYPx: Float,
    rowHeightPx: Float,
    minIndex: Int,
    maxIndex: Int,
): Int = (startIndex + (offsetYPx / rowHeightPx).roundToInt()).coerceIn(minIndex, maxIndex)

/** 邻行位移预览：from→to 之间的行整体反向让位一行高 */
internal fun neighborDisplacement(index: Int, from: Int, to: Int, rowHeightPx: Float): Float = when {
    from < 0 || to < 0 || index == from -> 0f
    to > from && index in (from + 1)..to -> -rowHeightPx
    to < from && index in to until from -> rowHeightPx
    else -> 0f
}

@Composable
internal fun AutoScrollOnDrag(listState: LazyListState, dragState: QueueDragState) {
    val zonePx = with(LocalDensity.current) {
        AUTO_SCROLL_ZONE_DP.dp.toPx()
    }
    LaunchedEffect(dragState.draggingQueueId) {
        if (dragState.draggingQueueId == null) return@LaunchedEffect
        while (dragState.draggingQueueId != null) {
            val info = listState.layoutInfo
            val fingerY = if (!dragState.pointerY.isNaN()) {
                dragState.pointerY
            } else {
                val dragged = info.visibleItemsInfo.firstOrNull { it.key == dragState.draggingQueueId }
                if (dragged != null) dragged.offset + dragged.size / 2f + dragState.offsetY else Float.NaN
            }
            if (!fingerY.isNaN()) {
                val delta = when {
                    fingerY < info.viewportStartOffset + zonePx ->
                        (fingerY - (info.viewportStartOffset + zonePx))
                            .coerceIn(-AUTO_SCROLL_MAX_PX, 0f)
                    fingerY > info.viewportEndOffset - zonePx ->
                        (fingerY - (info.viewportEndOffset - zonePx))
                            .coerceIn(0f, AUTO_SCROLL_MAX_PX)
                    else -> 0f
                }
                if (delta != 0f) {
                    var consumed = 0f
                    listState.scroll { consumed = scrollBy(delta) }
                    if (consumed != 0f) {
                        dragState.dragBy(consumed, movePointer = false)
                    }
                }
            }
            delay(16)
        }
    }
}
