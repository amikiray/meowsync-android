package io.github.aimkiray.meowsync.core.playback

/**
 * `FakeQueuePlayer` 调用线程归属探针的平台闩——`PlaybackErrorHandlerTest` 的
 * looper-违归回归断言用（QueuePlayer 调用须在播放器应用线程）。
 *
 * expect 面不声明成员：androidUnitTest `actual typealias` = JUC
 * `CountDownLatch`，平台代码拿到完整 `await(timeout, unit)` 面；iosTest
 * actual 为 NSCondition 等价实现。commonTest 侧不消费其成员。
 */
expect class OpLatch

/**
 * `FakeQueuePlayer` 的调用线程记录器——线程对象/闩原语无 common 表达，
 * 经 expect/actual 收口：androidUnitTest = `Thread`/`ConcurrentLinkedQueue`/
 * `CountDownLatch`（原实现逐字外迁），iosTest = `NSThread`+`NSLock` 等价面。
 */
expect class ThreadProbe() {
    /** 记录一次 player 调用（op 名 + 调用线程名 + 线程引用，放行已登记前缀闩） */
    fun record(op: String)

    /** 断言辅助：等指定前缀的 player 调用出现（跨线程事件通道，await 须带超时防挂死） */
    fun expect(opPrefix: String): OpLatch

    /** `<op>@<线程名>` 记录快照 */
    val opThreads: List<String>

    /**
     * 与 [opThreads] 等长对齐的调用线程引用快照（归属只能比同一性——见
     * [FakeQueuePlayer]；ios 侧 refs 为 `NSThread`：ObjC 对象比对用 `==`
     * （isEqual），K/N 包装 `===` 非同例会误判不同）
     */
    val opThreadRefs: List<Any>
}
