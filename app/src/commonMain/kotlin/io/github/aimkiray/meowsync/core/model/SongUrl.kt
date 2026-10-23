package io.github.aimkiray.meowsync.core.model

import io.github.aimkiray.meowsync.core.util.FlexibleStringIdSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

/** §5.5 song_url 模型 */
@Serializable
data class SongUrlResponse(val code: Int, val data: List<SongUrlItem> = emptyList())

@Serializable
data class SongUrlItem(
    @Serializable(with = FlexibleStringIdSerializer::class) val id: String,
    val url: String? = null,
    val br: Int? = null,
    val size: Long? = null,
    val type: String? = null,
    val time: Long? = null,                // 曲长 ms（解锁成功后可能是回退源实测值）
    val fee: Int? = null,
    val freeTrialInfo: JsonObject? = null, // {"start":0,"end":30} 试听片段
    val unlockFailed: Boolean? = null,     // 全回退源失败——url 已清 null
    val unblocked: Boolean? = null,        // 解锁成功标记
    val unblockedSource: String? = null,   // 命中的回退源
    val unblockedBr: Int? = null,
    val usedAudioProxy: Boolean? = null,
)

/** §4.5 可播性判定链（与服务端 needsUnlock 同口径，按优先级） */
fun SongUrlItem.isPlayable(): Boolean = when {
    url == null -> false                                                    // 1. 服务端已清链
    unlockFailed == true -> false                                           // 2. 全回退源失败
    freeTrialInfo != null -> false                                          // 3. 试听片段
    time != null && time in 1..60_000 && (fee ?: 0) > 0 -> false             // 4. 时长启发式
    else -> true                                                            // 5. 可播
}

/**
 * §4.5 试听片判定（不可播终抛的分类谓词）：`freeTrialInfo` 或时长启发式
 * （`0 < time ≤ 60s && fee > 0`——与 [isPlayable] 第 4 条同式）。
 *
 * R1-F-02 上提共享：原 `StreamUrlResolver` 私有副本与下载腿
 * `freeTrialInfo != null` 半截判据归一本扩展——同一不可播响应两腿同归
 * TRIAL_ONLY（试听腿消费侧收敛见该侧单元，本定义为唯一定点）。
 */
fun SongUrlItem.isTrialLike(): Boolean =
    freeTrialInfo != null || (time != null && time in 1..60_000 && (fee ?: 0) > 0)
