package app.meowsync.core.model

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
    val updatedAt: Long = 0,
    val deleted: Boolean = false,
    val seq: Long = 0,               // 交付水位线，与时钟无关；只进不出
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

@Serializable
data class SyncPushResponse(
    val code: Int,
    val applied: List<SyncItem> = emptyList(),
    val conflicts: List<SyncItem> = emptyList(),
    val rejected: List<RejectedItem> = emptyList(),
)

@Serializable
data class RejectedItem(val key: String? = null, val reason: String? = null)
