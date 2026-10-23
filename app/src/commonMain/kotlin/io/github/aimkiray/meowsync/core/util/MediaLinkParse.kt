package io.github.aimkiray.meowsync.core.util

import io.github.aimkiray.meowsync.core.model.UnlockSource

/** 直绑解析产物：源 + 源内净 id（POST 喂料；URL 串永不上行——服务端只收源私有 id） */
data class MediaLinkRef(val source: UnlockSource, val mediaId: String)

/** 与服务端 BVID_IN_TEXT_RE 同形（/i）——任意文本里捕 BV 串 */
private val BVID_IN_TEXT_RE = Regex("BV1[0-9A-Za-z]{9}", RegexOption.IGNORE_CASE)

/** 与服务端 YT_ID_RE 同形——11 位净形（裸 id 判定另加「含非数字」闸，纯数字与网易云 id 撞型） */
private val YT_ID_RE = Regex("^[A-Za-z0-9_-]{11}$")

/** 与服务端 YT_URL_RES 同序同形（顺序敏感——第一条复合表、第二条短链、第三条 yt 参数） */
private val YT_URL_RES = listOf(
    Regex("(?:youtube(?:-nocookie)?\\.com|music\\.youtube\\.com)/(?:watch\\?[^ ]*?\\bv=|shorts/|embed/|live/|v/)([A-Za-z0-9_-]{11})", RegexOption.IGNORE_CASE),
    Regex("youtu\\.be/([A-Za-z0-9_-]{11})", RegexOption.IGNORE_CASE),
    Regex("[?&]yt=([A-Za-z0-9_-]{11})", RegexOption.IGNORE_CASE),
)

/**
 * 直绑链接解析（纯本地正则，零出站）：B 站先于 YouTube——
 * `BVID_IN_TEXT_RE` 命中即定 bilibili，`av` 号/`b23.tv` 短链不解析（跳解需出站不在本批）。
 */
fun mediaLinkParse(input: String): MediaLinkRef? {
    val s = input.trim()
    if (s.isEmpty()) return null
    // BVID_IN_TEXT_RE 是 /i 宽松形——小写 bv1xxx 原样 POST 过小写校验但 bvid
    // 对 B 站接口大小写敏感、resolveById 验流会 404；只正前缀（后 9 位是
    // 大小写敏感编码串，不动）
    BVID_IN_TEXT_RE.find(s)?.let { m ->
        return MediaLinkRef(UnlockSource.BILIBILI, "BV" + m.value.substring(2))
    }
    for (re in YT_URL_RES) {
        re.find(s)?.let { return MediaLinkRef(UnlockSource.YOUTUBE, it.groupValues[1]) }
    }
    // 裸 11 位：须含非数字（纯数字与网易云 id 撞型——服务端 YT_ID_RE 严校同口径）
    if (YT_ID_RE.matches(s) && s.any { !it.isDigit() }) {
        return MediaLinkRef(UnlockSource.YOUTUBE, s)
    }
    return null
}
