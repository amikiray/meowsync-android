@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package io.github.aimkiray.meowsync.core.playback

import kotlinx.cinterop.CValue
import platform.AVFoundation.AVPlayerItem
import platform.AVFoundation.duration
import platform.CoreMedia.CMTime
import platform.CoreMedia.CMTimeGetSeconds
import platform.CoreMedia.CMTimeMakeWithSeconds

// ── CMTime 换算工具（自 `IosQueuePlayer` 工具段/companion 逐字提取——唯一
//    差异为可见性 private→internal/文件顶层 private；换算公式一字未改）──

private const val CM_TIMESCALE = 1000

internal fun itemDurationMs(item: AVPlayerItem?): Long {
    val sec = CMTimeGetSeconds(item?.duration ?: return 0L)
    return if (sec.isNaN() || sec.isInfinite() || sec <= 0) 0L else (sec * 1000).toLong()
}

internal fun msToCm(ms: Long) = CMTimeMakeWithSeconds(ms / 1000.0, CM_TIMESCALE)
internal fun zeroCm() = CMTimeMakeWithSeconds(0.0, CM_TIMESCALE)
internal fun cmToMs(t: CValue<CMTime>): Long {
    val sec = CMTimeGetSeconds(t)
    return if (sec.isNaN() || sec.isInfinite()) 0L else (sec * 1000).toLong()
}
