package io.github.aimkiray.meowsync.core.util

import io.github.aimkiray.meowsync.core.model.Track

/** §5.1 轨迹 id 形态正则 */
val BV_TRACK_ID_RE = Regex("^bv_([A-Za-z0-9]+?)(?:_p(\\d+))?$")
val YT_TRACK_ID_RE = Regex("^yt_([A-Za-z0-9_-]{6,15})$")
val QQ_TRACK_ID_RE = Regex("^qq_([A-Za-z0-9]+)$")
val FILE_TRACK_ID_RE = Regex("^file_(.+)$")
val NETEASE_ID_RE = Regex("^\\d+$")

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
