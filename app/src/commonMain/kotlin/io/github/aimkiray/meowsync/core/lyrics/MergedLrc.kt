package io.github.aimkiray.meowsync.core.lyrics

import kotlin.math.abs

/**
 * §10.3 合并 LRC 词稿——写（[mergeLrcText]，落盘）与读（[parseMergedLrc]，折叠）
 * 的配套口径，逐语义移植 web `src/shared/lrc.js` 的 `mergeLrcText`。
 *
 * 服务端下载器把歌词工件落盘为**合并 LRC**（`mergeLrcLayers(lrc, roma, trans)`
 * = `mergeLrcText`）：主行后按层序追加同时间戳的罗马音行、译文行。Android
 * 下载侧（`ApiDownloadPlanResolver`）经本函数产同形态工件；播放侧本地工件
 * 经 [parseMergedLrc] 折叠回 `LyricLine` 的 translation/romaji 字段——
 * 若仍按平铺 LRC 解析，同戳译文/罗马音会被渲染成独立歌词行交错错位。
 */

/** 行首戳 `[mm:ss(.|:)ms]`——JS 版只取行首（`line.match(/^\[tag\]/)`），多戳行其余戳不处理 */
private val LEADING_TAG = Regex("^\\[(\\d+:\\d{1,2}(?:[.:]\\d{1,3})?)\\]")

/** 戳体内文 `mm:ss(.|:)mss`（LEADING_TAG 第 1 组同形） */
private val TAG_BODY = Regex("^(\\d+):(\\d{1,2})(?:[.:](\\d{1,3}))?$")

/** 附着窗 ±0.5s 严格小于（lrc.js `MERGE_WINDOW_SEC`/LyricLine.kt `MERGE_WINDOW_MS` 同口径） */
private const val MERGE_WINDOW_MS = 500L

/**
 * 单戳串 → ms；毫秒段 1–3 位右补零（`.5`=500，与 LrcParser msFrac 同口径）。
 * 分钟位 `\d+` 无界：超 Long/乘法溢出域（[LrcParser.MAX_TAG_MINUTES]）归
 * null——行原样透传不改写（JS `parseInt` 不抛、产超巨时间后附着窗内恒无
 * 近邻，落盘效果同为行不动）。
 */
private fun tagMs(tagBody: String): Long? {
    val m = TAG_BODY.matchEntire(tagBody) ?: return null
    val msFrac = m.groupValues[3].padEnd(3, '0').toLongOrNull() ?: 0L
    val min = m.groupValues[1].toLongOrNull()
        ?.takeIf { it <= LrcParser.MAX_TAG_MINUTES } ?: return null
    val sec = m.groupValues[2].toLongOrNull() ?: return null
    return min * 60_000 + sec * 1000 + msFrac
}

/**
 * 层内最近邻（lrc.js `nearestText` 同策略）：|Δ|最小者当选（并列取先——
 * `minByOrNull` 与 JS `d < bd` 严进同为「首个最小」），再判严格 <500ms 且
 * 与源行非同文。注意只核最近一行——更近的同文行会挡住更远的异文行，
 * 与 JS 行为一致不另找次近。
 */
private fun nearestLayerText(rows: List<LrcParser.Line>, t: Long, srcText: String): String? {
    val best = rows.minByOrNull { abs(it.timeMs - t) } ?: return null
    return if (abs(best.timeMs - t) < MERGE_WINDOW_MS && best.text.trim() != srcText) {
        best.text
    } else {
        null
    }
}

/**
 * 主 LRC + 附属层（罗马音/译文…）→ 合并 LRC 文本（落盘形态，lrc.js
 * `mergeLrcText` 逐语义移植）。附属层无自身 `[offset:]` 时继承主层 offset；
 * 主行**行首戳原样回贴**（保主层毫秒精度），附属行跟在主行后同戳落；
 * 无戳行（元行/纯文本）原样透传；层全空 → 原文返回。
 * 层序即落盘行序——调用方按 [roma, trans] 传参与服务端
 * `mergeLrcLayers(lrc, roma, trans)` 同序。
 */
fun mergeLrcText(lrc: String, vararg layers: String?): String {
    val mainOff = LrcParser.offsetMs(lrc) ?: 0L
    val layerRows = layers.map { LrcParser.parse(it, fallbackOffsetMs = mainOff) }
        .filter { it.isNotEmpty() }
    if (layerRows.isEmpty()) return lrc
    return lrc.split('\n').joinToString("\n") { line ->
        val m = LEADING_TAG.find(line) ?: return@joinToString line
        val tagTimeMs = tagMs(m.groupValues[1]) ?: return@joinToString line
        val t = maxOf(0L, tagTimeMs - mainOff)
        // JS `line.slice(m[0].length).trim()`——首戳后余文（多戳行其余戳留在
        // srcText 内仅作同文判定，不回贴）
        val srcText = line.substring(m.value.length).trim()
        val extras = layerRows.mapNotNull { nearestLayerText(it, t, srcText) }
        if (extras.isEmpty()) {
            line
        } else {
            // `${m[0]}${extra}`——主行行首戳串原样（含方括号）前缀附属行
            extras.joinToString("\n", prefix = "$line\n") { "${m.value}$it" }
        }
    }
}

/**
 * 合并 LRC 的读取折叠：`LrcParser.parse` 稳定排序后，连续同 `timeMs` 行
 * 首行=主行、其余=附属行（文件序即 [主, 罗马音?, 译文?]，稳定排序保序）。
 * 附属行按字集归槽：CJK 占比主导（[hasCjk]）→ translation，拉丁占优/持平
 * → romaji；与主行同文的附属行丢弃。**未被归槽且与主行异文的落选附属行
 * 作独立行挂到组尾保文件序**——双声部/多译行不再整行丢文本。
 *
 * 这是**服务端落盘合并形态与通用双语 LRC**（同戳原文+译文对）的读取
 * 口径——仅本地工件/远端工件兜底用；折叠只认**严格同戳**行对，LRCLIB 等
 * 异源合流词 ±ms 微差行不折叠、仍各按主行渲染。在线链（/lyric、/qq/lyric、
 * external）与手选词走既有平铺合并，不改动。
 *
 * 固有歧义（格式无层标识的取舍，目标工件恒正确）：折叠只凭「同 timeMs
 * 连续行」——非合并来源的合法同戳行第二行起同样按字集归附属槽、落选者
 * 保留为同戳附加主行：offset 负钳 0 坍缩的双真主行、手写多语 LRC、file_
 * 用户上传的任意 LRC 皆然；误归仅损附属槽归位、不伤主行序与文本留存。
 * 字集归槽同属取舍：拉丁占优附属行一律落 romaji——英文等非 CJK 译文归
 * romaji 而非 translation；全角拉丁（FF21-FF5A 命中全角段）附属行偏归
 * translation、谚文 Jamo（1100-11FF 未纳入字集）附属行偏归 romaji。
 */
fun parseMergedLrc(text: String?): List<LyricLine> {
    val rows = LrcParser.parse(text)
    val out = ArrayList<LyricLine>(rows.size)
    var i = 0
    while (i < rows.size) {
        val primary = rows[i]
        val extras = ArrayList<String>(2)
        var j = i + 1
        while (j < rows.size && rows[j].timeMs == primary.timeMs) {
            extras += rows[j].text
            j++
        }
        val transText = extras.firstOrNull { it != primary.text && hasCjk(it) }
        val romaText = extras.firstOrNull { it != primary.text && !hasCjk(it) }
        out += LyricLine(
            timeMs = primary.timeMs,
            text = primary.text,
            translation = transText,
            romaji = romaText,
        )
        // 落选附属行止损：未归槽且与主行异文——作独立行挂组尾保文件序
        //（双声部/多译行不丢文本；同文行与已归槽行仍弃）
        for (extra in extras) {
            if (extra != primary.text && extra != transText && extra != romaText) {
                out += LyricLine(timeMs = primary.timeMs, text = extra)
            }
        }
        i = j
    }
    return out
}

/**
 * CJK 占比主导判定：`cjkCount > latinCount` 才 true。
 * cjkCount = CJK 表意(\u3400-\u9FFF)/假名(\u3040-\u30FF)/谚文(\uAC00-\uD7AF)/
 * 全角(\uFF00-\uFFEF) 命中数；latinCount = ASCII 字母 a-zA-Z 计数。
 * 占比口径令罗马音行夹带的 `・`(30FB)/`～`(FF5E)/CJK 标点不再误判——
 * 纯拉丁+零星标点仍 latinCount 占优归 romaji；无拉丁的纯标点行维持旧结局
 *（cjk>0 即占主导——与「任一命中即 true」殊途同归）。
 */
private fun hasCjk(s: String): Boolean {
    var cjk = 0
    var latin = 0
    for (ch in s) {
        when {
            ch in '\u3400'..'\u9FFF' || ch in '\u3040'..'\u30FF' ||
                ch in '\uAC00'..'\uD7AF' || ch in '\uFF00'..'\uFFEF' -> cjk++
            ch in 'a'..'z' || ch in 'A'..'Z' -> latin++
        }
    }
    return cjk > latin
}
