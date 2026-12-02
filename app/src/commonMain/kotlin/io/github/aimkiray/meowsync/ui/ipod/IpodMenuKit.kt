package io.github.aimkiray.meowsync.ui.ipod

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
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
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.material3.Text
import io.github.aimkiray.meowsync.ui.components.CoverImage
import kotlin.random.Random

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
            .padding(horizontal = 5.dp)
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
            fontFamily = FontFamily.SansSerif,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Icon(
            imageVector = if (playing) IpodIcons.Play else IpodIcons.Pause,
            contentDescription = if (playing) "播放中" else "已暂停",
            tint = lcd.playbackIcon,
            modifier = Modifier.size(14.dp),
        )
        Spacer(Modifier.width(2.dp))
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
                .size(20.dp, 10.dp)
                .border(0.5.dp, Color(0xFF69696A), RectangleShape)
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
                .size(3.33.dp, 2.22.dp)
                .background(Color(0xFF69696A)),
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
            .padding(horizontal = 4.dp)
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
                modifier = Modifier.size(16.dp),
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
            .height(IpodMenuRowHeight)
            .then(ipodSelectedFill(selected, lcd))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
            )
            .padding(horizontal = 4.dp)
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
                fontFamily = FontFamily.SansSerif,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        } else if (selected) {
            Icon(
                imageVector = IpodIcons.ChevronRight,
                contentDescription = null,
                tint = fg,
                modifier = Modifier.size(16.dp),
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
            .height(IpodMediaRowHeight)
            .then(
                if (selected) {
                    ipodSelectedFill(true, lcd)
                } else {
                    Modifier.drawBehind {
                        val h = 1.dp.toPx()
                        drawRect(
                            lcd.divider,
                            topLeft = Offset(0f, size.height - h),
                            size = Size(size.width, h),
                        )
                    }
                },
            )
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
            modifier = Modifier.size(54.dp),
            steps = 0,
            shape = RectangleShape,
            contentDescription = null,
        )
        Spacer(Modifier.width(10.dp))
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
                    fontFamily = FontFamily.SansSerif,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (selected) {
            Icon(
                imageVector = if (playing) IpodIcons.Volume else IpodIcons.ChevronRight,
                contentDescription = if (playing) "正在播放" else null,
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

suspend fun LazyListState.jumpToSelectedIfHidden(index: Int) {
    if (index < 0) return
    val visible = layoutInfo.visibleItemsInfo
    val fully = visible.any {
        it.index == index &&
            it.offset >= 0 &&
            it.offset + it.size <= layoutInfo.viewportEndOffset
    }
    if (!fully) scrollToItem(index)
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
) {
    val selectedIndex = preserveSelection(labels, enabled, selectedId)
    LaunchedEffect(selectedIndex, labels) {
        onSelectedId(labels.getOrNull(selectedIndex))
    }
    IpodMenuTarget(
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
    val fraction = remember { Animatable(if (split) 0.5f else 1f) }
    LaunchedEffect(split) {
        fraction.animateTo(
            if (split) 0.5f else 1f,
            tween(300, easing = LinearEasing),
        )
    }
    Row(modifier.fillMaxSize().clipToBounds()) {
        Box(
            Modifier
                .fillMaxHeight()
                .weight(fraction.value.coerceAtLeast(0.01f)),
        ) {
            left()
        }
        if (fraction.value < 0.995f) {
            Box(
                Modifier
                    .fillMaxHeight()
                    .weight((1f - fraction.value).coerceAtLeast(0.01f)),
            ) {
                preview()
                Box(
                    Modifier
                        .fillMaxHeight()
                        .width(8.dp)
                        .align(Alignment.CenterStart)
                        .background(
                            Brush.horizontalGradient(
                                colorStops = arrayOf(
                                    0f to Color(0x52000000),
                                    0.5f to Color(0x1F000000),
                                    1f to Color(0x00000000),
                                ),
                            ),
                        ),
                )
            }
        }
    }
}

@Composable
fun IpodKenBurnsPreview(
    coverUrl: String?,
    modifier: Modifier = Modifier,
    visible: Boolean = true,
) {
    val lcd = LocalIpodColors.current
    val alignments = remember {
        listOf(
            Alignment.TopStart to Alignment.BottomEnd,
            Alignment.CenterEnd to Alignment.CenterStart,
            Alignment.TopCenter to Alignment.BottomCenter,
            Alignment.BottomCenter to Alignment.TopCenter,
            Alignment.BottomStart to Alignment.TopEnd,
            Alignment.CenterStart to Alignment.CenterEnd,
            Alignment.TopEnd to Alignment.BottomStart,
            Alignment.BottomEnd to Alignment.TopStart,
        )
    }
    var dir by remember { mutableIntStateOf(Random.nextInt(alignments.size)) }
    val progress = remember { Animatable(0f) }
    LaunchedEffect(coverUrl, visible) {
        progress.snapTo(0f)
        if (!visible || coverUrl.isNullOrBlank()) return@LaunchedEffect
        while (true) {
            progress.animateTo(1f, tween(7_000, easing = LinearEasing))
            var next = Random.nextInt(alignments.size - 1)
            if (next >= dir) next++
            dir = next
            progress.snapTo(0f)
        }
    }
    val (begin, end) = alignments[dir.coerceIn(alignments.indices)]
    Box(modifier.fillMaxSize().clipToBounds().background(lcd.background)) {
        if (coverUrl.isNullOrBlank()) {
            CoverImage(
                url = null,
                modifier = Modifier.fillMaxSize(),
                steps = 0,
                shape = RectangleShape,
                contentDescription = null,
            )
        } else {
            val t = progress.value
            CoverImage(
                url = coverUrl,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        val scale = 1f + 0.5f * t
                        scaleX = scale
                        scaleY = scale
                        val bx = alignmentBiasX(begin)
                        val by = alignmentBiasY(begin)
                        val ex = alignmentBiasX(end)
                        val ey = alignmentBiasY(end)
                        transformOrigin = TransformOrigin(
                            0.5f + (bx + (ex - bx) * t) * 0.5f,
                            0.5f + (by + (ey - by) * t) * 0.5f,
                        )
                    },
                steps = 0,
                shape = RectangleShape,
                contentDescription = null,
            )
        }
    }
}

@Composable
fun IpodSettingsPreview(
    icon: ImageVector,
    label: String,
    value: String?,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    listOf(Color(0xFF9BA7B4), Color(0xFF4C5258)),
                ),
            )
            .padding(12.dp),
    ) {
        Column(
            Modifier.align(Alignment.Center),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Icon(
                imageVector = lcdGlyph(icon),
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(64.dp),
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = label,
                color = Color.White,
                style = IpodTypography.mediaTitle,
                fontFamily = FontFamily.SansSerif,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (value != null) {
                Spacer(Modifier.height(4.dp))
                Text(
                    text = value,
                    color = Color.White.copy(alpha = 0.85f),
                    style = IpodTypography.mediaSubtitle,
                    fontFamily = FontFamily.SansSerif,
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
    Text(
        text = text,
        modifier = modifier.then(
            if (selected) {
                Modifier.basicMarquee(
                    iterations = Int.MAX_VALUE,
                    repeatDelayMillis = 2000,
                    initialDelayMillis = 1200,
                    velocity = 28.dp,
                )
            } else {
                Modifier
            },
        ),
        color = color,
        style = style,
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Bold,
        maxLines = 1,
        overflow = if (selected) TextOverflow.Clip else TextOverflow.Ellipsis,
        textAlign = textAlign,
    )
}

private fun ipodSelectedFill(selected: Boolean, lcd: IpodColors): Modifier =
    if (!selected) {
        Modifier
    } else {
        Modifier
            .background(lcd.selectedBrush)
            .drawBehind {
                val top = 1.dp.toPx()
                val bot = 1.dp.toPx()
                drawRect(lcd.selectedBorderTop, size = Size(size.width, top))
                drawRect(
                    lcd.selectedBorderBottom,
                    topLeft = Offset(0f, size.height - bot),
                    size = Size(size.width, bot),
                )
            }
    }

private fun alignmentBiasX(alignment: Alignment): Float = when (alignment) {
    Alignment.TopStart, Alignment.CenterStart, Alignment.BottomStart -> -1f
    Alignment.TopEnd, Alignment.CenterEnd, Alignment.BottomEnd -> 1f
    else -> 0f
}

private fun alignmentBiasY(alignment: Alignment): Float = when (alignment) {
    Alignment.TopStart, Alignment.TopCenter, Alignment.TopEnd -> -1f
    Alignment.BottomStart, Alignment.BottomCenter, Alignment.BottomEnd -> 1f
    else -> 0f
}
