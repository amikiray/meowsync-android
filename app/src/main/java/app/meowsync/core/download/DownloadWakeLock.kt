package app.meowsync.core.download

import android.content.Context
import android.os.PowerManager
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 活跃下载期 `PARTIAL_WAKE_LOCK` 持锁口（manifest `WAKE_LOCK` 权限已有）：
 * 首个 worker 起跑 acquire、全停 release——灭屏 CPU 休眠不拖停下载。
 * JVM 单测以 [DownloadWakeLock.NOOP]/fake 替换，不碰 PowerManager。
 */
interface DownloadWakeLock {
    fun acquire()
    fun release()

    companion object {
        /** 单测/兜底默认实现：不持锁 */
        val NOOP: DownloadWakeLock = object : DownloadWakeLock {
            override fun acquire() {}
            override fun release() {}
        }
    }
}

/**
 * PowerManager 实现：非引用计数单例锁，带兜底超时——正常路径 worker
 * completion 必 release；超时仅为异常路径（进程僵死等）的防泄漏网。
 */
@Singleton
class PowerManagerDownloadWakeLock @Inject constructor(
    @ApplicationContext context: Context,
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
