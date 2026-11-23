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

/** 「换源」入口出场闸（数值支）：file_ 曲走自有源不进解锁链（收下=存了永不消费的僵尸绑定）。
 *  qq_/bv_/yt_ 自有源曲服务端同样收单（UNLOCK_MANUAL_TRACK_RES 经 manualStreamOverride
 *  消费），换源闸统一走 [isUnlockManualTrackId]——本谓词仅存给仍按数值口径判定的旧调用点。
 *  闸只看 id 形不看 Track 上的 provider 块——数值 id 曲携带 provider 凭据是
 *  providerFallback 的正常输入，不代表它不该走解锁链（web isNeteaseSongId 纯 id 判定同口径） */
fun isNeteaseManualUnlockableId(id: String): Boolean = NETEASE_ID_BOUNDED_RE.matches(id)

// ── 服务端「换源收单集」严格镜像（predicates.js L82-96 UNLOCK_MANUAL_TRACK_RES）──
// 刻意比上方路由宽集（QQ_TRACK_ID_RE / BV_TRACK_ID_RE / YT_TRACK_ID_RE）严——
// 收单侧严、路由侧宽是刻意的两轴演进（spec §8.6）；服务端收单集变化须同步本集。

/** 服务端 QQ_SONG_ID_RE 严格镜像（predicates.js L30，无 /i——大写 `QQ_` 前缀拒）：
 *  qq_<songmid 10-20 位 [0-9A-Za-z]>，比路由宽集 QQ_TRACK_ID_RE（任意长）窄 */
val QQ_SONG_ID_RE = Regex("^qq_[0-9A-Za-z]{10,20}$")

/** 服务端 BV_TRACK_ID_RE 严格镜像（predicates.js L35，整串 /i）：bv_<BV+10 位>[_pN]——
 *  IGNORE_CASE 同 /i：`BV_`/`bV_` 前缀、内段 `bv` 头、`_P` 后缀同收；
 *  BV 段宽于 BVID_RE（不强卡第 3 位 '1'，predicates.js L33-34 刻意放行前置） */
val BV_TRACK_ID_STRICT_RE =
    Regex("^bv_BV[0-9A-Za-z]{10}(?:_p\\d+)?$", RegexOption.IGNORE_CASE)

/** 服务端 YT_TRACK_ID_RE 严格镜像（predicates.js L36，无 /i——大写 `YT_` 前缀拒）：
 *  yt_<videoId 恒 11 位 [A-Za-z0-9_-]>，比路由宽集 YT_TRACK_ID_RE（{6,15}）窄 */
val YT_TRACK_ID_STRICT_RE = Regex("^yt_[A-Za-z0-9_-]{11}$")

/** 服务端 UNLOCK_MANUAL_TRACK_RES 同集（predicates.js L90-92），成员顺序逐字对齐 */
val UNLOCK_MANUAL_TRACK_RES = listOf(
    NETEASE_ID_BOUNDED_RE, QQ_SONG_ID_RE, BV_TRACK_ID_STRICT_RE, YT_TRACK_ID_STRICT_RE
)

/** 「换源」出场闸：服务端 isUnlockManualTrackId 逐字镜像（predicates.js L93-96，
 *  `UNLOCK_MANUAL_TRACK_RES.some(re => re.test(s))` 同义为 any(matches)）——
 *  网易数值曲（resolveOne 手动步）+ qq_/bv_/yt_ 自有源曲（manualStreamOverride 顶替）。
 *  file_/mix_/ext_/local_pl_/srv_ 同服务端拒收：file_ 存下=永不消费的僵尸行，
 *  mix_/ext_ 命名空间撞型（predicates.js L85-88 注区）。 */
fun isUnlockManualTrackId(id: String): Boolean = UNLOCK_MANUAL_TRACK_RES.any { it.matches(id) }
