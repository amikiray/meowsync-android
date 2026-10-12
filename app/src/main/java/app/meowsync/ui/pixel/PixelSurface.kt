package app.meowsync.ui.pixel

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * DESIGN.md §4.3/5.4/5.15 面板容器族：描边+切角+硬投影。
 */

/**
 * 通用像素面板：`pxSurface` 底 + 阶梯切角描边 + 可选 4dp 硬投影。
 * 卡片/sheet/dialog/悬浮面板的共用外壳。
 */
@Composable
fun PixelPanel(
    modifier: Modifier = Modifier,
    backgroundColor: Color = PixelColors.pxSurface,
    borderColor: Color = PixelColors.pxBorder,
    borderWidth: Dp = 2.dp,
    steps: Int = 2,
    step: Dp = 2.dp,
    elevated: Boolean = false,
    shadowColor: Color = PixelColors.pxShadow,
    content: @Composable BoxScope.() -> Unit,
) {
    Box(
        modifier.pixelFrame(
            shape = PixelCornerShape(steps = steps, step = step),
            backgroundColor = backgroundColor,
            borderColor = borderColor,
            borderWidth = borderWidth,
            shadowColor = if (elevated) shadowColor else null,
        ),
        content = content,
    )
}

/** §5.4 卡片：`pxSurface` 底 `1dp pxBorder`，`elevated` 加 4dp 硬投影。 */
@Composable
fun PixelCard(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    elevated: Boolean = false,
    border: Dp = 1.dp,
    backgroundColor: Color = PixelColors.pxSurface,
    content: @Composable ColumnScope.() -> Unit,
) {
    val clickMod = if (onClick != null) {
        Modifier.clickable(
            interactionSource = remember { MutableInteractionSource() },
            indication = null,
            role = Role.Button,
            onClick = onClick,
        )
    } else {
        Modifier
    }
    PixelPanel(
        modifier = modifier.then(clickMod),
        backgroundColor = backgroundColor,
        borderWidth = border,
        elevated = elevated,
    ) {
        Column(content = content)
    }
}

/**
 * §5.4 列表行：leading 槽 + 主行（可选 marquee）+ 次行 + trailing 槽；
 * `selected`（当前播放）= 左 3dp `pxPrimary` 条 + 主行 `pxPrimary`。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun PixelListItem(
    headline: String,
    modifier: Modifier = Modifier,
    supporting: String? = null,
    /** supporting 行数上限：默认 1（单行省略）；ping 结果等长错误文案传 3 */
    supportingMaxLines: Int = 1,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable RowScope.() -> Unit)? = null,
    selected: Boolean = false,
    marqueeHeadline: Boolean = true,
    minHeight: Dp = 56.dp,
    onClick: (() -> Unit)? = null,
    onLongClick: (() -> Unit)? = null,
) {
    val accent = PixelColors.pxPrimary
    val clickMod = if (onClick != null || onLongClick != null) {
        Modifier.combinedClickable(
            interactionSource = remember { MutableInteractionSource() },
            indication = null,
            enabled = true,
            role = Role.Button,
            onClick = onClick ?: {},
            onLongClick = onLongClick,
        )
    } else {
        Modifier
    }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = minHeight)
            .then(clickMod)
            .drawBehind {
                if (selected) {
                    drawRect(accent, size = Size(3.dp.toPx(), size.height))
                }
            }
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (leading != null) {
            leading()
            Spacer(Modifier.width(12.dp))
        }
        Column(Modifier.weight(1f)) {
            if (marqueeHeadline) {
                PixelMarquee(
                    text = headline,
                    style = PixelTypography.body,
                    color = if (selected) PixelColors.pxPrimary else PixelColors.pxText,
                )
            } else {
                PixelText(
                    text = headline,
                    style = PixelTypography.body,
                    color = if (selected) PixelColors.pxPrimary else PixelColors.pxText,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (supporting != null) {
                Spacer(Modifier.height(2.dp))
                PixelText(
                    text = supporting,
                    style = PixelTypography.bodySm,
                    color = PixelColors.pxTextDim,
                    maxLines = supportingMaxLines,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (trailing != null) {
            Spacer(Modifier.width(8.dp))
            trailing()
        }
    }
}

/**
 * §5.15 分割线：`thickness` 高 `pxBorder` 横线；
 * `dashed` = 4dp 实 4dp 空的分段虚线。
 */
@Composable
fun PixelDivider(
    modifier: Modifier = Modifier,
    color: Color = PixelColors.pxBorder,
    thickness: Dp = 1.dp,
    dashed: Boolean = false,
) {
    val dashColor = color
    Spacer(
        modifier
            .fillMaxWidth()
            .height(thickness)
            .drawBehind {
                if (dashed) {
                    drawLine(
                        color = dashColor,
                        start = Offset.Zero,
                        end = Offset(size.width, 0f),
                        strokeWidth = size.height,
                        pathEffect = PathEffect.dashPathEffect(
                            floatArrayOf(4.dp.toPx(), 4.dp.toPx()),
                        ),
                    )
                } else {
                    drawRect(dashColor, size = Size(size.width, size.height))
                }
            },
    )
}
