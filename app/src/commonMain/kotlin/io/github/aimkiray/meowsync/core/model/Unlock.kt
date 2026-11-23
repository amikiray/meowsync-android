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

/**
 * `GET /unlock/resolve-media` 响应（unlock-manual.js:206-312 契约）——直绑行
 * 本地 `mediaLinkParse` miss 的 B 站形态（av 号/b23·bili2233 短链/包裹分享文本）
 * 交服务端逐跳白名单归一：成功 200 回 `{code:200, source:'bilibili', mediaId,
 * title?, owner?, durationSec?}`（净形 BV + 展示快照，喂既有 POST /unlock/manual——
 * 写口契约零改动）；`degraded:true` 变体只携 mediaId（view 瞬态失败降级放行，
 * POST resolveById 再验存在性）。错误体 `{code,kind?,message,favlist?}` 走
 * HTTP 非 2xx——传输层归一 [io.github.aimkiray.meowsync.core.network.ApiException]
 * （kind 不进 ApiException 载荷；服务端 message 即按 kind 定死的分诊文案，调用侧
 * 透传兜底）；本模型的 kind/message 字段服务于 HTTP 200 裹业务错误体的契约漂移
 * 防御支与可测缝。
 */
@Serializable
data class UnlockResolveMediaResponse(
    val code: Int,
    val source: String? = null,          // 契约恒 'bilibili'——松 String 与读侧同口径
    val mediaId: String? = null,
    val title: String? = null,
    val owner: String? = null,
    val durationSec: Int? = null,        // 服务端舍入后条件挂键（emitted-by-construction 1..7200）
    val degraded: Boolean? = null,       // true=view 瞬态降级——快照键缺席可容忍
    val kind: String? = null,            // 错误体分诊枚举 wire 值——读侧 String 容忍新增 kind
    val favlist: String? = null,         // kind=favlist 附带 fid（服务端 link.fid=predicates 捕获组串——web 可转歌单导入，本端不消费）
    val message: String? = null,
)

/**
 * resolve-media 错误分诊 kind 七值（服务端冻结枚举，unlock-manual.js:18-22 头注）：
 * invalid(400 谓词拒)/favlist/live/bangumi/other(400)/unresolved(404 跳解不出)/
 * gone(404 view 确定性码)。与 [UnlockSource] 同法：读侧 `kind` 字段留 String，
 * 消费侧经 [fromWire] 收窄查文案表——服务端新增 kind 不炸解析。
 */
enum class UnlockResolveKind(val wire: String) {
    INVALID("invalid"), FAVLIST("favlist"), LIVE("live"), BANGUMI("bangumi"),
    OTHER("other"), UNRESOLVED("unresolved"), GONE("gone");
    companion object { fun fromWire(s: String?): UnlockResolveKind? = entries.firstOrNull { it.wire == s } }
}
