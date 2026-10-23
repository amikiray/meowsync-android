package io.github.aimkiray.meowsync.core.model

import kotlinx.serialization.Serializable

/**
 * §2.1 手选媒体源绑定（`/unlock`——unlock-manual.js 契约）模型。
 * 绑定消费完全在服务端：`POST /unlock/manual` 落库一条指针行
 *（source + mediaId + 展示快照），下次 `song_url` 解析在 pyncmd 之后、
 * 自动搜索之前命中该行——客户端不保存绑定、不拼媒体 URL。
 * 复用 [OkResponse]（`DELETE` 出参）。`explicitNulls=false` 的全局 Json
 * 配置下，`title`/`owner`/`durationSec` 为 null 不进 body。
 */

@Serializable
data class UnlockCandidatesResponse(
    val code: Int,
    val keyword: String? = null,
    val candidates: List<UnlockCandidate> = emptyList(),
    val errors: List<UnlockSourceError> = emptyList(),
)

@Serializable
data class UnlockCandidate(
    val source: String? = null,      // "youtube"|"bilibili"——松 String 与 LyricCandidate.source 同口径（契约漂移容忍）
    val mediaId: String? = null,
    val title: String? = null,
    val owner: String? = null,
    val durationSec: Double? = null, // Double 容忍上游小数秒；POST 回传前归一 Int（§4.3 摘出）
    val cover: String? = null,       // 空串视为缺席（展示层 takeIf{isNotBlank}）
    val publishedTimeText: String? = null,
    val channelId: String? = null,
)

@Serializable
data class UnlockSourceError(
    val source: String? = null,
    val msg: String? = null,          // 服务端键名恒为 msg
)

@Serializable
data class UnlockManualHit(
    val source: String? = null,
    val mediaId: String? = null,
    val title: String? = null,
    val owner: String? = null,
    val durationSec: Int? = null,
    val updatedAt: String? = null,
)

/** 三级形态兼容（与 LyricManualHitResponse 同型防御）：hit 块 / data 块 / 体顶层平铺 */
@Serializable
data class UnlockManualHitResponse(
    val code: Int,
    val hit: UnlockManualHit? = null,
    val data: UnlockManualHit? = null,
    // 平铺兜底位
    val source: String? = null,
    val mediaId: String? = null,
    val title: String? = null,
    val owner: String? = null,
    val durationSec: Int? = null,
    val updatedAt: String? = null,
) {
    val resolvedHit: UnlockManualHit?
        get() = hit ?: data ?: UnlockManualHit(
            source = source, mediaId = mediaId, title = title,
            owner = owner, durationSec = durationSec, updatedAt = updatedAt,
        ).takeIf { it.source != null || it.mediaId != null }
}

@Serializable
data class UnlockManualPickBody(
    val id: String,
    val source: String,               // "youtube"|"bilibili"（UnlockSource.wire 填——见 §3.3）
    val mediaId: String,
    val title: String? = null,
    val owner: String? = null,
    val durationSec: Int? = null,     // zod 要求 int>0 ≤7200；源为 Double 时调用侧 roundToInt
)

/** 媒体源枚举（wire 值恒定小写；POST body 与解析产物用，读侧字段仍用 String 容忍新增源） */
enum class UnlockSource(val wire: String) {
    YOUTUBE("youtube"), BILIBILI("bilibili");
    companion object { fun fromWire(s: String?): UnlockSource? = entries.firstOrNull { it.wire == s } }
}
