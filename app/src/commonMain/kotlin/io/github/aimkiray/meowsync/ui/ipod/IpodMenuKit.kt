package io.github.aimkiray.meowsync.ui.ipod

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.zIndex
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.material3.Text
import io.github.aimkiray.meowsync.ui.components.CoverImage
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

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
            .padding(horizontal = 6.dp)
            .semantics(mergeDescendants = true) {
                contentDescription = title
            },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title,
            modifier = Modifier.weight(1f),
            color = lcd.text,
            style = IpodTypography.statusTitle,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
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
            .then(ipodSelectedFill(selected, lcd))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
            )
            .padding(horizontal = 4.dp, vertical = 4.dp)
            .semantics {
                this.selected = selected
                if (!enabled) disabled()
            },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val textMod = if (centered) Modifier.weight(1f) else Modifier.weight(1f)
        IpodMarqueeText(
            text = label,
            selected = selected,
            color = fg,
            style = IpodTypography.menu,
            modifier = textMod,
            textAlign = if (centered) TextAlign.Center else TextAlign.Start,
        )
        if (selected && navigable && !centered) {
            Icon(
                imageVector = IpodIcons.ChevronRight,
                contentDescription = null,
                tint = fg,
                modifier = Modifier.size(24.dp),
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
) {
    val lcd = LocalIpodColors.current
    val fg = when {
        !enabled -> lcd.textSecondary.copy(alpha = 0.45f)
        selected -> lcd.selectedForeground
        else -> lcd.text
    }
    val valueFg = if (selected) lcd.selectedForeground else lcd.textSecondary
    Row(
        modifier
            .fillMaxWidth()
            .then(ipodSelectedFill(selected, lcd))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
            )
            .padding(horizontal = 4.dp, vertical = 4.dp)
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
            Text(
                text = value,
                modifier = Modifier.weight(1f, fill = false),
                color = valueFg,
                style = IpodTypography.menu,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        } else if (selected) {
            Icon(
                imageVector = IpodIcons.ChevronRight,
                contentDescription = null,
                tint = fg,
                modifier = Modifier.size(24.dp),
            )
        }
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
            .padding(horizontal = 4.dp)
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
        Spacer(Modifier.width(4.dp))
        Column(Modifier.weight(1f)) {
            IpodMarqueeText(
                text = title,
                selected = selected,
                color = fg,
                style = IpodTypography.mediaTitle,
            )
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    color = subFg,
                    style = IpodTypography.mediaSubtitle,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (selected) {
            Icon(
                imageVector = IpodIcons.ChevronRight,
                contentDescription = null,
                tint = fg,
                modifier = Modifier.size(24.dp),
            )
        } else if (playing) {
            Icon(
                imageVector = IpodIcons.Volume,
                contentDescription = "正在播放",
                tint = fg,
                modifier = Modifier.size(16.dp),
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
    itemStart < viewportStart -> itemStart - viewportStart
    itemEnd > viewportEnd -> itemEnd - viewportEnd
    else -> 0f
}

suspend fun LazyListState.jumpToSelectedIfHidden(index: Int) {
    if (index < 0) return
    val visible = layoutInfo.visibleItemsInfo
    val item = visible.firstOrNull { it.index == index }
    if (item != null) {
        val delta = nearestEdgeScrollDeltaPx(
            itemStart = item.offset.toFloat(),
            itemEnd = (item.offset + item.size).toFloat(),
            viewportStart = layoutInfo.viewportStartOffset.toFloat(),
            viewportEnd = layoutInfo.viewportEndOffset.toFloat(),
        )
        if (delta != 0f) dispatchRawDelta(delta)
        return
    }
    // Off-screen targets have no measured height yet. Align above-targets to the
    // start; for below-targets first materialize, then nearest-edge correction above
    // applies on the next selection pass. This never intentionally jumps a partially
    // visible row back to the top.
    scrollToItem(index)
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
    LaunchedEffect(selectedIndex, labels) {
        onSelectedId(labels.getOrNull(selectedIndex))
    }
    IpodMenuTarget(
        enabled = wheelEnabled,
        onStep = { delta ->
            wheelStepIfUnlocked(overlayOpen, delta) {
                onSelectedId(labels.getOrNull(stepSelection(enabled, selectedIndex, it)))
            }
        },
        onActivate = {
            wheelActivateIfUnlocked(overlayOpen) {
                if (selectedIndex in labels.indices && enabled.getOrElse(selectedIndex) { false }) {
                    onActivate(selectedIndex)
                }
            }
        },
        onLocalBack = { wheelLocalBackOverlay(overlayOpen, onDismissOverlay, onLocalBack) },
    )
    Column(modifier.fillMaxSize()) {
        IpodStatusBar(title = title, playing = playing)
        LazyColumn(Modifier.fillMaxSize()) {
            itemsIndexed(labels, key = { _, label -> label }) { index, label ->
                IpodMenuRow(
                    label = label,
                    selected = index == selectedIndex,
                    enabled = enabled.getOrElse(index) { true },
                    centered = true,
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
) {
    val labels = ipodTrackOptionLabels(downloaded)
    var selectedId by rememberSaveable { mutableStateOf<String?>(labels.firstOrNull()) }
    IpodOptionsList(
        title = IpodMenuTree.OPTIONS_TITLE,
        labels = labels,
        playing = playing,
        selectedId = selectedId,
        onSelectedId = { selectedId = it },
        overlayOpen = overlayOpen,
        onDismissOverlay = onDismissOverlay,
        onActivate = { index ->
            when (labels.getOrNull(index)) {
                IpodMenuTree.DOWNLOAD_TITLE -> onDownload()
                IpodMenuTree.DELETE_DOWNLOAD_TITLE -> onDelete()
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

@Composable
fun IpodSplitPane(
    split: Boolean,
    left: @Composable () -> Unit,
    preview: @Composable () -> Unit,
    modifier: Modifier = Modifier,
) {
    val lcd = LocalIpodColors.current
    val fraction = remember { Animatable(if (split) 0.5f else 1f) }
    LaunchedEffect(split) {
        fraction.animateTo(
            if (split) 0.5f else 1f,
            tween(IPOD_SPLIT_ANIMATION_MS, easing = IpodCssEase),
        )
    }
    Box(modifier.fillMaxSize()) {
        if (fraction.value < 0.995f) {
            Box(
                Modifier
                    .align(Alignment.CenterEnd)
                    .fillMaxHeight()
                    .fillMaxWidth(0.5f),
            ) {
                preview()
            }
        }
        Box(
            Modifier
                .align(Alignment.CenterStart)
                .fillMaxHeight()
                .fillMaxWidth(fraction.value)
                .zIndex(1f)
                .background(lcd.background)
                .drawWithContent {
                    drawContent()
                    if (fraction.value < 0.995f) {
                        val w = IpodSplitPreviewShadowWidth.toPx()
                        drawRect(
                            brush = Brush.horizontalGradient(
                                colorStops = IpodSplitPreviewShadowStops,
                                startX = size.width,
                                endX = size.width + w,
                            ),
                            topLeft = Offset(size.width, 0f),
                            size = Size(w, size.height),
                        )
                    }
                },
        ) {
            left()
        }
    }
}

/** Outward half of tannerv `box-shadow: 0 0 24px black`. */
internal val IpodSplitPreviewShadowStops: Array<Pair<Float, Color>> = arrayOf(
    0f to Color.Black.copy(alpha = 0.85f),
    0.25f to Color.Black.copy(alpha = 0.45f),
    0.55f to Color.Black.copy(alpha = 0.18f),
    1f to Color.Transparent,
)

@Composable
fun IpodKenBurnsPreview(
    coverUrl: String?,
    modifier: Modifier = Modifier,
    visible: Boolean = true,
    coverUrls: List<String> = listOfNotNull(coverUrl),
) {
    val lcd = LocalIpodColors.current
    val urls = coverUrls.filter { it.isNotBlank() }.distinct()
    var stack by remember { mutableStateOf(urls) }
    var transitioning by remember { mutableStateOf(false) }
    val outgoingFade = remember { Animatable(1f) }
    LaunchedEffect(urls) {
        stack = urls
        transitioning = false
        outgoingFade.snapTo(1f)
    }
    LaunchedEffect(visible, stack) {
        if (!visible || stack.size < 2) return@LaunchedEffect
        while (stack.size >= 2) {
            delay(5_000)
            transitioning = true
            outgoingFade.snapTo(1f)
            outgoingFade.animateTo(0f, tween(2_000))
            val current = stack
            stack = current.drop(1) + current.first()
            transitioning = false
        }
    }
    Box(modifier.fillMaxSize().background(lcd.background)) {
        val front = stack.firstOrNull()
        val next = stack.getOrNull(1)
        if (next != null) {
            // Incoming artwork is revealed underneath and starts its one-way 20 s pan
            // as soon as the outgoing fade begins.
            key(next) {
                KenBurnsFrame(url = next, alpha = 1f, pan = transitioning)
            }
        }
        if (front != null) {
            key(front) {
                KenBurnsFrame(
                    url = front,
                    alpha = if (transitioning) outgoingFade.value else 1f,
                    pan = true,
                )
            }
        }
    }
}

/** Height-filling square, right-aligned. Pan holds at the end instead of snapping home. */
@Composable
private fun KenBurnsFrame(url: String?, alpha: Float, pan: Boolean) {
    val shift = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    var panJob by remember { mutableStateOf<Job?>(null) }
    LaunchedEffect(pan) {
        // The upstream CSS animation continues after the 2 s crossfade state ends;
        // do not let that boolean flip cancel the 20 s incoming pan.
        if (pan && panJob == null && shift.value == 0f) {
            panJob = scope.launch {
                shift.animateTo(0.10f, tween(20_000, easing = LinearEasing))
            }
        }
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val side = kenBurnsSquareSide(maxHeight)
        Box(
            Modifier
                .align(Alignment.CenterEnd)
                .requiredSize(side)
                .graphicsLayer {
                    translationX = size.width * shift.value
                    this.alpha = alpha
                    clip = false
                },
        ) {
            CoverImage(
                url = url,
                modifier = Modifier.fillMaxSize(),
                steps = 0,
                shape = RectangleShape,
                contentDescription = null,
                showBorder = false,
            )
        }
    }
}

internal const val IPOD_PREVIEW_DEBOUNCE_MS = 750L
internal const val IPOD_SPLIT_ANIMATION_MS = 350
/** CSS default `ease`: cubic-bezier(0.25, 0.1, 0.25, 1), not linear. */
internal val IpodCssEase = CubicBezierEasing(0.25f, 0.1f, 0.25f, 1f)

/** Debounced sticky split-preview value: options without a preview leave the prior one intact. */
@Composable
internal fun <T> rememberDebouncedPreview(
    value: T,
    hasPreview: (T) -> Boolean = { true },
): T? {
    var shown by remember { mutableStateOf<T?>(null) }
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
) {
    val shown = rememberDebouncedPreview(Triple(icon, label, value))
    val shownIcon = shown?.first ?: icon
    val shownLabel = shown?.second ?: label
    val shownValue = shown?.third ?: value
    Box(
        modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    listOf(Color(0xFFB1B5C0), Color(0xFF686E7A)),
                ),
            )
            .padding(12.dp),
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
                    maxLines = 2,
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

