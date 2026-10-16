package io.github.aimkiray.meowsync.core.model

import io.github.aimkiray.meowsync.core.util.FlexibleStringIdSerializer
import kotlinx.serialization.Serializable

/**
 * UGC 曲词源绑定（`/match/state` 读口 + `/match/retry` 首配/纠错写口），
 * 对齐 web `usePlayer.js` hydrateMatchBinding/rematchUnbound 与 `routes/match.js` 契约。
 */

/** `GET /match/state?trackId=`：match=null = 无正绑/负缓存行（合法未命中，code 200） */
@Serializable
data class MatchStateResponse(
    val code: Int,
    val match: MatchedSong? = null,
)

/** 绑定命中的网易云曲——id 在 wire 上可能是数字，走柔性 id 序列化 */
@Serializable
data class MatchedSong(
    @Serializable(with = FlexibleStringIdSerializer::class)
    val id: String,
    val name: String? = null,
    val matchedBy: String? = null,
    val score: Double? = null,
)

/**
 * `POST /match/retry` 请求体：拿持久化 provider 字段组匹配材料。
 * 无 excludeIds——Android 无解绑否决簿（web 该字段本就仅在有否决时才捎）。
 */
@Serializable
data class RetryMatchBody(
    val trackId: String,
    val title: String,
    val author: String,
    val artists: List<String>,
    val durationSec: Long? = null,
)

/**
 * `POST /match/retry` 响应：web `payload = data.data ?: data 自身`，
 * `matched = payload.matched`——即消费 `data.matched ?: matched`。
 */
@Serializable
data class RetryMatchResponse(
    val code: Int,
    val data: RetryMatchData? = null,
    val matched: MatchedSong? = null,
) {
    /** web payload.matched 归一：data.matched 优先，顶层 matched 兜底 */
    val resolvedMatched: MatchedSong? get() = data?.matched ?: matched
}

@Serializable
data class RetryMatchData(val matched: MatchedSong? = null)
