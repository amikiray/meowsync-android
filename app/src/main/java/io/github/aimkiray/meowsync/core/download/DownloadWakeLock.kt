package io.github.aimkiray.meowsync.core.download

import android.content.Context
import android.os.PowerManager

/**
 * 活跃下载期 `PARTIAL_WAKE_LOCK` 持锁实现（manifest `WAKE_LOCK` 权限已有；
 * 接口 `DownloadWakeLock` 已迁 common `DownloadPorts`）：
 * 非引用计数单例锁，带兜底超时——正常路径 worker
 * completion 必 release；超时仅为异常路径（进程僵死等）的防泄漏网。
 */
class PowerManagerDownloadWakeLock(
    context: Context,
) : DownloadWakeLock {

    private val pm = context.getSystemService(PowerManager::class.java)
    private var lock: PowerManager.WakeLock? = null

    @Synchronized
    override fun acquire() {
        if (lock?.isHeld == true) return
        lock = pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, TAG)?.apply {
            setReferenceCounted(false)
            acquire(TIMEOUT_MS)
        }
    }

    @Synchronized
    override fun release() {
        runCatching { lock?.takeIf { it.isHeld }?.release() }
        lock = null
    }

    private companion object {
        const val TAG = "meowsync:downloads"
        const val TIMEOUT_MS = 2L * 60 * 60 * 1000    // 2h 兜底超时
    }
}
