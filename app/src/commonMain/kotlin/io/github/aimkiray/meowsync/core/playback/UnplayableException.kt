package io.github.aimkiray.meowsync.core.playback

/** §8.5/§8.6 解析失败分类——经 `IOException("unplayable:<reason>", e)` 传播进 ExoPlayer */
enum class UnplayableReason {
    UNLOCK_FAILED,          // 全回退源失败（unlockFailed=true / url 已清）
    TRIAL_ONLY,             // 试听片：freeTrialInfo 或时长启发式（time≤60s && fee>0）
    NOT_FOUND,              // song_url 回包无该 id 条目
    VIP,                    // VIP 不可播（§4.7 兜底分类，正常链路不预判）
    NO_NETWORK_LOCAL_ONLY,  // 无网且本地无完成件（§8.6 离线行为）
    UNSUPPORTED_ID,         // id 形态不在已知前缀集
    SERVER_NOT_CONFIGURED,  // base URL 未配置
    MALFORMED_URL,          // song_url 返回非 http(s)/根相对形态
}

class UnplayableException(
    val reason: UnplayableReason,
    val trackId: String,
    message: String? = null,
) : Exception(message ?: "${reason.name}: $trackId")
