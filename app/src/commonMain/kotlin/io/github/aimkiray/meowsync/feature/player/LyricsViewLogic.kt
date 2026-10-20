package io.github.aimkiray.meowsync.feature.player

import androidx.compose.ui.text.TextStyle
import io.github.aimkiray.meowsync.core.data.SettingsRepository
import io.github.aimkiray.meowsync.core.lyrics.LyricLine
import kotlin.math.round
import kotlin.math.roundToInt

// ── §13.4 歌词屏纯显示逻辑（自 LyricsScreen.kt 拆分）：显示模式行集变换 + ──
// 字号缩放 + 迷你运输行时间标——全部 JVM 可直测，居中数学在
// LyricsScrollEngine.kt，手选候选展示在 LyricPickerSheet.kt。

// ── 显示模式（纯函数，LyricsDisplayModeTest 直测）─────────────────────────────

/**
 * §13.4 按显示模式变换行集（行数恒不变，`copy` 保留 `timeMs` → 点行 seek 不动）：
 * - `dual`（含未知值兜底）：原样返回——引用不变，不触发 SyncedLyrics 重居中；
 * - `original`：剥掉译文/罗马音，仅原文行；
 * - `translation`：译文顶上主行（空/缺译文回落 `text`），罗马音不显示——
 *   译文行即主行，高亮自动走 lyricCurrent/pxPrimary 配色，LyricRow 零改动。
 */
internal fun visibleLines(lines: List<LyricLine>, mode: String): List<LyricLine> =
    when (mode) {
        SettingsRepository.LYRIC_MODE_ORIGINAL -> lines.map {
            it.copy(translation = null, romaji = null)
        }

        SettingsRepository.LYRIC_MODE_TRANSLATION -> lines.map {
            it.copy(
                text = it.translation?.takeIf(String::isNotBlank) ?: it.text,
                translation = null,
                romaji = null,
            )
        }

        else -> lines
    }

/** 顶栏模式钮 label = 当前态文案（双语/原文/译文）；未知值按 dual 显示 */
internal fun lyricDisplayModeLabel(mode: String): String = when (mode) {
    SettingsRepository.LYRIC_MODE_ORIGINAL -> "原文"
    SettingsRepository.LYRIC_MODE_TRANSLATION -> "译文"
    else -> "双语"
}

// ── 字号缩放（纯函数，LyricsFontScaleTest 直测）─────────────────────────────

/**
 * §13.4 歌词字号缩放：fontSize/lineHeight 等比缩放，其余属性原样保留。
 * 整词块四档（lyric/lyricCurrent/bodySm/caption）共用——字号调整是整词块
 * 增强而非仅主行放大。
 */
internal fun scaledLyricStyle(base: TextStyle, scale: Float): TextStyle =
    base.copy(fontSize = base.fontSize * scale, lineHeight = base.lineHeight * scale)

/** 字号组 mono 值：1.0→"100%"、0.8→"80%"、1.6→"160%" */
internal fun fontScaleLabel(scale: Float): String = "${(scale * 100).roundToInt()}%"

/**
 * §13.4 字号步进：`(cur + delta)` 十分位归一（消 Float 累加尾差——0.7f+0.1f
 * 类路径保证回读对账 `==` 成立）后钳入 `LYRIC_FONT_SCALE_RANGE`。
 * `LyricsViewModel.adjustFontScale` 唯一步进入口。
 */
internal fun nextFontScale(cur: Float, delta: Float): Float =
    (round((cur + delta) * 10f) / 10f).coerceIn(SettingsRepository.LYRIC_FONT_SCALE_RANGE)

// ── 迷你运输行（纯函数，PlayerLayoutLogicTest 直测）────────────────────────

/** 歌词页迷你运输行时间：总长已知→「m:ss/m:ss」（v4 §0#9 分隔符省宽），未知→仅位置 */
internal fun lyricsTimeLabel(positionMs: Long, durationMs: Long): String =
    if (durationMs > 0L) "${formatDurationMs(positionMs)}/${formatDurationMs(durationMs)}"
    else formatDurationMs(positionMs)
