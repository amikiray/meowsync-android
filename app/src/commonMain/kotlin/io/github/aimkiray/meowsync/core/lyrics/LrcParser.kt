package io.github.aimkiray.meowsync.core.lyrics

/**
 * §10.1 LRC 解析（与 Web 端逐语义对齐，纯 JVM）。
 * - 一行多时间戳展开为多行；行内增强 `<mm:ss.xx>` 剥除
 * - `[offset:±ms]` 行首锚定；正值=整体提前（显示时间 = 标签时间 - offset）
 * - `fallbackOffsetMs`：翻译词常缺自己 `[offset:]`，用主词 offset 兜底
 */
object LrcParser {
    private val TIME_TAG = Regex("\\[(\\d+):(\\d{1,2})(?:[.:](\\d{1,3}))?\\]")
    private val INLINE_TAG = Regex("<\\d+:\\d{1,2}(?:[.:]\\d{1,3})?>")
    private val OFFSET_TAG = Regex("(?im)^\\s*\\[offset:\\s*([+-]?\\d+)\\s*\\]")

    /**
     * 戳分钟位上限（TIME_TAG 的 `\d+` 无界）：超 Long 或 `min*60_000` 乘法
     * 溢出域按戳非法跳过——远端词文不可信，`toLong` 会抛（JS `parseInt`
     * 不抛、产超巨时间；行丢弃/透传效果与「不解析」等价）。1.5e14 分钟
     * 留足 `sec*1000+msFrac` 余量（Long.MAX/60_000 ≈ 1.537e14）。
     * MergedLrc.tagMs 同消费。
     */
    internal const val MAX_TAG_MINUTES = 150_000_000_000_000L
    private const val MAX_OFFSET_MS = 3_600_000L

    fun offsetMs(text: String?): Long? =
        OFFSET_TAG.find(text ?: "")?.groupValues?.get(1)?.toLongOrNull()
            ?.coerceIn(-MAX_OFFSET_MS, MAX_OFFSET_MS)

    data class Line(val timeMs: Long, val text: String)

    fun parse(text: String?, fallbackOffsetMs: Long? = null): List<Line> {
        if (text.isNullOrBlank()) return emptyList()
        val offset = offsetMs(text) ?: fallbackOffsetMs ?: 0L
        val out = ArrayList<Line>(64)
        for (rawLine in text.split('\n')) {
            val tags = TIME_TAG.findAll(rawLine).toList()
            if (tags.isEmpty()) continue
            val body = rawLine.replace(TIME_TAG, "").replace(INLINE_TAG, "").trim()
            if (body.isEmpty()) continue
            for (m in tags) {
                // .5→500 .25→250 .123→123：毫秒分位右补零到 3 位
                val msFrac = m.groupValues[3].padEnd(3, '0').toLongOrNull() ?: 0L
                // 分钟位 \d+ 无界：超 Long/乘法溢出域按戳非法跳过本戳（多戳行
                // 其余合法戳照常产行）——toLong 会抛、Long 回绕会把行钳到 0
                val min = m.groupValues[1].toLongOrNull()
                    ?.takeIf { it <= MAX_TAG_MINUTES } ?: continue
                val sec = m.groupValues[2].toLongOrNull() ?: continue
                val t = min * 60_000 + sec * 1000 + msFrac - offset
                out += Line(maxOf(0L, t), body)
            }
        }
        return out.sortedBy { it.timeMs }    // 稳定排序——多时间戳/重行保序
    }
}
