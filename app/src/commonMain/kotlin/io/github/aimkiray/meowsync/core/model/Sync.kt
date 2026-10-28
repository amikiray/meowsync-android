package io.github.aimkiray.meowsync.core.model

import io.github.aimkiray.meowsync.core.util.FlexibleEpochMillisSerializer
import io.github.aimkiray.meowsync.core.util.NullAsZeroLongSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

/** §5.6 同步模型 */
@Serializable
data class SyncPullResponse(
    val code: Int,
    val items: List<SyncItem> = emptyList(),
    val serverTime: Long? = null,   // 仅诊断；禁止回喂 since
    val hasMore: Boolean? = null,
    val reset: Boolean? = null,
)

@Serializable
data class SyncItem(
    val key: String,
    val value: JsonElement? = null,  // 墓碑行 deleted=true, value=null——不得跳过
    @Serializable(with = FlexibleEpochMillisSerializer::class)
    val updatedAt: Long = 0,
    val deleted: Boolean = false,
    @Serializable(with = NullAsZeroLongSerializer::class)
    val seq: Long = 0,               // 交付水位线，与时钟无关；只进不出；服务端列可空，null→0
)

@Serializable
data class SyncPushRequest(val changes: List<SyncChange>)

@Serializable
data class SyncChange(
    val key: String,
    val value: JsonElement? = null,
    val updatedAt: Long,
    val deleted: Boolean = false,
)

/**
 * §5.6 push 响应——按**实线**形态建模（服务端实际回包 `applied` 是 key
 * 字符串数组，`conflicts` 是 `{key, item:SyncItem}` 嵌套形；旧稿 §5.6 曾
 * 误记 `List<SyncItem>` 平铺形态，已回写更正，本实现与服务端实线一致）。
 * conflicts 采纳一律以外层 `key` 为准铺平 item（参照 Web `sync.js`）。
 */
@Serializable
data class SyncPushResponse(
    val code: Int,
    val applied: List<String> = emptyList(),
    val conflicts: List<PushConflict> = emptyList(),
    val rejected: List<RejectedItem> = emptyList(),
)

/** push conflicts 实线嵌套行：外层 key 权威，item 为服务端现值 */
@Serializable
data class PushConflict(
    val key: String,
    val item: SyncItem,
)

@Serializable
data class RejectedItem(val key: String? = null, val reason: String? = null)
