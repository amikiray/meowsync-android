package io.github.aimkiray.meowsync.ui.pixel

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/**
 * DESIGN.md §5.17 步进器：减 / 值 / 加 三段 + 可选复位段的单框分段控件
 * （复刻 §5.16 `PixelSegmented` 一条框内分段结构，单元更小）。
 *
 * 整条一个 `1dp pxBorder` 切角框（`steps=2, step=1dp`），总高 28dp、
 * 段间 `1dp` 分隔线；单元 `caption` 字、值格 `mono` 字，pressed 字变
 * `pxPrimary`（同 `PixelIconButton` !boxed 口径）。触控 28dp——次级调校
 * 控件放宽 48dp 惯例，对齐 `PixelChip minHeight` 先例（§5.3）。
 */
@Composable
fun PixelStepper(
    /** 中段 mono 值（不可点）。 */
    valueLabel: String,
    onDecrease: () -> Unit,
    onIncrease: () -> Unit,
    /** 减格 contentDescription（必填，a11y）。 */
    decreaseDesc: String,
    /** 加格 contentDescription（必填，a11y）。 */
    increaseDesc: String,
    modifier: Modifier = Modifier,
    decreaseLabel: String = "-",
    increaseLabel: String = "+",
    /** false → 全段禁点（含复位），单元字回落 [dimColor]。 */
    enabled: Boolean = true,
    /** 值格 contentDescription；null 不挂语义。 */
    valueDesc: String? = null,
    /**
     * 次级字色（禁点单元回落色，兼作 [valueColor] 缺省）：纯透传槽——
     * 坐染层有效底的屏传词文色地板解后色；默认 `pxTextDim` 与旧行为等价。
     */
    dimColor: Color = PixelColors.pxTextDim,
    /** 值格字色（默认取 [dimColor]；异常态可覆写 `pxError` 等）。 */
    valueColor: Color = dimColor,
    /** 非 null → 加格后再挂一段复位（需同传 [onReset]）。 */
    resetLabel: String? = null,
    onReset: (() -> Unit)? = null,
    /** 复位格 contentDescription；null 回落 [resetLabel]。 */
    resetDesc: String? = null,
) {
    val ipod = io.github.aimkiray.meowsync.ui.ipod.isIpodChrome()
    val lcd = if (ipod) io.github.aimkiray.meowsync.ui.ipod.LocalIpodColors.current else null
    Row(
        modifier
            .height(28.dp)
            .then(
                if (lcd != null) {
                    Modifier
                        .background(lcd.surface)
                        .drawBehind {
                            drawRect(
                                lcd.divider,
                                size = androidx.compose.ui.geometry.Size(size.width, 1.dp.toPx()),
                            )
                            drawRect(
                                lcd.divider,
                                topLeft = androidx.compose.ui.geometry.Offset(0f, size.height - 1.dp.toPx()),
                                size = androidx.compose.ui.geometry.Size(size.width, 1.dp.toPx()),
                            )
                        }
                } else {
                    Modifier.pixelFrame(
                        shape = PixelCornerShape(steps = 2, step = 1.dp),
                        backgroundColor = PixelColors.pxSurface,
                        borderColor = PixelColors.pxBorder,
                        borderWidth = 1.dp,
                    )
                },
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        StepperCell(
            label = decreaseLabel,
            desc = decreaseDesc,
            enabled = enabled,
            onClick = onDecrease,
            dimColor = dimColor,
        )
        StepperDivider()
        StepperValueCell(label = valueLabel, desc = valueDesc, color = valueColor)
        StepperDivider()
        StepperCell(
            label = increaseLabel,
            desc = increaseDesc,
            enabled = enabled,
            onClick = onIncrease,
            dimColor = dimColor,
        )
        if (resetLabel != null && onReset != null) {
            StepperDivider()
            StepperCell(
                label = resetLabel,
                desc = resetDesc ?: resetLabel,
                enabled = enabled,
                onClick = onReset,
                dimColor = dimColor,
            )
        }
    }
}

/** 可点单元格：整高 + `8dp` 横 padding，pressed 字变 `pxPrimary`、禁点回落 [dimColor]。 */
@Composable
private fun RowScope.StepperCell(
    label: String,
    desc: String,
    enabled: Boolean,
    onClick: () -> Unit,
    dimColor: Color,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    Box(
        Modifier
            .fillMaxHeight()
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
            )
            .semantics { contentDescription = desc }
            .padding(horizontal = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        PixelText(
            text = label,
            style = PixelTypography.caption,
            color = when {
                !enabled -> dimColor
                pressed -> chromeColor(PixelColors.pxPrimary)
                else -> chromeColor(PixelColors.pxText)
            },
            maxLines = 1,
        )
    }
}

/** 值格（不可点）：`34dp` 最小宽兜住 ±0.0s/100% 类短串，`4dp` 横 padding。 */
@Composable
private fun RowScope.StepperValueCell(label: String, desc: String?, color: Color) {
    Box(
        Modifier
            .fillMaxHeight()
            .widthIn(min = 34.dp)
            .then(
                if (desc != null) {
                    Modifier.semantics { contentDescription = desc }
                } else {
                    Modifier
                },
            )
            .padding(horizontal = 4.dp),
        contentAlignment = Alignment.Center,
    ) {
        PixelText(
            text = label,
            style = PixelTypography.mono,
            color = color,
            maxLines = 1,
        )
    }
}

/** 段间 `1dp` 竖分隔线（同 `PixelSegmented` 画法的 1dp 版）。 */
@Composable
private fun RowScope.StepperDivider() {
    val borderColor = if (io.github.aimkiray.meowsync.ui.ipod.isIpodChrome()) {
        io.github.aimkiray.meowsync.ui.ipod.LocalIpodColors.current.divider
    } else {
        PixelColors.pxBorder
    }
    Spacer(
        Modifier
            .width(1.dp)
            .fillMaxHeight()
            .drawBehind { drawRect(borderColor) },
    )
}
