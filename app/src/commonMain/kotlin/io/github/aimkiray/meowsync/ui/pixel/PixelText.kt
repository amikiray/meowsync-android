package io.github.aimkiray.meowsync.ui.pixel

import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.aimkiray.meowsync.ui.ipod.IpodIcons
import io.github.aimkiray.meowsync.ui.ipod.IpodLcdFontFamily
import io.github.aimkiray.meowsync.ui.ipod.IpodText
import io.github.aimkiray.meowsync.ui.ipod.IpodTypography
import io.github.aimkiray.meowsync.ui.ipod.LocalIpodColors
import io.github.aimkiray.meowsync.ui.ipod.chromeIcon
import io.github.aimkiray.meowsync.ui.ipod.isIpodChrome
import io.github.aimkiray.meowsync.ui.ipod.lcdTypography

/**
 * DESIGN.md §5.13–5.15 文本/反馈组件。
 */

/** 像素文本便捷封装——默认 [PixelTypography.body] + `pxText`。 */
@Composable
fun PixelText(
    text: String,
    modifier: Modifier = Modifier,
    style: TextStyle = PixelTypography.body,
    color: Color = PixelColors.pxText,
    maxLines: Int = Int.MAX_VALUE,
    overflow: TextOverflow = TextOverflow.Clip,
    textAlign: TextAlign? = null,
) {
    val resolved = if (isIpodChrome()) lcdTypography(style) else style
    Text(
        text = text,
        modifier = modifier,
        color = chromeColor(color),
        style = resolved,
        maxLines = maxLines,
        overflow = overflow,
        textAlign = textAlign,
        fontFamily = if (isIpodChrome()) (resolved.fontFamily ?: IpodLcdFontFamily) else style.fontFamily,
    )
}

/**
 * §5.13 走马长文本：28dp/s 线性、首延迟 1200ms、首尾停顿 2000ms、
 * 无限循环。reduced-motion 时退化为静态省略（§9）。
 */
@Composable
fun PixelMarquee(
    text: String,
    modifier: Modifier = Modifier,
    style: TextStyle = PixelTypography.body,
    color: Color = PixelColors.pxText,
) {
    val reduced = LocalPixelEffects.current.reducedMotion
    val resolved = if (isIpodChrome()) lcdTypography(style) else style
    Text(
        text = text,
        modifier = if (reduced) {
            modifier
        } else {
            modifier.basicMarquee(
                iterations = Int.MAX_VALUE,
                repeatDelayMillis = 2000,
                initialDelayMillis = 1200,
                velocity = 28.dp,
            )
        },
        color = chromeColor(color),
        style = resolved,
        maxLines = 1,
        overflow = if (reduced) TextOverflow.Ellipsis else TextOverflow.Clip,
    )
}

/**
 * 单行文字定高槽：槽高恒 = `style.fontSize`（sp→dp 随 fontScale 同步），
 * 子内容在槽内居中。行内任一 codepoint 落到系统回退字体时，该行 Text
 * 行框随回退字体度量膨胀（≈1.5em vs 像素体 1.0em）——定高槽使超出的
 * 行框上下对称溢出、墨迹仍恒定居中，行间视觉间距不再随码面命中漂移
 * （字级表 lineHeight 之外的布局双保险；码面外的极端残留如 emoji/
 * 谚文回退也由此钉住行距）。
 */
@Composable
fun PixelLine(
    style: TextStyle,
    modifier: Modifier = Modifier,
    alignment: Alignment = Alignment.CenterStart,
    content: @Composable BoxScope.() -> Unit,
) {
    val slotStyle = if (isIpodChrome()) lcdTypography(style) else style
    val slotHeight = with(LocalDensity.current) { slotStyle.fontSize.toDp() }
    Box(
        modifier = modifier.height(slotHeight),
        contentAlignment = alignment,
        content = content,
    )
}

enum class PixelLoaderStyle { Blink, Scan, Spin }

/**
 * §5.14 加载指示：
 * - [PixelLoaderStyle.Scan]：96dp 宽分段扫描条——段数按宽自适应（13 段），
 *   ≤4 段亮窗在其上往返平移（全屏 LoadingBox 用它）。
 * - [PixelLoaderStyle.Blink]：8×14 `pxPrimary` 实心块 530ms 方波闪烁。
 * - [PixelLoaderStyle.Spin]：`PixelIcons.Loader` 行内小菊花——每 100ms
 *   步进转 45°（8 向，一圈 800ms）；reduced-motion 静止在 0° 帧。
 *
 * a11y：三态外层统一挂 `stateDescription=[loadingLabel]` + 不定
 * `progressBarRangeInfo`，TalkBack 播报忙态（视觉 label 仍是独立文本节点）。
 */
@Composable
fun PixelLoader(
    modifier: Modifier = Modifier,
    label: String? = null,
    style: PixelLoaderStyle = PixelLoaderStyle.Scan,
    color: Color = PixelColors.pxPrimary,
    loadingLabel: String = "加载中",
) {
    val a11y = Modifier.semantics {
        stateDescription = loadingLabel
        progressBarRangeInfo = ProgressBarRangeInfo.Indeterminate
    }
    if (isIpodChrome()) {
        val lcd = LocalIpodColors.current
        val tint = chromeColor(color)
        val degrees = rememberSpinDegrees()
        Column(
            modifier = modifier.then(a11y).padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Icon(
                imageVector = IpodIcons.Loader,
                contentDescription = null,
                tint = tint,
                modifier = Modifier
                    .size(20.dp)
                    .graphicsLayer { rotationZ = degrees },
            )
            label?.let {
                Spacer(Modifier.height(8.dp))
                IpodText(
                    text = it,
                    style = IpodTypography.caption,
                    color = lcd.textSecondary,
                )
            }
        }
        return
    }
    when (style) {
        PixelLoaderStyle.Blink -> {
            val on = rememberBlink()
            val blockColor = color
            Column(
                modifier = modifier.then(a11y).padding(16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Spacer(
                    Modifier
                        .size(8.dp, 14.dp)
                        .drawBehind {
                            if (on) drawRect(blockColor, size = Size(size.width, size.height))
                        },
                )
                label?.let {
                    Spacer(Modifier.height(8.dp))
                    PixelText(it, style = PixelTypography.caption, color = PixelColors.pxTextDim)
                }
            }
        }

        PixelLoaderStyle.Scan -> {
            Column(
                modifier = modifier.then(a11y).padding(16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                // 段数按宽自适应（96dp→13 段——resolveSegments ceil 口径）——
                // 勿写死 segmentCount=4：
                // 旧公式下曾因此恒亮退化（亮窗=总段数、位移恒 0 的静态
                // 满亮条）；现公式收敛为 window=3+微位移，仍非本设计口径。
                PixelProgressBar(
                    progress = { -1f },
                    modifier = Modifier.width(96.dp),
                    color = color,
                )
                label?.let {
                    Spacer(Modifier.height(8.dp))
                    PixelText(it, style = PixelTypography.caption, color = PixelColors.pxTextDim)
                }
            }
        }

        PixelLoaderStyle.Spin -> {
            // 8 帧 × 45° 步进角收在 rememberSpinDegrees（与运输键缓冲菊花同源）
            val degrees = rememberSpinDegrees()
            Column(
                modifier = modifier.then(a11y).padding(16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Icon(
                    imageVector = PixelIcons.Loader,
                    contentDescription = null,
                    tint = color,
                    modifier = Modifier
                        .size(20.dp)
                        .graphicsLayer { rotationZ = degrees },
                )
                label?.let {
                    Spacer(Modifier.height(8.dp))
                    PixelText(it, style = PixelTypography.caption, color = PixelColors.pxTextDim)
                }
            }
        }
    }
}

/**
 * §5.15 空态：48dp 像素图标（`pxTextDim` 色——v3 §5：浅紫主题下 `pxBorder`
 * 在壁纸上近隐形，dim 档可读仍是配角）+ `title` 档标题 +
 * `bodySm` 说明 + 可选 Outline 按钮。
 */
@Composable
fun PixelEmptyState(
    icon: ImageVector,
    title: String,
    modifier: Modifier = Modifier,
    supporting: String? = null,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    displayText: String? = null,
) {
    if (isIpodChrome()) {
        val lcd = LocalIpodColors.current
        Column(
            modifier = modifier.padding(horizontal = 32.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Icon(
                imageVector = chromeIcon(icon),
                contentDescription = null,
                tint = lcd.textSecondary,
                modifier = Modifier.size(48.dp),
            )
            Spacer(Modifier.height(8.dp))
            IpodText(
                text = title,
                style = IpodTypography.title,
                color = lcd.text,
                textAlign = TextAlign.Center,
            )
            if (!supporting.isNullOrBlank()) {
                Spacer(Modifier.height(6.dp))
                IpodText(
                    text = supporting,
                    style = IpodTypography.bodySm,
                    color = lcd.textSecondary,
                    textAlign = TextAlign.Center,
                )
            }
            if (actionLabel != null && onAction != null) {
                Spacer(Modifier.height(12.dp))
                PixelButton(
                    label = actionLabel,
                    onClick = onAction,
                    size = PixelButtonSize.Medium,
                    variant = PixelButtonVariant.Filled,
                )
            }
        }
        return
    }
    Column(
        // v6 E-1：竖向 padding 32→12——空态整体 -40dp，首屏下缘让位给 action 钮
        modifier = modifier.padding(horizontal = 32.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        displayText?.let {
            PixelText(
                text = it,
                style = PixelTypography.display,
                color = PixelColors.pxPrimary,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(12.dp))
        }
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = PixelColors.pxTextDim,
            modifier = Modifier.size(48.dp),
        )
        Spacer(Modifier.height(8.dp)) // v6 E-1：icon→title 16→8
        PixelText(
            text = title,
            style = PixelTypography.title,
            color = PixelColors.pxText,
            textAlign = TextAlign.Center,
        )
        if (!supporting.isNullOrBlank()) {
            Spacer(Modifier.height(6.dp))
            PixelText(
                text = supporting,
                style = PixelTypography.bodySm,
                color = PixelColors.pxTextDim,
                textAlign = TextAlign.Center,
            )
        }
        if (actionLabel != null && onAction != null) {
            Spacer(Modifier.height(12.dp)) // v6 E-1：supporting→button 16→12
            PixelButton(
                label = actionLabel,
                onClick = onAction,
                size = PixelButtonSize.Medium,
                variant = PixelButtonVariant.Outline,
            )
        }
    }
}
