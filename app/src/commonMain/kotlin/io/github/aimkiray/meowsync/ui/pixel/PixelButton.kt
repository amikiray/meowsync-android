package io.github.aimkiray.meowsync.ui.pixel

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.material3.Text
import io.github.aimkiray.meowsync.ui.ipod.IpodLcdFontFamily
import io.github.aimkiray.meowsync.ui.ipod.IpodTypography
import io.github.aimkiray.meowsync.ui.ipod.LocalIpodColors
import io.github.aimkiray.meowsync.ui.ipod.isIpodChrome

/**
 * DESIGN.md §5.1–5.3/5.12/5.16 按钮族。
 * 按压：Filled/Danger 平移落影（方案 A），Outline 反色（方案 B），Ghost 字变主色。
 */

enum class PixelButtonSize { Huge, Large, Medium, Small }
enum class PixelButtonVariant { Filled, Outline, Ghost, Danger }

private fun PixelButtonSize.height(): Dp = when (this) {
    PixelButtonSize.Huge -> 56.dp
    PixelButtonSize.Large -> 48.dp
    PixelButtonSize.Medium -> 40.dp
    PixelButtonSize.Small -> 32.dp
}

private fun PixelButtonSize.horizontalPadding(): Dp = when (this) {
    PixelButtonSize.Huge -> 24.dp
    PixelButtonSize.Large -> 20.dp
    PixelButtonSize.Medium -> 16.dp
    PixelButtonSize.Small -> 12.dp
}

/** §5.1 CTA 阶梯按钮。Filled idle = 主色底 + 4dp 硬投影。 */
@Composable
fun PixelButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: PixelButtonSize = PixelButtonSize.Medium,
    variant: PixelButtonVariant = PixelButtonVariant.Filled,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    contentDescription: String? = null,
    /** 扁平化：去掉落影与按压平移（Filled 默认 4dp 硬投影+按下 4dp 位移）。 */
    flat: Boolean = false,
    /** 内层帧是否撑满 `modifier` 给定宽度——weight/fillMaxWidth 等宽按钮行场景传 true；默认 false = 帧包内容居中。不传宽度约束的 modifier 下会把帧撑到父级可用宽——仅配合 weight/fillMaxWidth 使用。 */
    fillWidth: Boolean = false,
    /** 绑定/选中态（F-02）：Ghost→fg=`pxPrimary`；Outline→idle 时 fg+borderColor=
     * `pxPrimary`（pressed 反底仍保 `pxOnPrimary`）；Filled/Danger 已在 accent 色、忽略。 */
    active: Boolean = false,
) {
    if (isIpodChrome()) {
        IpodButton(
            label = label,
            onClick = onClick,
            modifier = modifier,
            size = size,
            variant = variant,
            icon = icon,
            enabled = enabled,
            contentDescription = contentDescription,
            fillWidth = fillWidth,
            active = active,
        )
        return
    }
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val shape = PixelCornerShape(steps = 2, step = 2.dp)
    // v4 §0#11：按压平移与 pixelShadow/pixelFrame 影偏移同闸——softChrome
    // 时收敛 2dp 保「落到影位」语义；无包/暗包原值零变化
    val softChrome = LocalPixelDecor.current.softChrome
    val translatePx = with(LocalDensity.current) { (if (softChrome) 2.dp else 4.dp).toPx() }

    // 配色/投影状态表（§5.1）
    val bg: Color
    val fg: Color
    val borderColor: Color
    val borderWidth: Dp
    val shadow: Boolean
    when {
        !enabled -> {
            bg = PixelColors.pxSurfaceHi
            fg = PixelColors.pxTextDim
            borderColor = PixelColors.pxTextDim
            borderWidth = 2.dp
            shadow = false
        }

        variant == PixelButtonVariant.Filled -> {
            bg = PixelColors.pxPrimary
            fg = PixelColors.pxOnPrimary
            borderColor = PixelColors.pxOnPrimary
            borderWidth = 0.dp
            shadow = !pressed && !flat // 落影：按下即消失
        }

        // F-02 危险确认：`pxError` 底 + `pxOnPrimary` 字（双板 accent-on 适配色），
        // 落影与按压平移同 Filled
        variant == PixelButtonVariant.Danger -> {
            bg = PixelColors.pxError
            fg = PixelColors.pxOnPrimary
            borderColor = PixelColors.pxOnPrimary
            borderWidth = 0.dp
            shadow = !pressed && !flat
        }

        variant == PixelButtonVariant.Outline -> {
            if (pressed) {
                bg = PixelColors.pxPrimary
                fg = PixelColors.pxOnPrimary
                borderColor = PixelColors.pxPrimary
            } else {
                bg = PixelColors.pxSurface
                // F-02 active：idle 字+描边钉主色（pressed 反底仍保 pxOnPrimary 可读）
                fg = if (active) PixelColors.pxPrimary else PixelColors.pxText
                borderColor = if (active) PixelColors.pxPrimary else PixelColors.pxBorder
            }
            borderWidth = 2.dp
            shadow = false
        }

        else -> { // Ghost
            bg = Color.Transparent
            // F-02 active：绑定态 fg 钉 `pxPrimary`（pressed 原本同值，idle 与 pressed 同）
            fg = if (active || pressed) PixelColors.pxPrimary else PixelColors.pxText
            borderColor = Color.Transparent
            borderWidth = 0.dp
            shadow = false
        }
    }

    // F-02：Danger 按压平移落影同 Filled
    val translate = pressed && enabled && !flat &&
        (variant == PixelButtonVariant.Filled || variant == PixelButtonVariant.Danger)
    Box(
        modifier
            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
            )
            .semantics { this.contentDescription = contentDescription ?: label },
        contentAlignment = Alignment.Center,
    ) {
        Row(
            modifier = Modifier
                .then(if (fillWidth) Modifier.fillMaxWidth() else Modifier)
                .graphicsLayer {
                    if (translate) {
                        translationX = translatePx
                        translationY = translatePx
                    }
                }
                .height(size.height())
                .pixelFrame(
                    shape = shape,
                    backgroundColor = bg,
                    borderColor = borderColor,
                    borderWidth = borderWidth,
                    shadowColor = if (shadow) PixelColors.pxShadow else null,
                )
                .padding(horizontal = size.horizontalPadding()),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (icon != null && size != PixelButtonSize.Small) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = fg,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(Modifier.width(8.dp))
            }
            PixelText(
                text = label,
                style = if (size == PixelButtonSize.Small) {
                    PixelTypography.caption
                } else {
                    PixelTypography.body
                },
                color = fg,
                maxLines = 1,
            )
        }
    }
}

/**
 * §5.2 图标按钮：boxed = `pxSurface` 底 `1dp pxBorder` 切角框；
 * `active`（toggle 态）= `pxPrimary` 描边+图标+`pxPrimary@18%` 底；
 * `elevated`（默认 `size >= 56.dp`）带硬投影，按压落影（`softChrome` 收敛 2dp，默认 4dp）。
 */
internal fun pixelIconButtonPressOffsetDp(
    pressed: Boolean,
    enabled: Boolean,
    boxed: Boolean,
    elevated: Boolean,
    softChrome: Boolean,
): Dp = if (pressed && enabled && boxed && elevated) {
    if (softChrome) 2.dp else 4.dp
} else {
    0.dp
}

@Composable
fun PixelIconButton(
    icon: ImageVector,
    onClick: () -> Unit,
    contentDescription: String,
    modifier: Modifier = Modifier,
    size: Dp = 48.dp,
    active: Boolean = false,
    boxed: Boolean = true,
    enabled: Boolean = true,
    /** 图标位附加修饰（缓冲态自旋等——`graphicsLayer` 旋转由调用方喂入） */
    iconModifier: Modifier = Modifier,
    elevated: Boolean = size >= 56.dp,
) {
    if (isIpodChrome()) {
        val lcd = LocalIpodColors.current
        val iconTint = when {
            !enabled -> lcd.textSecondary
            active -> lcd.selectedBottom
            else -> LocalContentColor.current
        }
        Box(
            modifier
                .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    enabled = enabled,
                    role = Role.Button,
                    onClick = onClick,
                )
                .semantics {
                    this.contentDescription = contentDescription
                    if (active) this.selected = true
                },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = io.github.aimkiray.meowsync.ui.ipod.chromeIcon(icon),
                contentDescription = null,
                tint = iconTint,
                modifier = Modifier
                    .size(if (size >= 56.dp) 28.dp else 20.dp)
                    .then(iconModifier),
            )
        }
        return
    }
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val softChrome = LocalPixelDecor.current.softChrome
    val translatePx = with(LocalDensity.current) {
        pixelIconButtonPressOffsetDp(
            pressed = pressed,
            enabled = enabled,
            boxed = boxed,
            elevated = elevated,
            softChrome = softChrome,
        ).toPx()
    }
    val bigButton = size >= 56.dp

    val iconTint = when {
        !enabled -> PixelColors.pxTextDim
        active -> PixelColors.pxPrimary
        !boxed && pressed -> PixelColors.pxPrimary
        else -> PixelColors.pxText
    }
    val bg = when {
        !boxed -> Color.Transparent
        active -> PixelColors.pxPrimary.copy(alpha = 0.18f)
        else -> PixelColors.pxSurface
    }
    val borderColor = when {
        !boxed -> Color.Transparent
        active -> PixelColors.pxPrimary
        else -> PixelColors.pxBorder
    }

    Box(
        modifier
            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
            )
            .semantics {
                this.contentDescription = contentDescription
                if (active) this.selected = true
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .graphicsLayer {
                    if (translatePx > 0f) {
                        translationX = translatePx
                        translationY = translatePx
                    }
                }
                .size(size)
                .pixelFrame(
                    shape = PixelCornerShape(steps = 2, step = if (bigButton) 2.dp else 1.dp),
                    backgroundColor = bg,
                    borderColor = borderColor,
                    borderWidth = if (boxed) (if (bigButton) 2.dp else 1.dp) else 0.dp,
                    shadowColor = if (elevated && boxed && !pressed && enabled) {
                        PixelColors.pxShadow
                    } else {
                        null
                    },
                ),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = iconTint,
                modifier = Modifier
                    .size(if (size >= 56.dp) 28.dp else 20.dp)
                    .then(iconModifier),
            )
        }
    }
}

/**
 * §5.3 特性 chip：24dp 高小切角徽标；`onClick` 非空才可点（触控垫 48）。
 * 展示态：`pxSurfaceHi` 底 `pxTextDim`；选中：`pxPrimary` 底 `pxOnPrimary`。
 */
@Composable
fun PixelChip(
    label: String,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    selected: Boolean = false,
    onClick: (() -> Unit)? = null,
    enabled: Boolean = true,
    /** 触控垫高度：默认 48dp；标签云等场景可降到 24.dp 让视觉行距=列距。 */
    minHeight: Dp = 48.dp,
) {
    if (isIpodChrome()) {
        val lcd = LocalIpodColors.current
        val interactive = onClick != null
        val fg = when {
            selected -> if (interactive && !enabled) lcd.selectedForeground.copy(alpha = 0.6f) else lcd.selectedForeground
            interactive && !enabled -> lcd.textSecondary
            else -> lcd.text
        }
        Box(
            modifier
                .then(if (interactive) Modifier.sizeIn(minWidth = 48.dp, minHeight = minHeight) else Modifier)
                .then(
                    if (onClick != null) {
                        Modifier.clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            enabled = enabled,
                            role = Role.Button,
                            onClick = onClick,
                        )
                    } else {
                        Modifier
                    },
                )
                .then(
                    if (interactive || selected) {
                        Modifier.semantics { this.selected = selected }
                    } else {
                        Modifier
                    },
                )
                .then(if (selected) Modifier.background(lcd.selectedBrush) else Modifier),
            contentAlignment = Alignment.Center,
        ) {
            Row(
                modifier = Modifier.height(24.dp).padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                icon?.let {
                    Icon(
                        imageVector = io.github.aimkiray.meowsync.ui.ipod.chromeIcon(it),
                        contentDescription = null,
                        tint = fg,
                        modifier = Modifier.size(12.dp),
                    )
                    Spacer(Modifier.width(4.dp))
                }
                PixelText(
                    text = label,
                    style = IpodTypography.caption,
                    color = fg,
                    maxLines = 1,
                )
            }
        }
        return
    }
    val interactive = onClick != null
    val clickable = interactive && enabled
    val clickMod = if (onClick != null) {
        Modifier.clickable(
            interactionSource = remember { MutableInteractionSource() },
            indication = null,
            enabled = enabled,
            role = Role.Button,
            onClick = onClick,
        )
    } else {
        Modifier
    }
    Box(
        modifier
            .then(if (interactive) Modifier.sizeIn(minWidth = 48.dp, minHeight = minHeight) else Modifier)
            .then(clickMod)
            .then(
                if (interactive || selected) {
                    Modifier.semantics { this.selected = selected }
                } else {
                    Modifier
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            modifier = Modifier
                .height(24.dp)
                .pixelFrame(
                    shape = PixelCornerShape(steps = 2, step = 1.dp),
                    backgroundColor = when {
                        selected -> PixelColors.pxPrimary
                        clickable -> PixelColors.pxSurface
                        else -> PixelColors.pxSurfaceHi
                    },
                    borderColor = when {
                        selected -> PixelColors.pxPrimary
                        else -> PixelColors.pxBorder
                    },
                    borderWidth = 1.dp,
                )
                .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            icon?.let {
                Icon(
                    imageVector = it,
                    contentDescription = null,
                    tint = if (selected) PixelColors.pxOnPrimary else PixelColors.pxTextDim,
                    modifier = Modifier.size(12.dp),
                )
                Spacer(Modifier.width(4.dp))
            }
            PixelText(
                text = label,
                style = PixelTypography.chip,
                color = when {
                    selected -> PixelColors.pxOnPrimary
                    clickable -> PixelColors.pxText
                    else -> PixelColors.pxTextDim
                },
                maxLines = 1,
            )
        }
    }
}

/**
 * §5.12 徽标：1dp 同色描边+字 + `color@12%` 底。
 * VIP/HTTP/来源徽标统一入口。
 */
@Composable
fun PixelBadge(
    label: String,
    modifier: Modifier = Modifier,
    color: Color = PixelColors.pxWarn,
) {
    val badgeColor = chromeColor(color)
    if (isIpodChrome()) {
        Box(modifier.padding(horizontal = 2.dp, vertical = 1.dp)) {
            PixelText(
                text = label,
                style = PixelTypography.chip,
                color = badgeColor,
                maxLines = 1,
                modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
            )
        }
        return
    }
    Box(
        modifier.pixelFrame(
            shape = PixelCornerShape(steps = 2, step = 1.dp),
            backgroundColor = badgeColor.copy(alpha = 0.12f),
            borderColor = badgeColor,
            borderWidth = 1.dp,
        ),
    ) {
        PixelText(
            text = label,
            style = PixelTypography.chip,
            color = badgeColor,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
        )
    }
}

/**
 * §5.16 分段选择器：一整条 2dp 框内填色块切换（游戏机风）。
 * 选中段 = `pxPrimary` 底 `pxOnPrimary`；未选 = `pxTextDim`。
 * F-05 三层结构：视觉带 36dp（clip 收切角 + 描边置顶重描）+ matchParentSize
 * 触控层 ≥48dp（`Role.Tab` + `contentDescription`/`selected` 语义）。
 */
@Composable
fun PixelSegmented(
    options: List<String>,
    selected: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (isIpodChrome()) {
        val lcd = LocalIpodColors.current
        Row(
            modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            options.forEachIndexed { index, option ->
                val isSel = index == selected
                Box(
                    Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .then(if (isSel) Modifier.background(lcd.selectedBrush) else Modifier)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            role = Role.Tab,
                            onClick = { onSelect(index) },
                        )
                        .semantics { this.selected = isSel },
                    contentAlignment = Alignment.Center,
                ) {
                    PixelText(
                        text = option,
                        style = PixelTypography.body,
                        color = if (isSel) lcd.selectedForeground else lcd.textSecondary,
                        maxLines = 1,
                    )
                }
            }
        }
        return
    }
    val borderColor = PixelColors.pxBorder
    val selColor = PixelColors.pxPrimary
    val shape = PixelCornerShape(steps = 2, step = 2.dp)
    Box(
        modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp),
        contentAlignment = Alignment.Center,
    ) {
        // ① 视觉带 36dp：帧底 + 段间分隔 + 选中色块（clip 收切角——首/末段
        // 选中色块外缘削成阶梯，不刺出框外；描边由层②单次绘制，语义由层③承载）
        Row(
            Modifier
                .fillMaxWidth()
                .height(36.dp)
                .clearAndSetSemantics {}
                .pixelFrame(
                    shape = shape,
                    backgroundColor = PixelColors.pxSurface,
                    borderColor = borderColor,
                    borderWidth = 0.dp,
                )
                .clip(shape),
        ) {
            options.forEachIndexed { index, option ->
                if (index > 0) {
                    Spacer(
                        Modifier
                            .width(2.dp)
                            .fillMaxHeight()
                            .drawBehind { drawRect(borderColor, size = size) },
                    )
                }
                val isSel = index == selected
                Box(
                    Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .drawBehind {
                            if (isSel) drawRect(selColor, size = size)
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    PixelText(
                        text = option,
                        style = PixelTypography.body,
                        color = if (isSel) PixelColors.pxOnPrimary else PixelColors.pxTextDim,
                        maxLines = 1,
                    )
                }
            }
        }
        // ② 描边置顶：选中色块盖住内半幅描边后重描闭合（同 F-01 面板机制）
        Spacer(
            Modifier
                .fillMaxWidth()
                .height(36.dp)
                .pixelBorder(2.dp, borderColor, shape),
        )
        // ③ 触控层 ≥48dp：weight+2dp 分隔占位与视觉段逐一对齐（命中点不偏移）；
        // 段文字在视觉层，本层以 cd+selected 语义补 TalkBack 标签
        Row(Modifier.matchParentSize()) {
            options.forEachIndexed { index, option ->
                if (index > 0) {
                    Spacer(Modifier.width(2.dp).fillMaxHeight())
                }
                val isSel = index == selected
                Box(
                    Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            role = Role.Tab,
                            onClick = { onSelect(index) },
                        )
                        .semantics {
                            contentDescription = option
                            this.selected = isSel
                        },
                )
            }
        }
    }
}

/** Medium fillWidth 3-up LCD rows drop the 20 dp icon so CJK labels fit. */
internal fun ipodButtonShowsIcon(
    hasIcon: Boolean,
    size: PixelButtonSize,
    fillWidth: Boolean,
): Boolean = hasIcon &&
    size != PixelButtonSize.Small &&
    !(size == PixelButtonSize.Medium && fillWidth)

internal fun ipodButtonHorizontalPadding(
    size: PixelButtonSize,
    fillWidth: Boolean,
): Dp = when {
    size == PixelButtonSize.Small -> 12.dp
    size == PixelButtonSize.Medium && fillWidth -> 8.dp
    else -> 16.dp
}

@Composable
private fun IpodButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier,
    size: PixelButtonSize,
    variant: PixelButtonVariant,
    icon: ImageVector?,
    enabled: Boolean,
    contentDescription: String?,
    fillWidth: Boolean,
    active: Boolean,
) {
    val lcd = LocalIpodColors.current
    val resolvedIcon = if (ipodButtonShowsIcon(icon != null, size, fillWidth)) icon else null
    val hPad = ipodButtonHorizontalPadding(size, fillWidth)
    val filled = variant == PixelButtonVariant.Filled || variant == PixelButtonVariant.Danger
    val fg = when {
        !enabled -> lcd.textSecondary
        filled -> lcd.selectedForeground
        variant == PixelButtonVariant.Ghost && (active) -> lcd.selectedBottom
        else -> lcd.text
    }
    val bgMod = when {
        !enabled -> Modifier.background(lcd.surface)
        variant == PixelButtonVariant.Danger -> Modifier.background(lcd.error)
        filled -> Modifier.background(lcd.selectedBrush)
        variant == PixelButtonVariant.Outline -> Modifier.drawBehind {
            val stroke = 1.dp.toPx()
            drawRect(lcd.divider, size = androidx.compose.ui.geometry.Size(this.size.width, stroke))
            drawRect(
                lcd.divider,
                topLeft = androidx.compose.ui.geometry.Offset(0f, this.size.height - stroke),
                size = androidx.compose.ui.geometry.Size(this.size.width, stroke),
            )
            drawRect(lcd.divider, size = androidx.compose.ui.geometry.Size(stroke, this.size.height))
            drawRect(
                lcd.divider,
                topLeft = androidx.compose.ui.geometry.Offset(this.size.width - stroke, 0f),
                size = androidx.compose.ui.geometry.Size(stroke, this.size.height),
            )
        }
        else -> Modifier
    }
    Box(
        modifier
            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
            )
            .semantics { this.contentDescription = contentDescription ?: label },
        contentAlignment = Alignment.Center,
    ) {
        Row(
            modifier = Modifier
                .then(if (fillWidth) Modifier.fillMaxWidth() else Modifier)
                .heightIn(min = if (size == PixelButtonSize.Small) 32.dp else 48.dp)
                .then(bgMod)
                .padding(horizontal = hPad, vertical = 10.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (resolvedIcon != null) {
                Icon(
                    imageVector = io.github.aimkiray.meowsync.ui.ipod.chromeIcon(resolvedIcon),
                    contentDescription = null,
                    tint = fg,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(Modifier.width(8.dp))
            }
            Text(
                text = label,
                style = if (size == PixelButtonSize.Small) IpodTypography.caption else IpodTypography.body,
                color = fg,
                fontFamily = IpodLcdFontFamily,
                maxLines = 1,
            )
        }
    }
}
