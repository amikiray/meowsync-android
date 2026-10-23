package io.github.aimkiray.meowsync.core.util

import io.github.aimkiray.meowsync.core.model.Track

/** §5.1 轨迹 id 形态正则 */
val BV_TRACK_ID_RE = Regex("^bv_([A-Za-z0-9]+?)(?:_p(\\d+))?$")
val YT_TRACK_ID_RE = Regex("^yt_([A-Za-z0-9_-]{6,15})$")
val QQ_TRACK_ID_RE = Regex("^qq_([A-Za-z0-9]+)$")
val FILE_TRACK_ID_RE = Regex("^file_(.+)$")
val NETEASE_ID_RE = Regex("^\\d+$")

/** §5.1 网易云数值 id（解锁链/手选媒体源绑定的 songId 形闸——与服务端 NETEASE_ID_BOUNDED_RE 逐字同口径，前导零形放行由服务端 normSongId 归一） */
val NETEASE_ID_BOUNDED_RE = Regex("^\\d{1,20}$")

enum class SourceKind { NETEASE, BILIBILI, YOUTUBE, QQ, FILE }

/**
 * §5.1 provider 判定：Track 上的 provider 对象优先，id 前缀兜底
 *（持久化老行可能缺 provider 对象）。
 */
fun Track.sourceKind(): SourceKind = when {
    file != null -> SourceKind.FILE
    bilibili != null -> SourceKind.BILIBILI
    youtube != null -> SourceKind.YOUTUBE
    qq != null -> SourceKind.QQ
    FILE_TRACK_ID_RE.matches(id) -> SourceKind.FILE
    BV_TRACK_ID_RE.matches(id) -> SourceKind.BILIBILI
    YT_TRACK_ID_RE.matches(id) -> SourceKind.YOUTUBE
    QQ_TRACK_ID_RE.matches(id) -> SourceKind.QQ
    else -> SourceKind.NETEASE
}

/** 「换源」入口出场闸：bv_/yt_/qq_/file_ 曲走自有源不进解锁链（收下=存了永不消费的僵尸绑定）。
 *  闸只看 id 形不看 Track 上的 provider 块——数值 id 曲携带 provider 凭据是
 *  providerFallback 的正常输入，不代表它不该走解锁链（web isNeteaseSongId 纯 id 判定同口径） */
fun isNeteaseManualUnlockableId(id: String): Boolean = NETEASE_ID_BOUNDED_RE.matches(id)
