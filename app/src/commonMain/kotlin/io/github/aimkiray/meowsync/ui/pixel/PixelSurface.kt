package io.github.aimkiray.meowsync.ui.pixel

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
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.material3.Text
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics

import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.aimkiray.meowsync.ui.ipod.IpodTypography
import io.github.aimkiray.meowsync.ui.ipod.LocalIpodColors
import io.github.aimkiray.meowsync.ui.ipod.isIpodChrome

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
    // F-01 三层兄弟结构：matchParentSize 子节点不参与测量，外层 Box
    // 尺寸仍由内容决定——描边/切角被贴边内容（DOS 标题栏等直角矩形）
    // 吞线的根因是 pixelFrame 单 drawBehind 全画在内容下层，分层补齐。
    val shape = PixelCornerShape(steps = steps, step = step)
    Box(modifier, propagateMinConstraints = true) {
        // ① 底层：投影 + 主体填充（描边移交顶层——防贴边内容吞线）
        Spacer(
            Modifier.matchParentSize().pixelFrame(
                shape = shape,
                backgroundColor = backgroundColor,
                borderColor = borderColor,
                borderWidth = 0.dp, // pixelFrame 内 borderWidth>0 判定会跳过描边
                shadowColor = if (elevated) shadowColor else null,
            ),
        )
        // ② 内容：裁进阶梯轮廓（标题栏等贴边矩形自动收角）；
        // clip 仅作用本层——① 的界外硬投影不被裁（禁止上移到外层 Box）；
        // propagateMinConstraints=true 让外层 fillMaxWidth/minHeight 约束透传给子内容。
        Box(Modifier.clip(shape), propagateMinConstraints = true, content = content)
        // ③ 顶层：描边重描（与 pixelFrame 同一条内缩半幅路径——压过贴边填充，闭合边框）
        if (borderWidth > 0.dp) {
            Spacer(Modifier.matchParentSize().pixelBorder(borderWidth, borderColor, shape))
        }
    }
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
    if (isIpodChrome()) {
        val lcd = LocalIpodColors.current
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
        Column(
            modifier
                .then(clickMod)
                .background(lcd.surface),
            content = content,
        )
        return
    }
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
    if (isIpodChrome()) {
        IpodListItem(
            headline = headline,
            modifier = modifier,
            supporting = supporting,
            supportingMaxLines = supportingMaxLines,
            leading = leading,
            trailing = trailing,
            selected = selected,
            marqueeHeadline = marqueeHeadline,
            minHeight = minHeight,
            onClick = onClick,
            onLongClick = onLongClick,
        )
        return
    }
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
            .semantics { this.selected = selected }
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
            // PixelLine 定高槽：回退字体度量膨胀只溢出空衬，主/次行墨迹间距恒定
            PixelLine(PixelTypography.body) {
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
            }
            if (supporting != null) {
                Spacer(Modifier.height(2.dp))
                val supportingStyle = if (supportingMaxLines > 1) {
                    // v6 E-2：多行 supporting（supportingMaxLines>1）行高 16→18sp——
                    // 11sp 字/16sp 行高下回退 CJK 字形吃满行框，行间实测 0px；
                    // 单行槽保持原样零变化
                    PixelTypography.bodySm.copy(lineHeight = 18.sp)
                } else {
                    PixelTypography.bodySm
                }
                if (supportingMaxLines > 1) {
                    PixelText(
                        text = supporting,
                        style = supportingStyle,
                        color = PixelColors.pxTextDim,
                        maxLines = supportingMaxLines,
                        overflow = TextOverflow.Ellipsis,
                    )
                } else {
                    PixelLine(PixelTypography.bodySm) {
                        PixelText(
                            text = supporting,
                            style = supportingStyle,
                            color = PixelColors.pxTextDim,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
        if (trailing != null) {
            Spacer(Modifier.width(8.dp))
            trailing()
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun IpodListItem(
    headline: String,
    modifier: Modifier,
    supporting: String?,
    supportingMaxLines: Int,
    leading: (@Composable () -> Unit)?,
    trailing: (@Composable RowScope.() -> Unit)?,
    selected: Boolean,
    marqueeHeadline: Boolean,
    minHeight: Dp,
    onClick: (() -> Unit)?,
    onLongClick: (() -> Unit)?,
) {
    val lcd = LocalIpodColors.current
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
    val fg = if (selected) lcd.selectedForeground else lcd.text
    val fgDim = if (selected) lcd.selectedForeground else lcd.textSecondary
    Column(modifier.fillMaxWidth()) {
        CompositionLocalProvider(LocalContentColor provides fg) {
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = minHeight.coerceAtLeast(io.github.aimkiray.meowsync.ui.ipod.IpodLcdRowMinHeight))
                .then(clickMod)
                .semantics { this.selected = selected }
                .then(
                    if (selected) {
                        Modifier
                            .background(lcd.selectedBrush)
                            .drawBehind {
                                val top = 1.dp.toPx()
                                val bot = 1.dp.toPx()
                                drawRect(
                                    lcd.selectedBorderTop,
                                    size = Size(size.width, top),
                                )
                                drawRect(
                                    lcd.selectedBorderBottom,
                                    topLeft = Offset(0f, size.height - bot),
                                    size = Size(size.width, bot),
                                )
                            }
                    } else {
                        Modifier.background(lcd.background)
                    },
                )
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (leading != null) {
                leading()
                Spacer(Modifier.width(12.dp))
            }
            Column(Modifier.weight(1f)) {
                val headlineStyle = IpodTypography.body
                if (marqueeHeadline) {
                    Text(
                        text = headline,
                        style = headlineStyle,
                        color = fg,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.basicMarquee(
                            iterations = Int.MAX_VALUE,
                            repeatDelayMillis = 2000,
                            initialDelayMillis = 1200,
                            velocity = 28.dp,
                        ),
                    )
                } else {
                    Text(
                        text = headline,
                        style = headlineStyle,
                        color = fg,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (supporting != null) {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = supporting,
                        style = IpodTypography.bodySm,
                        color = fgDim,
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
        if (!selected) {
            Spacer(
                Modifier
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(lcd.divider),
            )
        }
    }
}

/**
 * §5.15 分割线：`thickness` 高 `pxBorder` 横线；
 * `dashed` = 4dp 实 4dp 空的分段虚线。
 * v5 C-10 壁纸态弱化（§0#14③）：`mainBgPath` 在场 → α×0.45——全宽分割线
 * 不再硬穿插壁纸插画；判定沿用「槽位存在性」口径（与 PixelTopBar 同），
 * 非壁纸包零变化。
 */
@Composable
fun PixelDivider(
    modifier: Modifier = Modifier,
    color: Color = if (isIpodChrome()) LocalIpodColors.current.divider else PixelColors.pxBorder,
    thickness: Dp = 1.dp,
    dashed: Boolean = false,
) {
    val dashColor = if (!isIpodChrome() && LocalPixelDecor.current.mainBgPath != null) {
        color.copy(alpha = color.alpha * 0.45f)
    } else {
        color
    }
    Spacer(
        modifier
            .fillMaxWidth()
            .height(thickness)
            .drawWithCache {
                val dashEffect = if (dashed) {
                    val seg = 4.dp.toPx()
                    PathEffect.dashPathEffect(floatArrayOf(seg, seg))
                } else {
                    null
                }
                onDrawBehind {
                    if (dashEffect != null) {
                        val y = size.height / 2f
                        drawLine(
                            color = dashColor,
                            start = Offset(0f, y),
                            end = Offset(size.width, y),
                            strokeWidth = size.height,
                            pathEffect = dashEffect,
                        )
                    } else {
                        drawRect(dashColor, size = Size(size.width, size.height))
                    }
                }
            },
    )
}
