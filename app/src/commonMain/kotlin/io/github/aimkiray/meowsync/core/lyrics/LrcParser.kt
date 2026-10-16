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

    fun offsetMs(text: String?): Long? =
        OFFSET_TAG.find(text ?: "")?.groupValues?.get(1)?.toLongOrNull()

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
                val t = m.groupValues[1].toLong() * 60_000 +
                    m.groupValues[2].toLong() * 1000 + msFrac - offset
                out += Line(maxOf(0L, t), body)
            }
        }
        return out.sortedBy { it.timeMs }    // 稳定排序——多时间戳/重行保序
    }
}
