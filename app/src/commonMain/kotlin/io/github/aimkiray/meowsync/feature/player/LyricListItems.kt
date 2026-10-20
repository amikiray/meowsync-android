package io.github.aimkiray.meowsync.feature.player

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.aimkiray.meowsync.core.lyrics.LyricLine
import io.github.aimkiray.meowsync.ui.adaptive.AdaptiveWidths
import io.github.aimkiray.meowsync.ui.adaptive.centeredMaxWidth
import io.github.aimkiray.meowsync.ui.pixel.PixelColors
import io.github.aimkiray.meowsync.ui.pixel.PixelText
import io.github.aimkiray.meowsync.ui.pixel.PixelTypography
import io.github.aimkiray.meowsync.ui.pixel.rememberBlink

// ── §13.4/§6.10 词表渲染件（自 LyricsScreen.kt 拆分）：边缘渐隐修饰 + ──
// StaticLyrics（非同步词静态列）+ LyricRow（同步词行）。滚动跟随状态机在
// LyricsScrollEngine.kt。

/**
 * v5 §0#4 词表边缘渐隐：顶 36dp / 底 24dp——对词列表**自身**做 alpha 渐隐
 * （替代 v4 的 pxBg@85% 叠加色带——深色壁纸上那是刺眼亮紫横幅）。
 * `CompositingStrategy.Offscreen` 把列表烘到离屏层，`BlendMode.DstIn` 用
 * 渐变矩形 alpha 乘歌词内容（透明→黑=乘 0→1）：词行滚入顶/底缘渐隐湮灭，
 * 壁纸/pxBg 底下皆自适应（遮罩不携色，零测量参与）。
 */
internal fun Modifier.lyricsEdgeFade(): Modifier =
    graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
        .drawWithContent {
            drawContent()
            val topFadePx = LYRICS_EDGE_FADE_TOP.toPx()
            val bottomFadePx = LYRICS_EDGE_FADE_BOTTOM.toPx()
            // 顶缘：透明→黑（DstIn 下词行 alpha 由 0 渐升）
            drawRect(
                brush = Brush.verticalGradient(
                    0f to Color.Transparent,
                    1f to Color.Black,
                    startY = 0f,
                    endY = topFadePx,
                ),
                size = Size(size.width, topFadePx),
                blendMode = BlendMode.DstIn,
            )
            // 底缘：黑→透明（对称渐隐）
            drawRect(
                brush = Brush.verticalGradient(
                    0f to Color.Black,
                    1f to Color.Transparent,
                    startY = size.height - bottomFadePx,
                    endY = size.height,
                ),
                topLeft = Offset(0f, size.height - bottomFadePx),
                size = Size(size.width, bottomFadePx),
                blendMode = BlendMode.DstIn,
            )
        }

/** 词表顶缘渐隐带高（v5 §0#4，沿用 v4 §0#8 的 36dp 口径） */
private val LYRICS_EDGE_FADE_TOP = 36.dp
/** 词表底缘渐隐带高（对称口径 24dp） */
private val LYRICS_EDGE_FADE_BOTTOM = 24.dp

/** synced=false：纯文本行居中静态展示（timeMs=-1 哨兵不高亮不跳播；fontScale 同样生效） */
@Composable
internal fun StaticLyrics(
    lines: List<LyricLine>,
    fontScale: Float,
    modifier: Modifier = Modifier,
) {
    LazyColumn(
        modifier = modifier.fillMaxSize().lyricsEdgeFade(),
        // 顶部 36dp = lyricsEdgeFade 顶缘渐隐带高（LYRICS_EDGE_FADE_TOP
        // 同口径）——非同步词首行静置时上半不恒蒙纱；其余向保 24dp
        contentPadding = PaddingValues(start = 24.dp, top = 36.dp, end = 24.dp, bottom = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        itemsIndexed(lines, key = { i, _ -> i }) { _, line ->
            PixelText(
                text = line.text,
                style = scaledLyricStyle(PixelTypography.lyric, fontScale),
                color = PixelColors.pxText,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .widthIn(max = AdaptiveWidths.Text)
                    .padding(vertical = 8.dp),
            )
        }
    }
}

/** §6.10 当前行强调：左 `4dp` 闪烁指针 + `pxPrimary` 字 + `@10%` 行底 + 1.04 微缩放（仅渲染层）。 */
private const val LYRIC_CURRENT_SCALE = 1.04f

@Composable
internal fun LyricRow(
    line: LyricLine,
    highlighted: Boolean,
    fontScale: Float,
    onLineClick: (LyricLine) -> Unit,
) {
    val accent = PixelColors.pxPrimary
    val accentBlock = PixelColors.pxPrimary.copy(
        alpha = if (highlighted && rememberBlink()) 1f else 0.25f,
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onLineClick(line) }
            .drawBehind {
                if (highlighted) {
                    // 行底 pxPrimary@10% + 左 4dp 实心指针块
                    drawRect(accent.copy(alpha = 0.10f), size = size)
                    drawRect(
                        accentBlock,
                        size = Size(4.dp.toPx(), size.height),
                    )
                }
            }
            .padding(horizontal = 28.dp, vertical = 10.dp),
    ) {
        // 文字列限宽 640 居中（高亮行底/指针由外层 Row 画，仍通栏）
        Column(
            modifier = Modifier
                .centeredMaxWidth(AdaptiveWidths.Text)
                .scale(if (highlighted) LYRIC_CURRENT_SCALE else 1f),
        ) {
            PixelText(
                text = line.text,
                // 高亮只改色/轻缩放不改字号——消逐行高亮时的行高跳变；
                // fontScale 是用户级整词块缩放，与高亮态正交（四档同乘）
                style = scaledLyricStyle(
                    if (highlighted) PixelTypography.lyricCurrent else PixelTypography.lyric,
                    fontScale,
                ),
                color = if (highlighted) {
                    PixelColors.pxPrimary
                } else {
                    PixelColors.pxTextDim
                },
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
            line.translation?.let { trans ->
                PixelText(
                    text = trans,
                    style = scaledLyricStyle(PixelTypography.bodySm, fontScale),
                    color = if (highlighted) {
                        PixelColors.pxText
                    } else {
                        PixelColors.pxTextDim.copy(alpha = 0.7f)
                    },
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 2.dp),
                )
            }
            line.romaji?.let { roma ->
                PixelText(
                    text = roma,
                    style = scaledLyricStyle(PixelTypography.caption, fontScale),
                    color = PixelColors.pxTextDim.copy(alpha = 0.6f),
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 2.dp),
                )
            }
        }
    }
}
