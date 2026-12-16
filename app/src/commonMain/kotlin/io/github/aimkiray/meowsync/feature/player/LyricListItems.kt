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
import androidx.compose.runtime.remember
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
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.aimkiray.meowsync.core.lyrics.LyricLine
import io.github.aimkiray.meowsync.ui.adaptive.AdaptiveWidths
import io.github.aimkiray.meowsync.ui.adaptive.centeredMaxWidth
import io.github.aimkiray.meowsync.ui.pixel.PixelColors
import io.github.aimkiray.meowsync.ui.pixel.PixelText
import io.github.aimkiray.meowsync.ui.pixel.PixelTypography
import io.github.aimkiray.meowsync.ui.pixel.rememberBlinkState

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

// ── 词文色对比度地板（themepack-lyrics 第二层保底）───────────────────────────
// 染层 α 有 cap 0.88 封顶——极端图（近纯黑壁纸+亮包）洗到位仍可能不足；
// 词文色再对「有效底 ref」（adaptiveDecorWash 的 effBg，无图时=pxBg）做
// WCAG 对比地板：不足则向主文色混色收敛。阈值分层：主行/高亮 3.0、
// 译文 2.4、罗马音 2.0、静态主文 4.0——越次要的字越允许贴底。

/**
 * 词文色 WCAG 对比度地板：[base] 按自身 α 叠参考底 [ref] 得有效色 eff；
 * eff 对 ref 的 WCAG 对比 < [minRatio] → 以 0.2 步进向 [toward] 混色直至
 * 达标；用尽仍欠 → eff/towardEff 较优者（尽力保底——[toward] 比 eff 更
 * 贴 ref 时不反向退化）。恒返回 opaque 合成色——返回值即最终上屏色，
 * 不再是带 α 的源色。调用侧 [toward] 一律传 `pxText.copy(alpha = 1f)`：
 * 主文色半透明主题包下「向不透明 pxText 收敛」才是真实的提对比方向
 * （base==toward 原值传参会让迭代恒 no-op）；opaque pxText 包下退化为
 * no-op，与旧行为一致。
 */
internal fun lyricLegibleColor(base: Color, ref: Color, toward: Color, minRatio: Float): Color {
    val eff = overOpaque(base, ref)
    if (contrastRatio(eff, ref) >= minRatio) return eff
    val towardEff = overOpaque(toward, ref)
    var t = 0.2f
    while (t < 1f) {
        val c = mix(eff, towardEff, t)
        if (contrastRatio(c, ref) >= minRatio) return c
        t += 0.2f
    }
    // 用尽仍欠：toward 未必优于 base——取对 ref 对比较优者保底
    return if (contrastRatio(towardEff, ref) > contrastRatio(eff, ref)) towardEff else eff
}

/** src 按自身 α 叠不透明 dst 的合成色（opaque 输出） */
private fun overOpaque(src: Color, dst: Color): Color {
    val a = src.alpha
    if (a >= 1f) return src.copy(alpha = 1f)
    val keep = 1f - a
    return Color(
        red = src.red * a + dst.red * keep,
        green = src.green * a + dst.green * keep,
        blue = src.blue * a + dst.blue * keep,
        alpha = 1f,
    )
}

/** a、b 线性混色（t=0 取 a、t=1 取 b；opaque 输出） */
private fun mix(a: Color, b: Color, t: Float): Color =
    Color(
        red = a.red + (b.red - a.red) * t,
        green = a.green + (b.green - a.green) * t,
        blue = a.blue + (b.blue - a.blue) * t,
        alpha = 1f,
    )

/** WCAG 对比度 (L1+.05)/(L2+.05)，L 取 Compose `Color.luminance()`（相对亮度） */
private fun contrastRatio(a: Color, b: Color): Float {
    val l1 = maxOf(a.luminance(), b.luminance())
    val l2 = minOf(a.luminance(), b.luminance())
    return (l1 + 0.05f) / (l2 + 0.05f)
}

/** synced=false：纯文本行居中静态展示（timeMs=-1 哨兵不高亮不跳播；fontScale 同样生效） */
@Composable
internal fun StaticLyrics(
    lines: List<LyricLine>,
    fontScale: Float,
    modifier: Modifier = Modifier,
    /** 词文色地板参考底——adaptiveDecorWash 的 effBg；默认 pxBg 与旧行为等价 */
    legibleRef: Color = PixelColors.pxBg,
) {
    val pxText = PixelColors.pxText
    val unsyncedColor = remember(pxText, legibleRef) {
        lyricLegibleColor(pxText, legibleRef, pxText.copy(alpha = 1f), 4.0f)
    }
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
                // main 文本 4.0 地板（非同步词整屏皆主文，取正文级阈值）
                color = unsyncedColor,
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
    /** 词文色地板参考底——adaptiveDecorWash 的 effBg；默认 pxBg 与旧行为等价 */
    legibleRef: Color = PixelColors.pxBg,
) {
    val accent = PixelColors.pxPrimary
    val pxText = PixelColors.pxText
    val pxTextDim = PixelColors.pxTextDim
    // 闪烁态推迟到 drawBehind 读取，避免 530ms 翻转导致整条 LyricRow 重组
    val blinkState = if (highlighted) rememberBlinkState() else null
    val mainColor = remember(highlighted, accent, pxText, pxTextDim, legibleRef) {
        val anchor = pxText.copy(alpha = 1f)
        if (highlighted) {
            lyricLegibleColor(accent, legibleRef, anchor, 3.0f)
        } else {
            lyricLegibleColor(pxTextDim, legibleRef, anchor, 3.0f)
        }
    }
    val transColor = remember(highlighted, pxText, pxTextDim, legibleRef) {
        val anchor = pxText.copy(alpha = 1f)
        if (highlighted) {
            lyricLegibleColor(pxText, legibleRef, anchor, 2.4f)
        } else {
            lyricLegibleColor(pxTextDim.copy(alpha = 0.7f), legibleRef, anchor, 2.4f)
        }
    }
    val romaColor = remember(pxText, pxTextDim, legibleRef) {
        lyricLegibleColor(pxTextDim.copy(alpha = 0.6f), legibleRef, pxText.copy(alpha = 1f), 2.0f)
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onLineClick(line) }
            .drawBehind {
                if (highlighted) {
                    // 行底 pxPrimary@10% + 左 4dp 实心指针块
                    drawRect(accent.copy(alpha = 0.10f), size = size)
                    drawRect(
                        accent.copy(alpha = if (blinkState?.value == true) 1f else 0.25f),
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
                color = mainColor,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
            line.translation?.let { trans ->
                PixelText(
                    text = trans,
                    style = scaledLyricStyle(PixelTypography.bodySm, fontScale),
                    color = transColor,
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
                    color = romaColor,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 2.dp),
                )
            }
        }
    }
}
