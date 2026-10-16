@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package io.github.aimkiray.meowsync.core.playback

import platform.Foundation.NSCondition
import platform.Foundation.NSDate
import platform.Foundation.NSLock
import platform.Foundation.NSThread
import platform.Foundation.dateWithTimeIntervalSinceNow

/**
 * iosTest actual：`NSCondition` 单次闩（`countDown` 幂等、`await` 带超时）。
 * expect 面无成员——本类 API 供 iosTest 平台代码直用。
 */
actual class OpLatch {
    private val cond = NSCondition()
    private var count = 1

    fun countDown() {
        cond.lock()
        count = 0
        cond.broadcast()
        cond.unlock()
    }

    fun await(timeoutMs: Long): Boolean {
        cond.lock()
        val deadline = NSDate.dateWithTimeIntervalSinceNow(timeoutMs / 1000.0)
        while (count > 0) {
            if (!cond.waitUntilDate(deadline)) break
        }
        val fired = count == 0
        cond.unlock()
        return fired
    }
}

/**
 * iosTest actual：`NSLock` 守卫的记录面（AVFoundation 回调可能落后台线程）；
 * 线程引用 = `NSThread` 实例。归属断言注意：ObjC 对象比对用 `==`（isEqual），
 * K/N 每次跨边界取同一 ObjC 对象均产新 Kotlin 包装——`===` 比的是包装实例
 * 会误判不同。
 */
actual class ThreadProbe actual constructor() {
    private val lock = NSLock()
    private val tags = mutableListOf<String>()
    private val refs = mutableListOf<Any>()
    private val latches = mutableMapOf<String, OpLatch>()

    actual fun record(op: String) {
        lock.lock()
        try {
            val t = NSThread.currentThread
            tags += "$op@${t.name ?: "unnamed"}"
            refs += t
            latches.forEach { (prefix, latch) -> if (op.startsWith(prefix)) latch.countDown() }
        } finally {
            lock.unlock()
        }
    }

    actual fun expect(opPrefix: String): OpLatch {
        lock.lock()
        try {
            return OpLatch().also { latches[opPrefix] = it }
        } finally {
            lock.unlock()
        }
    }

    actual val opThreads: List<String>
        get() = locked { tags.toList() }

    actual val opThreadRefs: List<Any>
        get() = locked { refs.toList() }

    private inline fun <T> locked(block: () -> T): T {
        lock.lock()
        try {
            return block()
        } finally {
            lock.unlock()
        }
    }
}
