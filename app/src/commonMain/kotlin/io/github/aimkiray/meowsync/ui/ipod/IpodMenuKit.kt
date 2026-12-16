package io.github.aimkiray.meowsync.ui.ipod

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.lerp
import androidx.compose.ui.zIndex
import androidx.compose.material3.Text
import io.github.aimkiray.meowsync.ui.components.CoverImage
import io.github.aimkiray.meowsync.ui.pixel.LocalPixelEffects
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

@Composable
fun IpodStatusBar(
    title: String,
    playing: Boolean,
    modifier: Modifier = Modifier,
    batteryLevel: Float? = null,
) {
    val lcd = LocalIpodColors.current
    Row(
        modifier
            .fillMaxWidth()
            .height(IpodStatusBarHeight)
            .background(lcd.headerBrush)
            .drawBehind {
                val h = 1.dp.toPx()
                drawRect(
                    lcd.statusBarBorder,
                    topLeft = Offset(0f, size.height - h),
                    size = Size(size.width, h),
                )
            }
            .padding(horizontal = 8.dp)
            .semantics(mergeDescendants = true) {
                contentDescription = title
            },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IpodOverflowText(
            text = title,
            color = lcd.text,
            style = IpodTypography.statusTitle,
            modifier = Modifier.weight(1f),
            marqueeEnabled = true,
        )
        Spacer(Modifier.width(6.dp))
        Icon(
            imageVector = if (playing) IpodIcons.Play else IpodIcons.Pause,
            contentDescription = if (playing) "播放中" else "已暂停",
            tint = lcd.playbackIcon,
            modifier = Modifier.size(12.dp),
        )
        Spacer(Modifier.width(8.dp))
        IpodBatteryGlyph(level = batteryLevel ?: 1f)
    }
}

@Composable
fun IpodBatteryGlyph(
    modifier: Modifier = Modifier,
    level: Float = 1f,
) {
    val fill = level.coerceIn(0f, 1f)
    Row(modifier.semantics { contentDescription = "电池" }, verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier
                .size(24.dp, 12.dp)
                .border(1.dp, Color(0xFF626262), RectangleShape)
                .background(
                    Brush.verticalGradient(
                        listOf(Color(0xFF55585B), Color(0xFFA2A4A6)),
                    ),
                ),
        ) {
            Box(
                Modifier
                    .fillMaxHeight()
                    .fillMaxWidth(fill)
                    .padding(0.55.dp)
                    .background(IpodBatteryFill),
            )
        }
        Box(
            Modifier
                .padding(start = 0.dp)
                .size(2.dp, 4.dp)
                .background(Color(0xFF626262)),
        )
    }
}

private val IpodBatteryFill = Brush.verticalGradient(
    colorStops = arrayOf(
        0f to Color(0xFF98CA85),
        0.22f to Color(0xFFD1FFB9),
        0.44f to Color(0xFF9BE882),
        0.56f to Color(0xFF4AA630),
        0.89f to Color(0xFF339D22),
        1f to Color(0xFF39882D),
    ),
)

@Composable
fun IpodMenuRow(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    navigable: Boolean = true,
    centered: Boolean = false,
) {
    val lcd = LocalIpodColors.current
    val fg = when {
        !enabled -> lcd.textSecondary.copy(alpha = 0.45f)
        selected -> lcd.selectedForeground
        else -> lcd.text
    }
    Row(
        modifier
            .fillMaxWidth()
            .height(IpodMenuRowHeight)
            .then(ipodSelectedFill(selected, lcd))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
            )
            .padding(start = 8.dp, end = 6.dp)
            .semantics {
                this.selected = selected
                if (!enabled) disabled()
            },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IpodMarqueeText(
            text = label,
            selected = selected,
            color = fg,
            style = IpodTypography.menu,
            modifier = Modifier.weight(1f),
            textAlign = if (centered) TextAlign.Center else TextAlign.Start,
        )
        if (selected && navigable && !centered) {
            Spacer(Modifier.width(4.dp))
            Icon(
                imageVector = IpodIcons.ChevronRight,
                contentDescription = null,
                tint = fg,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@Composable
fun IpodSettingsRow(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    value: String? = null,
    enabled: Boolean = true,
    navigable: Boolean = false,
    checked: Boolean = false,
) {
    val lcd = LocalIpodColors.current
    val fg = when {
        !enabled -> lcd.textSecondary
        selected -> lcd.selectedForeground
        else -> lcd.text
    }
    val valueFg = if (selected) lcd.selectedForeground.copy(alpha = 0.9f) else lcd.textSecondary
    Row(
        modifier
            .fillMaxWidth()
            .height(IpodMenuRowHeight)
            .then(ipodSelectedFill(selected, lcd))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
            )
            .padding(start = 8.dp, end = 6.dp)
            .semantics {
                this.selected = selected
                contentDescription = if (value != null) "$label，$value" else label
                if (!enabled) disabled()
            },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IpodMarqueeText(
            text = label,
            selected = selected,
            color = fg,
            style = IpodTypography.menu,
            modifier = Modifier.weight(1f),
        )
        if (value != null) {
            Spacer(Modifier.width(8.dp))
            Text(
                text = value,
                color = valueFg,
                style = IpodTypography.bodySm,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.End,
                modifier = Modifier.widthIn(max = 148.dp),
            )
        }
        if (checked) {
            Spacer(Modifier.width(4.dp))
            Icon(
                imageVector = IpodIcons.Check,
                contentDescription = "当前已选",
                tint = fg,
                modifier = Modifier.size(15.dp),
            )
        } else if (navigable) {
            Spacer(Modifier.width(2.dp))
            Icon(
                imageVector = IpodIcons.ChevronRight,
                contentDescription = null,
                tint = if (selected) fg else lcd.textSecondary.copy(alpha = 0.65f),
                modifier = Modifier.size(16.dp),
            )
        }
    }
}

internal val IpodSectionHeaderHeight = 18.dp

@Composable
fun IpodSectionHeader(
    title: String,
    modifier: Modifier = Modifier,
) {
    val lcd = LocalIpodColors.current
    Box(
        modifier
            .fillMaxWidth()
            .height(IpodSectionHeaderHeight)
            .background(lcd.surface)
            .drawBehind {
                val h = 1.dp.toPx()
                drawRect(
                    color = lcd.divider,
                    topLeft = Offset(0f, size.height - h),
                    size = Size(size.width, h),
                )
            }
            .padding(horizontal = 8.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        Text(
            text = title,
            color = lcd.textSecondary,
            style = IpodTypography.caption.copy(
                fontSize = 11.sp,
                lineHeight = 13.2.sp,
                fontWeight = FontWeight.SemiBold,
            ),
            fontFamily = IpodLcdFontFamily,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun IpodMediaRow(
    title: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    coverUrl: String? = null,
    coverUrls: List<String>? = null,
    playing: Boolean = false,
    enabled: Boolean = true,
    onLongClick: (() -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    val lcd = LocalIpodColors.current
    val fg = when {
        !enabled -> lcd.textSecondary.copy(alpha = 0.45f)
        selected -> lcd.selectedForeground
        else -> lcd.text
    }
    val subFg = if (selected) lcd.selectedForeground else lcd.textSecondary
    Row(
        modifier
            .fillMaxWidth()
            .then(ipodSelectedFill(selected, lcd))
            .then(
                if (onLongClick != null) {
                    Modifier.combinedClickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        enabled = enabled,
                        role = Role.Button,
                        onClick = onClick,
                        onLongClick = onLongClick,
                    )
                } else {
                    Modifier.clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        enabled = enabled,
                        role = Role.Button,
                        onClick = onClick,
                    )
                },
            )
            .padding(start = 6.dp, end = 6.dp)
            .semantics {
                this.selected = selected
                contentDescription = if (subtitle != null) "$title，$subtitle" else title
                if (!enabled) disabled()
            },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CoverImage(
            urls = coverUrls ?: listOfNotNull(coverUrl),
            modifier = Modifier.size(48.dp),
            steps = 0,
            shape = RectangleShape,
            contentDescription = null,
        )
        Spacer(Modifier.width(8.dp))
        Column(Modifier.weight(1f)) {
            IpodOverflowText(
                text = title,
                color = fg,
                style = IpodTypography.mediaTitle,
                modifier = Modifier.fillMaxWidth(),
                marqueeEnabled = selected,
            )
            if (subtitle != null) {
                IpodText(
                    text = subtitle,
                    color = subFg,
                    style = IpodTypography.mediaSubtitle,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
        if (selected) {
            Spacer(Modifier.width(6.dp))
            Icon(
                imageVector = IpodIcons.ChevronRight,
                contentDescription = null,
                tint = fg,
                modifier = Modifier.size(18.dp),
            )
        } else if (playing) {
            Spacer(Modifier.width(6.dp))
            Icon(
                imageVector = IpodIcons.Volume,
                contentDescription = "正在播放",
                tint = fg,
                modifier = Modifier.padding(end = 2.dp).size(16.dp),
            )
        }
        trailing?.invoke()
    }
}

@Composable
fun IpodMenuList(
    items: List<IpodMenuItem>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    state: LazyListState = rememberLazyListState(),
    navigable: Boolean = true,
) {
    LaunchedEffect(selectedIndex, items.size) {
        state.jumpToSelectedIfHidden(selectedIndex)
    }
    LazyColumn(modifier.fillMaxSize(), state = state) {
        itemsIndexed(items, key = { _, item -> item.id.name }) { index, item ->
            IpodMenuRow(
                label = item.label,
                selected = index == selectedIndex,
                enabled = item.enabled,
                navigable = navigable,
                onClick = { onSelect(index) },
            )
        }
    }
}

/** Positive scroll delta needed to reveal the nearest occluded edge; zero when fully visible. */
internal fun nearestEdgeScrollDeltaPx(
    itemStart: Float,
    itemEnd: Float,
    viewportStart: Float,
    viewportEnd: Float,
): Float = when {
    itemStart >= viewportStart && itemEnd <= viewportEnd -> 0f
    // 高条目已占满整视口（顶高于上缘且底低于下缘）时原地不动，防上下震荡
    itemStart <= viewportStart && itemEnd >= viewportEnd -> 0f
    itemStart < viewportStart -> itemStart - viewportStart
    itemEnd > viewportEnd -> itemEnd - viewportEnd
    else -> 0f
}

/**
 * `scrollIntoView({block:"nearest"})` after an offscreen row is materialized
 * at the top: below-targets align to the bottom edge, above-targets stay at top.
 */
internal fun nearestEdgeRevealDeltaPx(
    itemOffset: Float,
    itemSize: Float,
    viewportStart: Float,
    viewportEnd: Float,
    goingDown: Boolean,
): Float {
    val start = itemOffset
    val end = itemOffset + itemSize
    return if (goingDown) {
        // Same axis as nearestEdgeScrollDeltaPx: positive dispatchRawDelta scrolls content up.
        end - viewportEnd
    } else {
        nearestEdgeScrollDeltaPx(start, end, viewportStart, viewportEnd)
    }
}

internal fun effectiveViewportStartPx(viewportStartOffset: Int, topInsetPx: Int): Float =
    (viewportStartOffset + topInsetPx.coerceAtLeast(0)).toFloat()

internal fun revealScrollOffsetPx(goingDown: Boolean, topInsetPx: Int): Int =
    if (goingDown) 0 else -topInsetPx.coerceAtLeast(0)

suspend fun LazyListState.jumpToSelectedIfHidden(index: Int, topInsetPx: Int = 0) {
    if (index < 0) return
    val inset = topInsetPx.coerceAtLeast(0)
    val visible = layoutInfo.visibleItemsInfo
    val item = visible.firstOrNull { it.index == index }
    if (item != null) {
        val delta = nearestEdgeScrollDeltaPx(
            itemStart = item.offset.toFloat(),
            itemEnd = (item.offset + item.size).toFloat(),
            viewportStart = effectiveViewportStartPx(layoutInfo.viewportStartOffset, inset),
            viewportEnd = layoutInfo.viewportEndOffset.toFloat(),
        )
        if (delta != 0f) scroll { scrollBy(delta) }
        return
    }
    val lastVisible = visible.lastOrNull()?.index
    val goingDown = lastVisible != null && index > lastVisible
    scrollToItem(index, scrollOffset = revealScrollOffsetPx(goingDown, inset))
    val measured = layoutInfo.visibleItemsInfo.firstOrNull { it.index == index } ?: return
    val delta = nearestEdgeRevealDeltaPx(
        itemOffset = measured.offset.toFloat(),
        itemSize = measured.size.toFloat(),
        viewportStart = effectiveViewportStartPx(layoutInfo.viewportStartOffset, inset),
        viewportEnd = layoutInfo.viewportEndOffset.toFloat(),
        goingDown = goingDown,
    )
    if (delta != 0f) scroll { scrollBy(delta) }
}

@Composable
fun IpodOptionsList(
    title: String,
    labels: List<String>,
    playing: Boolean,
    selectedId: String?,
    onSelectedId: (String?) -> Unit,
    onActivate: (Int) -> Unit,
    onLocalBack: () -> Boolean,
    modifier: Modifier = Modifier,
    enabled: List<Boolean> = List(labels.size) { true },
    overlayOpen: Boolean = false,
    onDismissOverlay: () -> Unit = {},
    wheelEnabled: Boolean = true,
) {
    val selectedIndex = preserveSelection(labels, enabled, selectedId)
    val liveIndex = rememberLiveSelectionIndex(selectedIndex)
    val listState = rememberLazyListState()
    LaunchedEffect(selectedIndex, labels) {
        onSelectedId(labels.getOrNull(selectedIndex))
    }
    LaunchedEffect(selectedIndex, labels.size) {
        listState.jumpToSelectedIfHidden(selectedIndex)
    }
    IpodMenuTarget(
        enabled = wheelEnabled,
        itemCount = labels.size,
        onStep = { delta ->
            wheelStepIfUnlocked(overlayOpen, delta) {
                onSelectedId(labels.getOrNull(liveIndex.step(enabled, it)))
            }
        },
        onActivate = {
            wheelActivateIfUnlocked(overlayOpen) {
                val active = liveIndex.current
                if (active in labels.indices && enabled.getOrElse(active) { false }) {
                    onActivate(active)
                }
            }
        },
        onLocalBack = { wheelLocalBackOverlay(overlayOpen, onDismissOverlay, onLocalBack) },
    )
    Column(modifier.fillMaxSize()) {
        IpodStatusBar(title = title, playing = playing)
        LazyColumn(Modifier.fillMaxSize(), state = listState) {
            itemsIndexed(labels, key = { index, label -> "$index:$label" }) { index, label ->
                IpodMenuRow(
                    label = label,
                    selected = index == selectedIndex,
                    enabled = enabled.getOrElse(index) { true },
                    centered = false,
                    navigable = false,
                    onClick = {
                        if (overlayOpen) return@IpodMenuRow
                        onSelectedId(label)
                        if (enabled.getOrElse(index) { false }) onActivate(index)
                    },
                )
            }
        }
    }
}

@Composable
fun IpodTrackDownloadOptions(
    downloaded: Boolean,
    playing: Boolean,
    overlayOpen: Boolean,
    onDismissOverlay: () -> Unit,
    onDownload: () -> Unit,
    onDelete: () -> Unit,
    onBack: () -> Boolean,
    wheelEnabled: Boolean = true,
    onRemoveFromPlaylist: (() -> Unit)? = null,
) {
    val removeLabel = "从歌单移除"
    val labels = buildList {
        addAll(ipodTrackOptionLabels(downloaded))
        if (onRemoveFromPlaylist != null) add(removeLabel)
    }
    var selectedId by rememberSaveable { mutableStateOf<String?>(labels.firstOrNull()) }
    IpodOptionsList(
        title = IpodMenuTree.OPTIONS_TITLE,
        labels = labels,
        playing = playing,
        selectedId = selectedId,
        onSelectedId = { selectedId = it },
        overlayOpen = overlayOpen,
        onDismissOverlay = onDismissOverlay,
        wheelEnabled = wheelEnabled,
        onActivate = { index ->
            when (labels.getOrNull(index)) {
                IpodMenuTree.DOWNLOAD_TITLE -> onDownload()
                IpodMenuTree.DELETE_DOWNLOAD_TITLE -> onDelete()
                removeLabel -> onRemoveFromPlaylist?.invoke()
            }
        },
        onLocalBack = onBack,
    )
}

fun LazyListScope.ipodCommandRows(
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    labels: List<String>,
    centered: Boolean = false,
) {
    itemsIndexed(labels, key = { i, label -> "cmd_$i:$label" }) { index, label ->
        IpodMenuRow(
            label = label,
            selected = index == selectedIndex,
            centered = centered,
            onClick = { onSelect(index) },
        )
    }
}

internal const val KEN_BURNS_CYCLE_MS = 5_000L
internal const val KEN_BURNS_FADE_MS = 2_000
internal const val KEN_BURNS_PAN_MS = 20_000

internal fun kenBurnsRotate(stack: List<List<String>>): List<List<String>> =
    if (stack.size < 2) stack else stack.drop(1) + listOf(stack.first())

@Immutable
internal data class IpodKenBurnsMotion(
    val startScale: Float,
    val endScale: Float,
    val startOffsetXFrac: Float,
    val endOffsetXFrac: Float,
    val startOffsetYFrac: Float,
    val endOffsetYFrac: Float,
)

private val IpodKenBurnsMotionPresets = listOf(
    IpodKenBurnsMotion(
        startScale = 1.06f,
        endScale = 1.18f,
        startOffsetXFrac = -0.045f,
        endOffsetXFrac = 0.045f,
        startOffsetYFrac = -0.018f,
        endOffsetYFrac = 0.018f,
    ),
    IpodKenBurnsMotion(
        startScale = 1.18f,
        endScale = 1.06f,
        startOffsetXFrac = 0.045f,
        endOffsetXFrac = -0.045f,
        startOffsetYFrac = 0.018f,
        endOffsetYFrac = -0.018f,
    ),
    IpodKenBurnsMotion(
        startScale = 1.06f,
        endScale = 1.18f,
        startOffsetXFrac = 0.040f,
        endOffsetXFrac = -0.040f,
        startOffsetYFrac = -0.020f,
        endOffsetYFrac = 0.020f,
    ),
    IpodKenBurnsMotion(
        startScale = 1.18f,
        endScale = 1.06f,
        startOffsetXFrac = -0.040f,
        endOffsetXFrac = 0.040f,
        startOffsetYFrac = 0.020f,
        endOffsetYFrac = -0.020f,
    ),
)

internal fun kenBurnsMotionForCycle(cycleIndex: Int): IpodKenBurnsMotion =
    IpodKenBurnsMotionPresets[cycleIndex.mod(IpodKenBurnsMotionPresets.size)]

internal fun kenBurnsReconcileStack(
    currentStack: List<List<String>>,
    newFrames: List<List<String>>,
    preserveNext: Boolean = false,
): List<List<String>> {
    if (newFrames.isEmpty()) return emptyList()
    if (currentStack.isEmpty()) return newFrames
    val currentFront = currentStack.first().firstOrNull() ?: return newFrames
    val frontIdx = newFrames.indexOfFirst { it.firstOrNull() == currentFront }
    if (frontIdx < 0) return newFrames
    val rotated = if (frontIdx == 0) newFrames else newFrames.drop(frontIdx) + newFrames.take(frontIdx)
    if (!preserveNext) return rotated
    val currentNext = currentStack.getOrNull(1)?.firstOrNull() ?: return rotated
    if (currentNext == currentFront) return rotated
    val nextIdx = rotated.indexOfFirst { it.firstOrNull() == currentNext }
    if (nextIdx <= 1) return rotated
    val frontChain = rotated.first()
    val nextChain = rotated[nextIdx]
    val remaining = buildList(rotated.size - 2) {
        for (i in 1 until rotated.size) {
            if (i != nextIdx) add(rotated[i])
        }
    }
    return listOf(frontChain, nextChain) + remaining
}

private data class KenBurnsLayer(
    val id: String,
    val cycle: Int,
    val urls: List<String>,
    val alphaProvider: () -> Float,
    val active: Boolean,
    val singleLoop: Boolean,
    val motion: IpodKenBurnsMotion,
    val zIndex: Float,
)

@Composable
fun IpodKenBurnsPreview(
    coverUrl: String?,
    modifier: Modifier = Modifier,
    visible: Boolean = true,
    coverUrls: List<String> = listOfNotNull(coverUrl),
    coverChains: List<List<String>> = coverUrls.map { listOf(it) },
) {
    val lcd = LocalIpodColors.current
    val reducedMotion = LocalPixelEffects.current.reducedMotion
    val frames = remember(coverChains, coverUrls) {
        val fromChains = coverChains
            .map { chain -> chain.filter { url -> url.isNotBlank() } }
            .filter { it.isNotEmpty() }
            .distinctBy { it.first() }
        fromChains.ifEmpty {
            coverUrls.filter { it.isNotBlank() }.distinct().map { url -> listOf(url) }
        }
    }
    var stack by remember { mutableStateOf(frames) }
    var cycleIndex by remember { mutableIntStateOf(0) }
    var transitioning by remember { mutableStateOf(false) }
    var resetToken by remember { mutableIntStateOf(0) }
    val outgoingFade = remember { Animatable(1f) }
    LaunchedEffect(frames) {
        val prevFront = stack.firstOrNull()?.firstOrNull()
        val prevNext = stack.getOrNull(1)?.firstOrNull()
        val hadMultiple = stack.size >= 2
        val wasTransitioning = transitioning
        val reconciled = kenBurnsReconcileStack(stack, frames, preserveNext = wasTransitioning)
        val newFront = reconciled.firstOrNull()?.firstOrNull()
        val newNext = reconciled.getOrNull(1)?.firstOrNull()
        val frontChanged = prevFront != newFront
        val nextChangedMidFade = wasTransitioning && prevNext != newNext
        stack = reconciled
        if (frontChanged || nextChangedMidFade || (reconciled.size < 2 && (hadMultiple || wasTransitioning))) {
            transitioning = false
            resetToken++
        }
    }
    val hasMultiple = stack.size >= 2
    LaunchedEffect(visible, hasMultiple, resetToken) {
        transitioning = false
        outgoingFade.snapTo(1f)
        if (!visible || !hasMultiple) return@LaunchedEffect
        val holdMs = (KEN_BURNS_CYCLE_MS - KEN_BURNS_FADE_MS).coerceAtLeast(0L)
        try {
            while (true) {
                delay(holdMs)
                if (stack.size < 2) break
                outgoingFade.snapTo(1f)
                transitioning = true
                outgoingFade.animateTo(
                    targetValue = 0f,
                    animationSpec = tween(KEN_BURNS_FADE_MS, easing = FastOutSlowInEasing),
                )
                stack = kenBurnsRotate(stack)
                cycleIndex++
                transitioning = false
                outgoingFade.snapTo(1f)
            }
        } finally {
            transitioning = false
            withContext(NonCancellable) {
                outgoingFade.snapTo(1f)
            }
        }
    }
    Box(modifier.fillMaxSize().clipToBounds().background(lcd.background)) {
        val front = stack.firstOrNull()
        val next = stack.getOrNull(1)
        val layers = buildList {
            if (next != null) {
                add(
                    KenBurnsLayer(
                        id = next.first(),
                        cycle = cycleIndex + 1,
                        urls = next,
                        alphaProvider = { 1f },
                        active = visible && transitioning,
                        singleLoop = false,
                        motion = kenBurnsMotionForCycle(cycleIndex + 1),
                        zIndex = 0f,
                    ),
                )
            }
            if (front != null) {
                add(
                    KenBurnsLayer(
                        id = front.first(),
                        cycle = cycleIndex,
                        urls = front,
                        alphaProvider = { if (transitioning) outgoingFade.value else 1f },
                        active = visible,
                        singleLoop = visible && stack.size == 1,
                        motion = kenBurnsMotionForCycle(cycleIndex),
                        zIndex = 1f,
                    ),
                )
            }
        }
        for (layer in layers) {
            key(layer.id to layer.cycle) {
                KenBurnsFrame(
                    urls = layer.urls,
                    alphaProvider = layer.alphaProvider,
                    active = layer.active,
                    singleLoop = layer.singleLoop,
                    motion = layer.motion,
                    reducedMotion = reducedMotion,
                    modifier = Modifier.zIndex(layer.zIndex),
                )
            }
        }
    }
}

/** Centered overscaled square with subtle iPod Classic Ken Burns pan & zoom. */
@Composable
private fun KenBurnsFrame(
    urls: List<String>,
    alphaProvider: () -> Float,
    active: Boolean,
    singleLoop: Boolean,
    motion: IpodKenBurnsMotion,
    reducedMotion: Boolean,
    modifier: Modifier = Modifier,
) {
    val progress = remember { Animatable(0f) }
    LaunchedEffect(active, singleLoop, reducedMotion) {
        if (reducedMotion) {
            progress.snapTo(0f)
            return@LaunchedEffect
        }
        when {
            singleLoop && active -> {
                val remaining = (1f - progress.value).coerceIn(0f, 1f)
                if (remaining > 0.001f) {
                    val firstLegMs = (KEN_BURNS_PAN_MS * remaining).toInt().coerceAtLeast(1)
                    progress.animateTo(
                        targetValue = 1f,
                        animationSpec = tween(firstLegMs, easing = FastOutSlowInEasing),
                    )
                }
                progress.animateTo(
                    targetValue = 0f,
                    animationSpec = infiniteRepeatable(
                        animation = tween(KEN_BURNS_PAN_MS, easing = FastOutSlowInEasing),
                        repeatMode = RepeatMode.Reverse,
                    ),
                )
            }
            active -> {
                val remaining = (1f - progress.value).coerceIn(0f, 1f)
                if (remaining > 0.001f) {
                    val durationMs = (KEN_BURNS_PAN_MS * remaining).toInt().coerceAtLeast(1)
                    progress.animateTo(
                        targetValue = 1f,
                        animationSpec = tween(durationMs, easing = LinearEasing),
                    )
                }
            }
        }
    }
    BoxWithConstraints(modifier.fillMaxSize()) {
        val side = maxOf(maxWidth, maxHeight)
        val density = LocalDensity.current
        val paneWidthPx = with(density) { maxWidth.toPx() }
        val paneHeightPx = with(density) { maxHeight.toPx() }
        Box(
            Modifier
                .align(Alignment.Center)
                .requiredSize(side)
                .graphicsLayer {
                    if (reducedMotion) {
                        scaleX = 1f
                        scaleY = 1f
                        translationX = 0f
                        translationY = 0f
                    } else {
                        val p = progress.value
                        val scale = lerp(motion.startScale, motion.endScale, p)
                        val rawTx = size.width * lerp(motion.startOffsetXFrac, motion.endOffsetXFrac, p)
                        val rawTy = size.height * lerp(motion.startOffsetYFrac, motion.endOffsetYFrac, p)
                        val maxSafeTx = ((size.width * scale - paneWidthPx) * 0.5f).coerceAtLeast(0f)
                        val maxSafeTy = ((size.height * scale - paneHeightPx) * 0.5f).coerceAtLeast(0f)
                        scaleX = scale
                        scaleY = scale
                        translationX = rawTx.coerceIn(-maxSafeTx, maxSafeTx)
                        translationY = rawTy.coerceIn(-maxSafeTy, maxSafeTy)
                    }
                    this.alpha = alphaProvider()
                    clip = false
                },
        ) {
            CoverImage(
                urls = urls,
                modifier = Modifier.fillMaxSize(),
                steps = 0,
                shape = RectangleShape,
                contentDescription = null,
                showBorder = false,
            )
        }
    }
}

internal const val IPOD_PREVIEW_DEBOUNCE_MS = 220L

/** Debounced sticky split-preview value: options without a preview leave the prior one intact. */
@Composable
internal fun <T> rememberDebouncedPreview(
    value: T,
    hasPreview: (T) -> Boolean = { true },
): T? {
    var shown by remember { mutableStateOf<T?>(value.takeIf(hasPreview)) }
    LaunchedEffect(value) {
        if (!hasPreview(value)) return@LaunchedEffect
        delay(IPOD_PREVIEW_DEBOUNCE_MS)
        shown = value
    }
    return shown
}

@Composable
fun IpodSettingsPreview(
    icon: ImageVector,
    label: String,
    value: String?,
    modifier: Modifier = Modifier,
    debounced: Boolean = true,
) {
    val shown = if (debounced) {
        rememberDebouncedPreview(Triple(icon, label, value))
    } else {
        Triple(icon, label, value)
    }
    val shownIcon = shown?.first ?: icon
    val shownLabel = shown?.second ?: label
    val shownValue = if (shown != null) shown.third else value
    Box(
        modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    listOf(Color(0xFFB1B5C0), Color(0xFF686E7A)),
                ),
            )
            .padding(horizontal = 12.dp, vertical = 12.dp),
    ) {
        Column(
            Modifier.align(Alignment.Center),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Icon(
                imageVector = lcdGlyph(shownIcon),
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(64.dp),
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = shownLabel,
                color = Color.White,
                style = IpodTypography.title,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (shownValue != null) {
                Spacer(Modifier.height(4.dp))
                Text(
                    text = shownValue,
                    color = Color.White.copy(alpha = 0.85f),
                    style = IpodTypography.previewValue,
                    textAlign = TextAlign.Center,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun IpodMarqueeText(
    text: String,
    selected: Boolean,
    color: Color,
    style: androidx.compose.ui.text.TextStyle,
    modifier: Modifier = Modifier,
    textAlign: TextAlign = TextAlign.Start,
) {
    selected // selection never enables marquee upstream; all labels truncate.
    Text(
        text = text,
        modifier = modifier,
        color = color,
        style = style,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        textAlign = textAlign,
    )
}

private fun ipodSelectedFill(selected: Boolean, lcd: IpodColors): Modifier =
    if (selected) Modifier.background(lcd.selectedBrush) else Modifier

