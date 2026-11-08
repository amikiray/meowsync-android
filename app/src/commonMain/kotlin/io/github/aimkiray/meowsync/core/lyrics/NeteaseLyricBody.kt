package io.github.aimkiray.meowsync.core.lyrics

/**
 * §10.3 网易云 `/lyric`（`lyric_new` 同形）回包词文归一——web lrc.js
 * `neteaseLyricBody` 逐语义移植（服务端 neteaseLyricOf/getLyrics/AI 拉词/
 * 对齐拉词四处同口径的唯一真相源）：`nolyric`/`uncollected` 旗标、空主词、
 * 纯占位词一律归 `"" to ""`。**占位主词不透 tlyric**——「纯音乐」的翻译层
 * 没有语义，透下去会被下游（isLikelyChineseLyric 等）当成真词稿。
 *
 * 播放链 `LyricsRepository.neteaseBundle` 与下载链
 * `ApiDownloadPlanResolver.neteaseLyrics` 同消费：归一空词落 external
 * 级联兜底照常接管；返回 Pair（lrc, tlyric）均非空串归一（null → ""）。
 */
fun neteaseLyricBody(
    nolyric: Boolean,
    uncollected: Boolean,
    lrc: String?,
    tlyric: String?,
): Pair<String, String> {
    if (nolyric || uncollected) return "" to ""
    val primary = lrc.orEmpty()
    if (primary.isEmpty() || isInstrumentalPlaceholder(primary)) return "" to ""
    return primary to tlyric.orEmpty()
}

/**
 * 署名行（作词/作曲/编曲/op/sp/music…——`CREDIT_LINE_RE` 逐字移植）：
 * 占位判定时不计入词条数——「纯音乐」占位稿常带署名行，滤掉后才数行数。
 */
private val CREDIT_LINE_RE = Regex(
    "^(?:作?词|作?曲|编曲|演唱|制作|监制|出品|录入|歌词?制作|词|曲|op|sp|music)\\s*[:：]",
    RegexOption.IGNORE_CASE,
)

/**
 * 占位关键词（`PLACEHOLDER_KW_RE` 逐字移植）。非整行匹配是刻意的：QQ/网易
 * 占位措辞形态多（'此歌曲为纯音乐，请您欣赏'/'純音樂，請欣賞'），关键词+
 * 短行钉住的是「整份词没有真词文」而非某个固定模板。
 */
private val PLACEHOLDER_KW_RE = Regex(
    "纯音乐|純音樂|没有填词|沒有填詞|instrumental",
    RegexOption.IGNORE_CASE,
)

/**
 * 「这份词整体只是占位声明」才算（web `isInstrumentalPlaceholder` 同口径）：
 * 剥行首戳滤元行（[plainLyricLineTexts]——plainLyricLines 同口径）再滤
 * 署名行后剩 1..2 行，且每行 ≤40 字且每行含占位关键词。正文夹带关键词
 * 不算（≥3 行或任一行无关键词出局）——真实词不误伤。
 * `String.length` 与 JS 同为 UTF-16 码元计数，≤40 字口径逐字对齐。
 */
fun isInstrumentalPlaceholder(text: String?): Boolean {
    val body = plainLyricLineTexts(text).filter { !CREDIT_LINE_RE.containsMatchIn(it) }
    return body.isNotEmpty() && body.size <= 2 &&
        body.all { it.length <= 40 && PLACEHOLDER_KW_RE.containsMatchIn(it) }
}
