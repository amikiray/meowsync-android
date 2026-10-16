package io.github.aimkiray.meowsync.core.playback

/**
 * §3.2 `StreamPrefetcher`——邻曲首字节预热器（expect/actual 壳）。
 *
 * 语义契约（两端 actual 同守）：collect `queueManager.queueState`，在
 * `items`/`currentIndex`/`loopMode` 变化时对「下一曲 + 上一曲」做
 * `resolver.resolve()` + `Range: bytes=0-0` 首字节 GET——服务端三端点缓存与
 * TCP/TLS/302 链路在用户切歌前备好；首字节 GET 禁跳转亲手捕获 3xx `Location`
 * 经 `absoluteUrl` 归一回写 `resolver.notePrefetchedStream` 正缓存。
 * `start()` 幂等；预热全链异常静默吞掉（协作取消不吞）。
 *
 * - androidMain actual：okhttp 实现（`newBuilder()` 派生禁跳转+15s callTimeout，
 *   共享 client 的 cookie/UA/token 拦截链生效）；
 * - iosMain actual：ktor-darwin client（调用方须以 `followRedirects=false`
 *   构建——302 终链捕获前提）+ 15s requestTimeout。
 *
 * expect 只声明 common/跨端公共入口 `start()`——预热调度逻辑（目标计算/
 * 世代作废/在途去重）与测试缝（`warmFirstByte`/`prefetchTargets`）为
 * actual 私有面，两端各自实现同语义。
 */
expect class StreamPrefetcher {
    /** 幂等启动：开始 collect 队列态；重复调用判重直接返回 */
    fun start()
}
