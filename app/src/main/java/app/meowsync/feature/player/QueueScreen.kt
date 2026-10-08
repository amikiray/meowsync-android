package app.meowsync.feature.player

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import app.meowsync.core.model.Track
import app.meowsync.core.playback.QueueItem
import app.meowsync.core.playback.QueueState
import coil3.compose.AsyncImagePainter
import coil3.compose.SubcomposeAsyncImage
import coil3.compose.SubcomposeAsyncImageContent
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * §13.4 queue 屏：「之前的播放 / Next Up / 队列」三区段 + 长按拖动排序 +
 * 左滑删除 + clearNextUp + 底部「共 n 首」。
 *
 * 三区段全部派生自 `QueueState`（§9.1 单一索引空间）：行内下标即 `items` 下标，
 * 拖动/删除直接传下标给 `QueueManager.moveQueueItem/removeQueueItem`。
 * 拖动手柄只出现在未来区段（`index > currentIndex`，§9.4 moveInBounds 域）。
 *
 * 路由："queue"。U5 NavHost 挂 `QueueScreen(navController)`。
 */
@Composable
fun QueueScreen(
    nav: NavController,
    vm: QueueViewModel = hiltViewModel(),
) {
    val queue by vm.queueState.collectAsStateWithLifecycle()
    val isPlaying by vm.isPlaying.collectAsStateWithLifecycle()
    val snackbarHost = remember { SnackbarHostState() }

    LaunchedEffect(vm) {
        vm.notice.collect { msg -> snackbarHost.showSnackbar(msg) }
    }

    val listState = rememberLazyListState()
    val rowHeightPx = with(androidx.compose.ui.platform.LocalDensity.current) {
        QUEUE_ROW_HEIGHT_DP.dp.toPx()
    }
    val dragState = remember(rowHeightPx) { QueueDragState(rowHeightPx) }
    var menuFor by remember { mutableStateOf<Pair<Long, Track>?>(null) }   // queueId + track

    // 拖动中指尖逼近视口边缘 → 列表自动滚动（滚动量补偿进 offsetY，行停在指下）
    AutoScrollOnDrag(listState, dragState)

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHost) },
        topBar = {
            @OptIn(ExperimentalMaterial3Api::class)
            TopAppBar(
                title = { Text("播放队列") },
                navigationIcon = {
                    IconButton(onClick = { nav.navigateUp() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
                windowInsets = WindowInsets(),
            )
        },
        bottomBar = {
            if (queue.items.isNotEmpty()) {
                QueueFooter(queue)
            }
        },
    ) { padding ->
        if (queue.items.isEmpty()) {
            Column(
                modifier = Modifier
                    .padding(padding)
                    .fillMaxSize(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Icon(
                    Icons.Filled.MusicNote,
                    contentDescription = null,
                    modifier = Modifier.size(64.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(16.dp))
                Text("队列为空", style = MaterialTheme.typography.titleMedium)
            }
        } else {
            QueueList(
                queue = queue,
                isPlaying = isPlaying,
                listState = listState,
                dragState = dragState,
                vm = vm,
                onMenu = { queueId, track -> menuFor = queueId to track },
                onClearNextUp = vm::clearNextUp,
                modifier = Modifier
                    .padding(padding)
                    .fillMaxSize(),
            )
        }
    }

    menuFor?.let { (queueId, track) ->
        // 拖拽的无障碍替代：可拖区段（index > currentIndex）提供上移/下移菜单项
        val menuIndex = queue.items.indexOfFirst { it.queueId == queueId }
        val movable = menuIndex > queue.currentIndex
        TrackMenuSheet(
            track = track,
            isCurrent = queue.current?.queueId == queueId,
            onPlayNext = { vm.addNext(track) },
            onAddToQueue = { vm.addToQueue(track) },
            onDownload = { vm.download(track) },
            onMoveUp = if (movable && menuIndex > queue.currentIndex + 1) {
                { vm.moveByQueueId(queueId, -1) }
            } else {
                null
            },
            onMoveDown = if (movable && menuIndex < queue.items.size - 1) {
                { vm.moveByQueueId(queueId, +1) }
            } else {
                null
            },
            onRemove = { vm.removeByQueueId(queueId) },
            onDismiss = { menuFor = null },
        )
    }
}

private const val QUEUE_ROW_HEIGHT_DP = 60
private const val AUTO_SCROLL_ZONE_DP = 56
private const val AUTO_SCROLL_MAX_PX = 18f

/** 拖动松手后 click 抑制的兜底复位窗口（误触 click 在同一抬起毫秒级触发） */
private const val CLICK_SUPPRESS_RESET_MS = 250L

// ── 拖拽状态（自实现，不引第三方依赖）──

/**
 * 长按拖动状态机：等行高简化位移模型——`offsetY / rowHeight` 即跨行数。
 * `startIndex` 记拖起时刻的 items 下标；落点下标在 `finish` 时按
 * [currentIndex+1, size-1] 夹取（§9.4 moveInBounds 合法域）。
 */
internal class QueueDragState(val rowHeightPx: Float) {
    var draggingQueueId by mutableStateOf<Long?>(null); private set
    var startIndex by mutableIntStateOf(-1); private set
    var offsetY by mutableFloatStateOf(0f); private set

    val isDragging: Boolean get() = draggingQueueId != null

    fun begin(queueId: Long, index: Int) {
        draggingQueueId = queueId
        startIndex = index
        offsetY = 0f
    }

    fun dragBy(dy: Float) {
        offsetY += dy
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
     * 返回 (from, to) 或 null（原地/项消失/未在拖）。
     */
    fun finish(resolveIndex: (Long) -> Int, minIndex: Int, maxIndex: Int): Pair<Int, Int>? {
        val id = draggingQueueId
        val from = id?.let(resolveIndex) ?: -1
        val shift = (offsetY / rowHeightPx).roundToInt()
        reset()
        if (from < 0 || maxIndex < minIndex) return null
        val to = (from + shift).coerceIn(minIndex, maxIndex)
        return if (from != to) from to to else null
    }

    fun reset() {
        draggingQueueId = null
        startIndex = -1
        offsetY = 0f
    }
}

/**
 * 落点下标纯函数：`shift = round(offsetY/rowHeight)`，`[minIndex, maxIndex]` 夹取
 *（minIndex = currentIndex+1——previous/current 禁拖，§9.4）。
 */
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
private fun AutoScrollOnDrag(listState: LazyListState, dragState: QueueDragState) {
    val zonePx = with(androidx.compose.ui.platform.LocalDensity.current) {
        AUTO_SCROLL_ZONE_DP.dp.toPx()
    }
    LaunchedEffect(dragState.draggingQueueId) {
        if (dragState.draggingQueueId == null) return@LaunchedEffect
        while (dragState.draggingQueueId != null) {
            val info = listState.layoutInfo
            val dragged = info.visibleItemsInfo.firstOrNull { it.key == dragState.draggingQueueId }
            if (dragged != null) {
                val fingerY = dragged.offset + dragged.size / 2f + dragState.offsetY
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
                    listState.scroll { scrollBy(delta) }
                    dragState.dragBy(delta)      // 行跟随列表滚动 → 补偿位移
                }
            }
            delay(16)
        }
    }
}

// ── 三区段列表 ──

@Composable
private fun QueueList(
    queue: QueueState,
    isPlaying: Boolean,
    listState: LazyListState,
    dragState: QueueDragState,
    vm: QueueViewModel,
    onMenu: (Long, Track) -> Unit,
    onClearNextUp: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val size = queue.items.size
    val nextUpStart = queue.currentIndex + 1
    val mainStart = nextUpStart + queue.nextUpCount
    val dragMin = (queue.currentIndex + 1).coerceAtMost(size - 1)

    // 落点按 queueId 实时解析（拖动中自动连播可能让捕获下标漂移）；
    // lambda remember 化——经 rememberUpdatedState 读最新 queue，本体恒定
    val latestQueue by rememberUpdatedState(queue)
    val resolveIndex: (Long) -> Int = remember {
        { qid -> latestQueue.items.indexOfFirst { it.queueId == qid } }
    }

    LazyColumn(state = listState, modifier = modifier) {
        // 区段 1：之前的播放（禁拖；可点回播/可删）
        if (queue.previousCount > 0) {
            item(key = "header_prev") { SectionHeader("之前的播放") }
            itemsIndexed(
                items = queue.items.subList(0, queue.previousCount),
                key = { _, it -> it.queueId },
            ) { rel, qi ->
                QueueRow(
                    index = rel,
                    item = qi,
                    isCurrent = false,
                    isPlaying = isPlaying,
                    draggable = false,
                    dragState = dragState,
                    dragMin = dragMin,
                    dragMax = size - 1,
                    coverUrl = vm.coverUrl(qi.track, QUEUE_COVER_PX),
                    onClick = { vm.playAtQueueId(qi.queueId) },
                    onRemove = { vm.removeByQueueId(qi.queueId) },
                    onMove = vm::move,
                    resolveIndex = resolveIndex,
                    itemModifier = Modifier.animateItem(),
                    onMenu = { onMenu(qi.queueId, qi.track) },
                )
            }
        }

        // 区段 2：当前播放（禁拖；点击 = 播放/暂停）
        queue.current?.let { cur ->
            item(key = "header_current") { SectionHeader("正在播放") }
            item(key = cur.queueId) {
                QueueRow(
                    index = queue.currentIndex,
                    item = cur,
                    isCurrent = true,
                    isPlaying = isPlaying,
                    draggable = false,
                    dragState = dragState,
                    dragMin = dragMin,
                    dragMax = size - 1,
                    coverUrl = vm.coverUrl(cur.track, QUEUE_COVER_PX),
                    onClick = { vm.togglePlayPause() },
                    onRemove = { vm.removeByQueueId(cur.queueId) },
                    onMove = vm::move,
                    resolveIndex = resolveIndex,
                    itemModifier = Modifier.animateItem(),
                    onMenu = { onMenu(cur.queueId, cur.track) },
                )
            }
        }

        // 区段 3：Next Up（可拖可删；区头带 clearNextUp）
        if (queue.nextUp.isNotEmpty()) {
            item(key = "header_nextup") {
                SectionHeader(
                    title = "Next Up",
                    trailing = {
                        TextButton(onClick = onClearNextUp) { Text("清空") }
                    },
                )
            }
            itemsIndexed(
                items = queue.nextUp,
                key = { _, it -> it.queueId },
            ) { rel, qi ->
                val index = nextUpStart + rel
                QueueRow(
                    index = index,
                    item = qi,
                    isCurrent = false,
                    isPlaying = isPlaying,
                    draggable = true,
                    dragState = dragState,
                    dragMin = dragMin,
                    dragMax = size - 1,
                    coverUrl = vm.coverUrl(qi.track, QUEUE_COVER_PX),
                    onClick = { vm.playAtQueueId(qi.queueId) },
                    onRemove = { vm.removeByQueueId(qi.queueId) },
                    onMove = vm::move,
                    resolveIndex = resolveIndex,
                    itemModifier = Modifier.animateItem(),
                    onMenu = { onMenu(qi.queueId, qi.track) },
                )
            }
        }

        // 区段 4：队列（可拖可删）
        if (queue.mainQueue.isNotEmpty()) {
            item(key = "header_main") { SectionHeader("队列") }
            itemsIndexed(
                items = queue.mainQueue,
                key = { _, it -> it.queueId },
            ) { rel, qi ->
                val index = mainStart + rel
                QueueRow(
                    index = index,
                    item = qi,
                    isCurrent = false,
                    isPlaying = isPlaying,
                    draggable = true,
                    dragState = dragState,
                    dragMin = dragMin,
                    dragMax = size - 1,
                    coverUrl = vm.coverUrl(qi.track, QUEUE_COVER_PX),
                    onClick = { vm.playAtQueueId(qi.queueId) },
                    onRemove = { vm.removeByQueueId(qi.queueId) },
                    onMove = vm::move,
                    resolveIndex = resolveIndex,
                    itemModifier = Modifier.animateItem(),
                    onMenu = { onMenu(qi.queueId, qi.track) },
                )
            }
        }

        item(key = "footer_spacer") { Spacer(Modifier.height(8.dp)) }
    }
}

private const val QUEUE_COVER_PX = 96

@Composable
private fun SectionHeader(title: String, trailing: (@Composable () -> Unit)? = null) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .padding(top = 12.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary,
        )
        Spacer(Modifier.weight(1f))
        trailing?.invoke()
    }
}

/** 单行：封面 + 标题/艺人·时长 + 失败标记 + 拖动手柄 + 更多；SwipeToDismissBox 左滑删 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun QueueRow(
    index: Int,
    item: QueueItem,
    isCurrent: Boolean,
    isPlaying: Boolean,
    draggable: Boolean,
    dragState: QueueDragState,
    dragMin: Int,
    dragMax: Int,
    coverUrl: String?,
    onClick: () -> Unit,
    onRemove: () -> Unit,
    onMove: (Int, Int) -> Unit,
    onMenu: () -> Unit,
    resolveIndex: (Long) -> Int,
    /** LazyItemScope.animateItem 等 lazy 域修饰符由调用点注入（本函数无 LazyItemScope receiver） */
    itemModifier: Modifier = Modifier,
) {
    // 当前播放行禁滑删（isCurrent 可随连播变化——rememberUpdatedState 读最新值）；
    // 移除入口保留在 ⋯ 菜单
    val latestIsCurrent by rememberUpdatedState(isCurrent)
    val dismissState = rememberSwipeToDismissBoxState(
        confirmValueChange = {
            it == SwipeToDismissBoxValue.EndToStart && !latestIsCurrent
        },
        positionalThreshold = { it * 0.35f },
    )
    LaunchedEffect(dismissState.currentValue) {
        if (dismissState.currentValue == SwipeToDismissBoxValue.EndToStart) {
            onRemove()
            dismissState.snapTo(SwipeToDismissBoxValue.Settled)
        }
    }

    // 长按触发拖动后松手：clickable 会把同一抬起当点击误跳播——
    // onDragStart 置标志，内层 onClick 消费并复位；onDragEnd/Cancel 延时自清
    //（未触发 click 时防标志残留吃掉下一次正常点击）
    var suppressClick by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    val isDraggingThis = dragState.draggingQueueId == item.queueId
    val previewTo = dragState.previewTarget(dragMin, dragMax)
    // 被拖行跟随手指；处于 from→to 区间内的邻行让位一行高
    val rowOffset = if (isDraggingThis) {
        dragState.offsetY
    } else {
        neighborDisplacement(index, dragState.startIndex, previewTo, dragState.rowHeightPx)
    }

    // 最新 index/bounds 供 pointerInput 闭包读取（reorder 后重组再下发）
    val latestIndex by rememberUpdatedState(index)
    val latestBounds by rememberUpdatedState(dragMin to dragMax)
    val latestResolve by rememberUpdatedState(resolveIndex)

    SwipeToDismissBox(
        state = dismissState,
        enableDismissFromStartToEnd = false,
        modifier = itemModifier
            .zIndex(if (isDraggingThis) 1f else 0f),
        backgroundContent = {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.errorContainer)
                    .padding(end = 20.dp),
                contentAlignment = Alignment.CenterEnd,
            ) {
                Icon(
                    Icons.Filled.Clear,
                    contentDescription = "移除",
                    tint = MaterialTheme.colorScheme.onErrorContainer,
                )
            }
        },
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(QUEUE_ROW_HEIGHT_DP.dp)
                .graphicsLayer { this.translationY = rowOffset }
                .background(
                    when {
                        isDraggingThis -> MaterialTheme.colorScheme.surfaceContainerHigh
                        isCurrent -> MaterialTheme.colorScheme.secondaryContainer
                        else -> MaterialTheme.colorScheme.surface
                    },
                )
                .then(
                    if (draggable) {
                        Modifier.pointerInput(item.queueId) {
                            detectDragGesturesAfterLongPress(
                                onDragStart = {
                                    suppressClick = true
                                    dragState.begin(item.queueId, latestIndex)
                                },
                                onDrag = { change, amount ->
                                    change.consume()
                                    dragState.dragBy(amount.y)
                                },
                                onDragEnd = {
                                    val (min, max) = latestBounds
                                    dragState.finish(latestResolve, min, max)
                                        ?.let { (f, t) -> onMove(f, t) }
                                    scope.launch {
                                        delay(CLICK_SUPPRESS_RESET_MS)
                                        suppressClick = false
                                    }
                                },
                                onDragCancel = {
                                    dragState.reset()
                                    scope.launch {
                                        delay(CLICK_SUPPRESS_RESET_MS)
                                        suppressClick = false
                                    }
                                },
                            )
                        }
                    } else {
                        Modifier
                    },
                )
                .clickable {
                    if (suppressClick) {
                        suppressClick = false      // 拖动松手的误触点击——吞掉并复位
                    } else {
                        onClick()
                    }
                }
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant),
                contentAlignment = Alignment.Center,
            ) {
                if (coverUrl == null) {
                    Icon(Icons.Filled.MusicNote, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    SubcomposeAsyncImage(
                        model = coverUrl,
                        contentDescription = null,
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop,
                    ) {
                        val state by painter.state.collectAsState()
                        if (state is AsyncImagePainter.State.Success) {
                            SubcomposeAsyncImageContent()
                        } else {
                            Icon(
                                Icons.Filled.MusicNote,
                                null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
                if (isCurrent) {
                    Icon(
                        Icons.Filled.GraphicEq,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier
                            .fillMaxSize()
                            .background(
                                MaterialTheme.colorScheme.surface.copy(alpha = 0.55f),
                            )
                            .padding(8.dp),
                    )
                }
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = item.track.name,
                        style = MaterialTheme.typography.bodyLarge,
                        color = if (isCurrent) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurface
                        },
                        maxLines = 1,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    item.failedReason?.let {
                        Icon(
                            Icons.Filled.Warning,
                            contentDescription = "失败：$it",
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier
                                .padding(start = 6.dp)
                                .size(14.dp),
                        )
                    }
                }
                Text(
                    text = "${item.track.artistsText} · ${formatDurationMs(item.track.durationMs)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                )
            }
            if (draggable) {
                Icon(
                    Icons.Filled.DragHandle,
                    contentDescription = "长按拖动排序",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
            }
            IconButton(onClick = onMenu) {
                Icon(
                    Icons.Filled.MoreVert,
                    contentDescription = "更多",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

// ── 底部统计 ──

@Composable
private fun QueueFooter(queue: QueueState) {
    Surface(tonalElevation = 3.dp) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                Icons.Filled.PlayArrow,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(16.dp),
            )
            Spacer(Modifier.width(6.dp))
            Text(
                text = "共 ${queue.items.size} 首 · ${formatTotalDuration(queue.items.sumOf { it.track.durationMs })}",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** 总时长："3 小时 27 分" / "45 分钟" / "52 秒" */
internal fun formatTotalDuration(ms: Long): String {
    val totalSec = ms.coerceAtLeast(0L) / 1000
    val h = totalSec / 3600
    val m = (totalSec % 3600) / 60
    return when {
        h > 0 -> "${h} 小时 ${m} 分"
        m > 0 -> "${m} 分钟"
        else -> "${totalSec} 秒"
    }
}
