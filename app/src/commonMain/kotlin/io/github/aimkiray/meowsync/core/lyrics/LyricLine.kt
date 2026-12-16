package io.github.aimkiray.meowsync.core.lyrics

import kotlin.math.abs

/**
 * §9.1/§10 歌词行：`timeMs` 为显示时刻（已减 offset；`timeMs=-1` 哨兵 = 纯文本不分行时间，
 * `synced=false` 场景居中静态展示）。`translation`/`romaji` 无内容/同文时为 null。
 */
data class LyricLine(
    val timeMs: Long,
    val text: String,
    val translation: String? = null,
    val romaji: String? = null,
)

/** 附着窗口：译文行时间戳与主行 ±0.5s 内才附着（§10.2） */
private const val MERGE_WINDOW_MS = 500L

/**
 * §10.2 最近邻附着：双指针 O(n+m)。`trans`/`roma` 各自的指针独立推进；
 * 同文视为未译（压制为空）。
 */
private fun nearestText(lines: List<LrcParser.Line>, fromIndex: Int, timeMs: Long): Pair<Int, String?> {
    var j = fromIndex
    while (j < lines.size - 1) {
        val dNext = abs(lines[j + 1].timeMs - timeMs)
        val dCur = abs(lines[j].timeMs - timeMs)
        // 重复时间戳保首行（与 MergedLrc 一致）；不同时间戳等距取后条（指针单调推进）
        val advance = dNext < dCur || (dNext == dCur && lines[j + 1].timeMs != lines[j].timeMs)
        if (!advance) break
        j++
    }
    val t = lines.getOrNull(j)?.takeIf { abs(it.timeMs - timeMs) < MERGE_WINDOW_MS }?.text
    return j to t
}

/** §10.2 `mergeTranslations`：主词 + 译文 → LyricLine 列表（同文译文压空；= mergeLyrics 双源退化） */
fun mergeTranslations(
    primary: List<LrcParser.Line>,
    trans: List<LrcParser.Line>,
): List<LyricLine> = mergeLyrics(primary, trans)

/** 三源合并：主词 + 译文 + 罗马音（`romalrc` 走同一 merge 作为第三字段，§10.2） */
fun mergeLyrics(
    primary: List<LrcParser.Line>,
    trans: List<LrcParser.Line> = emptyList(),
    roma: List<LrcParser.Line> = emptyList(),
): List<LyricLine> {
    var jT = 0
    var jR = 0
    return primary.map { p ->
        val rt = nearestText(trans, jT, p.timeMs)
        jT = rt.first
        val rr = nearestText(roma, jR, p.timeMs)
        jR = rr.first
        LyricLine(
            timeMs = p.timeMs,
            text = p.text,
            translation = rt.second?.takeIf { it.isNotEmpty() && it != p.text },
            romaji = rr.second?.takeIf { it.isNotEmpty() && it != p.text },
        )
    }
}

/**
 * §10.3 AI 译文后贴：对已合并的 `LyricLine` 就地补 `translation`（A3）。
 * 同一 `nearestText` 双指针窗附着；`timeMs<0` 哨兵行与已有译文行原样保留；
 * 同文/空文视为未译压 null（行保持无译文态，不回退原文）。
 */
fun attachTranslations(
    lines: List<LyricLine>,
    trans: List<LrcParser.Line>,
): List<LyricLine> {
    var j = 0
    return lines.map { line ->
        if (line.timeMs < 0L || line.translation != null) return@map line
        val r = nearestText(trans, j, line.timeMs)
        j = r.first
        val t = r.second?.takeIf { it.isNotEmpty() && it != line.text } ?: return@map line
        line.copy(translation = t)
    }
}

/**
 * 行首时间戳串剥除（web `plainLyricLines` 同口径）：`[mm:ss…]` 连续戳串，
 * 戳后空白一并吞——`[12:34]` 残留戳行剥空后弃、不渲染成词。
 */
private val LEADING_STAMP_RE = Regex("^\\s*(?:\\[\\d+:[^\\]]*\\]\\s*)+")

/**
 * `[ti:]`/`[re:]`/`[ve:]` 等元行（`[\w-]+:` 标签头——`\w` 含数字，判定必须
 * 在剥行首戳**之后**，否则 `[0:05]` 短戳词行会被误杀）。
 */
private val LRC_META_LINE_RE = Regex("^\\[[\\w-]+:")

/**
 * 纯文本行取字链（web `plainLyricLines` 同口径）：剥行首时间戳串 → trim →
 * 空行弃、`[tag:]` 元行弃——`[ti:]`/`[re:]`/`[ve:]`/残留戳行不再渲染成词。
 * [plainTextLines] 与 [isInstrumentalPlaceholder] 同消费。
 */
internal fun plainLyricLineTexts(text: String?): List<String> =
    text?.split('\n')
        ?.map { it.replace(LEADING_STAMP_RE, "").trim() }
        ?.filter { it.isNotEmpty() && !LRC_META_LINE_RE.containsMatchIn(it) }
        ?: emptyList()

/** `synced=false` 纯文本行集：按 `\n` 分段，`timeMs=-1` 哨兵（§10.3） */
fun plainTextLines(text: String?): List<LyricLine> =
    plainLyricLineTexts(text).map { LyricLine(timeMs = -1, text = it) }
