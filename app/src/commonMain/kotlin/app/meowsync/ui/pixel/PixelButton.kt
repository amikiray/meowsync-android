package app.meowsync.ui.pixel

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.IntrinsicSize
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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * DESIGN.md §5.1–5.3/5.12/5.16 按钮族。
 * 按压：Filled 平移落影（方案 A），Outline 反色（方案 B），Ghost 字变主色。
 */

enum class PixelButtonSize { Huge, Large, Medium, Small }
enum class PixelButtonVariant { Filled, Outline, Ghost }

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
) {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val shape = PixelCornerShape(steps = 2, step = 2.dp)
    val translatePx = with(LocalDensity.current) { 4.dp.toPx() }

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

        variant == PixelButtonVariant.Outline -> {
            if (pressed) {
                bg = PixelColors.pxPrimary
                fg = PixelColors.pxOnPrimary
                borderColor = PixelColors.pxPrimary
            } else {
                bg = PixelColors.pxSurface
                fg = PixelColors.pxText
                borderColor = PixelColors.pxBorder
            }
            borderWidth = 2.dp
            shadow = false
        }

        else -> { // Ghost
            bg = Color.Transparent
            fg = if (pressed) PixelColors.pxPrimary else PixelColors.pxText
            borderColor = Color.Transparent
            borderWidth = 0.dp
            shadow = false
        }
    }

    val translate = pressed && variant == PixelButtonVariant.Filled && enabled && !flat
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
 * pressed 平移 2dp。
 */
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
) {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val translatePx = with(LocalDensity.current) { 2.dp.toPx() }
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
            .semantics { this.contentDescription = contentDescription },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .graphicsLayer {
                    if (pressed && enabled && boxed) {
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
                    shadowColor = if (bigButton && boxed && !pressed && enabled) {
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
    val clickable = onClick != null && enabled
    val clickMod = if (clickable) {
        Modifier.clickable(
            interactionSource = remember { MutableInteractionSource() },
            indication = null,
            role = Role.Button,
            onClick = { onClick?.invoke() },
        )
    } else {
        Modifier
    }
    Box(
        modifier
            .then(if (clickable) Modifier.sizeIn(minWidth = 48.dp, minHeight = minHeight) else Modifier)
            .then(clickMod),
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
    Box(
        modifier.pixelFrame(
            shape = PixelCornerShape(steps = 2, step = 1.dp),
            backgroundColor = color.copy(alpha = 0.12f),
            borderColor = color,
            borderWidth = 1.dp,
        ),
    ) {
        PixelText(
            text = label,
            style = PixelTypography.chip,
            color = color,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
        )
    }
}

/**
 * §5.16 分段选择器：一整条 2dp 框内填色块切换（游戏机风）。
 * 选中段 = `pxPrimary` 底 `pxOnPrimary`；未选 = `pxTextDim`。
 * 条高 `min 48dp`（触控目标下限）。
 */
@Composable
fun PixelSegmented(
    options: List<String>,
    selected: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val borderColor = PixelColors.pxBorder
    val selColor = PixelColors.pxPrimary
    val shape = PixelCornerShape(steps = 2, step = 2.dp)
    Row(
        modifier
            .fillMaxWidth()
            .pixelFrame(
                shape = shape,
                backgroundColor = PixelColors.pxSurface,
                borderColor = borderColor,
                borderWidth = 2.dp,
            )
            .height(IntrinsicSize.Min)
            .heightIn(min = 48.dp),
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
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        role = Role.Tab,
                        onClick = { onSelect(index) },
                    )
                    .drawBehind {
                        if (isSel) drawRect(selColor, size = size)
                    },
                contentAlignment = Alignment.Center,
            ) {
                PixelText(
                    text = option,
                    style = PixelTypography.caption,
                    color = if (isSel) PixelColors.pxOnPrimary else PixelColors.pxTextDim,
                    maxLines = 1,
                )
            }
        }
    }
}
