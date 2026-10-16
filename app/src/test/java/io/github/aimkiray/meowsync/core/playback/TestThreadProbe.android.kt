package io.github.aimkiray.meowsync.core.playback

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch

/** androidUnitTest actual：`OpLatch` = JUC `CountDownLatch`（`await(t, unit)` 原面） */
actual typealias OpLatch = CountDownLatch

/**
 * androidUnitTest actual：原 `FakeQueuePlayer` 内联线程记录的逐字外迁——
 * `ConcurrentLinkedQueue`/`ConcurrentHashMap`/`Thread`/`CountDownLatch` 语义零改；
 * 对外暴露为 [List] 快照（原调用方只做 `.size`/`.toList()` 读，口径不变）。
 */
actual class ThreadProbe actual constructor() {
    private val threads = ConcurrentLinkedQueue<String>()
    private val threadRefs = ConcurrentLinkedQueue<Thread>()
    private val opLatches = ConcurrentHashMap<String, OpLatch>()

    actual fun record(op: String) {
        val thread = Thread.currentThread()
        threads += "$op@${thread.name}"
        threadRefs += thread
        opLatches.forEach { (prefix, latch) -> if (op.startsWith(prefix)) latch.countDown() }
    }

    actual fun expect(opPrefix: String): OpLatch =
        CountDownLatch(1).also { opLatches[opPrefix] = it }

    actual val opThreads: List<String> get() = threads.toList()
    actual val opThreadRefs: List<Any> get() = threadRefs.toList()
}
