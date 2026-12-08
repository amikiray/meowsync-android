package io.github.aimkiray.meowsync.ui.pixel

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetState
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.backhandler.BackHandler
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.github.aimkiray.meowsync.ui.ipod.IpodColors
import io.github.aimkiray.meowsync.ui.ipod.IpodLcdFontFamily
import io.github.aimkiray.meowsync.ui.ipod.IpodLcdOverlay
import io.github.aimkiray.meowsync.ui.ipod.IpodMenuTarget
import io.github.aimkiray.meowsync.ui.ipod.IpodOverlayActionButton
import io.github.aimkiray.meowsync.ui.ipod.IpodTypography
import io.github.aimkiray.meowsync.ui.ipod.LocalIpodColors
import io.github.aimkiray.meowsync.ui.ipod.LocalIpodDestinationActive
import io.github.aimkiray.meowsync.ui.ipod.LocalIpodLcdOverlayHost
import io.github.aimkiray.meowsync.ui.ipod.isIpodChrome
import io.github.aimkiray.meowsync.ui.ipod.rememberLiveSelectionIndex

/**
 * DESIGN.md §4.3/5.10 弹层：BottomSheet（M3 行为壳 + 像素换皮）与
 * DOS 标题栏 Dialog。
 */

/**
 * §5.10 底弹层：顶部 `steps=3` 阶梯切角、`pxSurfaceHi` 底、
 * 顶边 `2dp pxBorderHi` 亮线、拖柄=24×4 像素块、scrim 62%。
 * drag/手势/焦点行为全继承 `ModalBottomSheet`。
 * 默认全展开（skipPartiallyExpanded=true，长内容不再半屏截断）；
 * 内容统一 `platformNavBottomPadding()`，调用方不得再加。
 *（事实：M3 1.4.0 `ModalBottomSheet` 默认 `contentWindowInsets =
 * safeDrawing.only(Top+Bottom)` 已施加并消费底部 inset，本层
 * `platformNavBottomPadding` 在默认参数下为零增量兜底——内部经
 * `windowInsetsPadding` 保留 consumed-insets 抵扣，截顶只收 iOS
 * home 手势条区视觉死带，不影响已消费路径。）
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalComposeUiApi::class)
@Composable
fun PixelBottomSheet(
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    sheetState: SheetState? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val ipod = isIpodChrome()
    if (ipod && LocalIpodLcdOverlayHost.current != null) {
        val lcd = LocalIpodColors.current
        IpodLcdOverlay {
            BackHandler(enabled = LocalIpodDestinationActive.current) { onDismiss() }
            IpodMenuTarget(
                itemCount = 0,
                onStep = {},
                onActivate = {},
                onLocalBack = {
                    onDismiss()
                    true
                },
            )
            BoxWithConstraints(
                Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.42f))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = onDismiss,
                    ),
            ) {
                val sheetShape = RoundedCornerShape(topStart = 8.dp, topEnd = 8.dp)
                Column(
                    modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .heightIn(max = maxHeight * 0.90f)
                        .clip(sheetShape)
                        .background(lcd.surface)
                        .pointerInput(Unit) { detectTapGestures {} },
                ) {
                    Spacer(
                        Modifier
                            .fillMaxWidth()
                            .height(1.dp)
                            .background(lcd.divider),
                    )
                    Column(Modifier.fillMaxWidth()) {
                        content()
                    }
                }
            }
        }
        return
    }
    val resolvedSheetState = sheetState ?: rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val lcd = if (ipod) LocalIpodColors.current else null
    val hiBorder = if (ipod) lcd!!.divider else PixelColors.pxBorderHi
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        modifier = modifier,
        sheetState = resolvedSheetState,
        shape = if (ipod) {
            RoundedCornerShape(topStart = 8.dp, topEnd = 8.dp)
        } else {
            PixelTopCornerShape(steps = 3, step = 2.dp)
        },
        containerColor = lcd?.surface ?: PixelColors.pxSurfaceHi,
        scrimColor = if (ipod) Color.Black.copy(alpha = 0.45f) else PixelColors.pxScrim,
        dragHandle = {
            Box(Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 2.dp)) {
                Spacer(
                    Modifier
                        .size(24.dp, 4.dp)
                        .align(Alignment.Center)
                        .drawBehind {
                            drawRect(hiBorder, size = Size(size.width, size.height))
                        },
                )
            }
        },
    ) {
        // 顶边亮线（上边光）——贴内容区顶部
        Spacer(
            Modifier
                .fillMaxWidth()
                .height(2.dp)
                .drawBehind {
                    drawRect(hiBorder, size = Size(size.width, size.height))
                },
        )
        Column(Modifier.fillMaxWidth().platformNavBottomPadding()) { content() }
    }
}

/**
 * §4.3/5.10 DOS 窗口对话框：`pxSurfaceHi` 底 `2dp pxBorder` + `4dp` 硬投影 +
 * `pxPrimary` 底 `pxOnPrimary` 字标题条；按钮区右对齐 Filled 确认 + Ghost 取消。
 * `confirmDestructive`（F-02）：确认钮换 `Danger` 变体（`pxError` 底）、
 * 标题条 `pxError` 底——删除/清空/退出等不可逆确认用。
 * `onDismiss` = 关闭请求（scrim 点击/返回键）；`onDismissClick` = Ghost 取消按钮
 * 点击回调，缺省回落 `onDismiss`。
 */
/**
 * Initial click-wheel focus index for iPod LCD dialog action buttons (`[dismiss?, confirm?]`).
 * Destructive dialogs default focus to dismiss (`0`) to prevent accidental confirmation on Center press.
 */
internal fun ipodDialogInitialFocusIndex(
    hasDismiss: Boolean,
    hasConfirm: Boolean,
    confirmDestructive: Boolean,
): Int = when {
    hasDismiss && hasConfirm -> if (confirmDestructive) 0 else 1
    hasDismiss || hasConfirm -> 0
    else -> -1
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun PixelDialog(
    title: String,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    text: String? = null,
    icon: ImageVector? = null,
    confirmLabel: String = "确定",
    onConfirm: (() -> Unit)? = null,
    dismissLabel: String? = null,
    onDismissClick: (() -> Unit)? = null,
    /** F-02：destructive 确认语义——确认钮 `PixelButtonVariant.Danger` + 标题条 `pxError` 底。 */
    confirmDestructive: Boolean = false,
    properties: DialogProperties = DialogProperties(),
    content: (@Composable ColumnScope.() -> Unit)? = null,
) {
    if (isIpodChrome() && LocalIpodLcdOverlayHost.current != null) {
        val hasDismiss = dismissLabel != null
        val hasConfirm = onConfirm != null
        val buttonCount = (if (hasDismiss) 1 else 0) + (if (hasConfirm) 1 else 0)
        var focusedIndex by remember(hasDismiss, hasConfirm, confirmDestructive) {
            mutableIntStateOf(
                ipodDialogInitialFocusIndex(
                    hasDismiss = hasDismiss,
                    hasConfirm = hasConfirm,
                    confirmDestructive = confirmDestructive,
                ),
            )
        }
        val liveFocus = rememberLiveSelectionIndex(focusedIndex)
        IpodLcdOverlay {
            BackHandler(enabled = LocalIpodDestinationActive.current) {
                if (properties.dismissOnBackPress) onDismiss()
            }
            IpodMenuTarget(
                itemCount = buttonCount,
                onStep = { delta ->
                    if (buttonCount > 0) {
                        focusedIndex = liveFocus.stepClamped(buttonCount, delta)
                    }
                },
                onActivate = {
                    val idx = liveFocus.current
                    when {
                        hasDismiss && hasConfirm -> when (idx) {
                            0 -> (onDismissClick ?: onDismiss).invoke()
                            1 -> onConfirm.invoke()
                        }
                        hasDismiss && idx == 0 -> (onDismissClick ?: onDismiss).invoke()
                        hasConfirm && idx == 0 -> onConfirm.invoke()
                    }
                },
                onLocalBack = {
                    if (properties.dismissOnBackPress) onDismiss()
                    true
                },
            )
            Box(
                Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.42f))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                    ) {
                        if (properties.dismissOnClickOutside) onDismiss()
                    },
                contentAlignment = Alignment.Center,
            ) {
                val lcd = LocalIpodColors.current
                val panelShape = RoundedCornerShape(6.dp)
                val headerFg = if (confirmDestructive) {
                    ipodDestructiveHeaderForeground(lcd)
                } else {
                    lcd.text
                }
                Column(
                    modifier
                        .align(Alignment.Center)
                        .padding(horizontal = 10.dp, vertical = 8.dp)
                        .widthIn(min = 220.dp, max = 310.dp)
                        .clip(panelShape)
                        .background(lcd.surface)
                        .border(1.dp, lcd.divider, panelShape)
                        .pointerInput(Unit) { detectTapGestures {} },
                ) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .then(
                                if (confirmDestructive) {
                                    Modifier.background(lcd.error)
                                } else {
                                    Modifier.background(lcd.headerBrush)
                                },
                            )
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        icon?.let {
                            Icon(
                                imageVector = io.github.aimkiray.meowsync.ui.ipod.chromeIcon(it),
                                contentDescription = null,
                                tint = headerFg,
                                modifier = Modifier.size(14.dp),
                            )
                            Spacer(Modifier.width(6.dp))
                        }
                        Text(
                            text = title,
                            style = IpodTypography.statusTitle,
                            color = headerFg,
                            fontFamily = IpodLcdFontFamily,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .weight(1f, fill = false)
                            .verticalScroll(rememberScrollState()),
                    ) {
                        text?.let {
                            Text(
                                text = it,
                                style = IpodTypography.bodySm,
                                color = lcd.text,
                                fontFamily = IpodLcdFontFamily,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                            )
                        }
                        content?.invoke(this)
                    }
                    if (hasDismiss || hasConfirm) {
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (hasDismiss) {
                                IpodOverlayActionButton(
                                    label = dismissLabel,
                                    focused = focusedIndex == 0,
                                    onClick = {
                                        focusedIndex = 0
                                        (onDismissClick ?: onDismiss).invoke()
                                    },
                                )
                            }
                            if (hasConfirm) {
                                val confirmIdx = if (hasDismiss) 1 else 0
                                IpodOverlayActionButton(
                                    label = confirmLabel,
                                    focused = focusedIndex == confirmIdx,
                                    destructive = confirmDestructive,
                                    primary = !confirmDestructive,
                                    onClick = {
                                        focusedIndex = confirmIdx
                                        onConfirm.invoke()
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }
        return
    }
    Dialog(onDismissRequest = onDismiss, properties = properties) {
        PixelDialogPanel(
            title = title,
            modifier = modifier,
            icon = icon,
            destructive = confirmDestructive,
            scrollableBody = true,
            actions = {
                if (dismissLabel != null) {
                    PixelButton(
                        label = dismissLabel,
                        onClick = { (onDismissClick ?: onDismiss).invoke() },
                        size = PixelButtonSize.Medium,
                        variant = PixelButtonVariant.Ghost,
                    )
                }
                if (onConfirm != null) {
                    Spacer(Modifier.width(8.dp))
                    PixelButton(
                        label = confirmLabel,
                        onClick = onConfirm,
                        size = PixelButtonSize.Medium,
                        variant = if (confirmDestructive) {
                            PixelButtonVariant.Danger
                        } else {
                            PixelButtonVariant.Filled
                        },
                    )
                }
            },
        ) {
            text?.let {
                PixelText(
                    text = it,
                    style = PixelTypography.body,
                    color = PixelColors.pxText,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                )
            }
            content?.invoke(this)
        }
    }
}

/** Reserve right+bottom window bounds for `PixelPanel(elevated = true)` hard shadow. */
internal fun pixelDialogShadowPadding(softChrome: Boolean): Dp =
    if (softChrome) 2.dp else 4.dp

/** High-contrast foreground on iPod destructive dialog title bars across light and dark LCDs. */
internal fun ipodDestructiveHeaderForeground(lcd: IpodColors): Color =
    if (lcd.error.luminance() > 0.25f) lcd.background else Color.White

/** Dialog 的可复用面板（gallery/preview 内联渲染也走它）。 */
@Composable
internal fun PixelDialogPanel(
    title: String,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    /** F-02：destructive 标题条 `pxError` 底（标题字/图标 tint 仍 `pxOnPrimary`）。 */
    destructive: Boolean = false,
    /** Bounded dialog windows enable body scrolling so actions stay reachable under IME/landscape. */
    scrollableBody: Boolean = false,
    actions: (@Composable RowScope.() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    if (isIpodChrome()) {
        val lcd = LocalIpodColors.current
        Column(
            modifier
                .widthIn(min = 280.dp)
                .background(lcd.surface)
                .border(1.dp, lcd.divider),
        ) {
            val headerFg = if (destructive) ipodDestructiveHeaderForeground(lcd) else lcd.text
            Row(
                Modifier
                    .fillMaxWidth()
                    .then(
                        if (destructive) {
                            Modifier.background(lcd.error)
                        } else {
                            Modifier.background(lcd.headerBrush)
                        },
                    )
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                icon?.let {
                    Icon(
                        imageVector = io.github.aimkiray.meowsync.ui.ipod.chromeIcon(it),
                        contentDescription = null,
                        tint = headerFg,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                }
                androidx.compose.material3.Text(
                    text = title,
                    style = IpodTypography.title,
                    color = headerFg,
                    fontFamily = IpodLcdFontFamily,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Column(
                Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .then(if (scrollableBody) Modifier.verticalScroll(rememberScrollState()) else Modifier),
            ) {
                content()
            }
            if (actions != null) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    actions()
                }
            }
        }
        return
    }
    // F-01 切角/描边闭合现稿上移至 PixelPanel 内部（内容层 clip + 顶层描边
    // 重描）——外层 Box 预留右下硬投影垫，防止 Android Dialog 窗口裁剪硬投影。
    val shadowPad = pixelDialogShadowPadding(LocalPixelDecor.current.softChrome)
    Box(modifier.padding(end = shadowPad, bottom = shadowPad)) {
        PixelPanel(
            modifier = Modifier.widthIn(min = 280.dp),
            backgroundColor = PixelColors.pxSurfaceHi,
            borderColor = PixelColors.pxBorder,
            borderWidth = 2.dp,
            steps = 2,
            step = 2.dp,
            elevated = true,
        ) {
            Column {
                // DOS 标题栏：pxPrimary 底 + pxOnPrimary 字（destructive=pxError 底）
                Row(
                    Modifier
                        .fillMaxWidth()
                        .background(
                            if (destructive) PixelColors.pxError else PixelColors.pxPrimary,
                        )
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    icon?.let {
                        Icon(
                            imageVector = it,
                            contentDescription = null,
                            tint = PixelColors.pxOnPrimary,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                    }
                    PixelText(
                        text = title,
                        style = PixelTypography.title,
                        color = PixelColors.pxOnPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Column(
                    Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .then(if (scrollableBody) Modifier.verticalScroll(rememberScrollState()) else Modifier),
                ) {
                    content()
                }
                if (actions != null) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.End,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        actions()
                    }
                }
            }
        }
    }
}
