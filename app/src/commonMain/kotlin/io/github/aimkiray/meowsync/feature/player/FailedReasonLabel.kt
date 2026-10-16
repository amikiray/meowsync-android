package io.github.aimkiray.meowsync.feature.player

import io.github.aimkiray.meowsync.core.playback.UnplayableReason

/** SKIP_NEXT 标进 `QueueItem.failedReason` 的 HTTP 状态码形态（PlaybackErrorHandler "HTTP_$it"） */
private val HTTP_REASON = Regex("HTTP_(\\d+)")

/**
 * §8.8 播放页错误带 `failedReason` → 用户可读文案（纯函数，JVM 可测）。
 * 原值是 `UnplayableReason.name` 或 `HTTP_n`/`"NETWORK"`/`"UNKNOWN"`
 * （`PlaybackErrorHandler.onPlayerError` SKIP_NEXT 分支）——裸枚举名不上屏：
 * 全族逐个映射（键用 `X.name` 与枚举编译期耦合，改名即编译报错而非静默透出）；
 * 枚举扩充/未知码落 else 原文透出（保守不臆造）。
 * `playback.error` 流级分支已是中文文案（"网络中断，已暂停" 等），不经本函数。
 */
internal fun failedReasonLabel(reason: String): String = when (reason) {
    UnplayableReason.TRIAL_ONLY.name -> "仅试听片段"
    UnplayableReason.UNLOCK_FAILED.name -> "无可用音源"
    UnplayableReason.NOT_FOUND.name -> "曲目不存在"
    UnplayableReason.VIP.name -> "VIP 曲目暂不可播"
    UnplayableReason.NO_NETWORK_LOCAL_ONLY.name -> "离线且未下载"
    UnplayableReason.UNSUPPORTED_ID.name -> "不支持的曲目"
    UnplayableReason.SERVER_NOT_CONFIGURED.name -> "未配置服务器"
    UnplayableReason.MALFORMED_URL.name -> "音源地址异常"
    "UNKNOWN" -> "播放失败"
    "NETWORK" -> "网络错误"      // §8.8 瞬时重试耗尽收口的标串（无 HTTP 层可归因）
    else -> HTTP_REASON.matchEntire(reason)
        ?.let { "服务器错误（${it.groupValues[1]}）" }
        ?: reason
}
