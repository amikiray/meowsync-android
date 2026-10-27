package io.github.aimkiray.meowsync.core.playback

import io.github.aimkiray.meowsync.core.network.ServerUrlStore
import io.github.aimkiray.meowsync.core.network.absoluteUrl
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * §3.2 `StreamPrefetcher`——邻曲首字节预热器（android 平台壳）。
 *
 * 调度核（queueState collect → 三键 distinct → 世代作废 → 双目标并发预热 →
 * 在途去重 → `resolve` → http(s) 终链才发 GET）已在 commonMain `PrefetcherCore`
 * 单源；本壳只供传输段：覆写 [defaultWarmFirstByte] 为 OkHttp 实现，并保留
 * `drainBodyCapped`/`prefetchTargets`/常量转发面（既有 JVM 测试/调用点零改）。
 *
 * 预热语义与契约全貌见 `PrefetcherCore` 类头；302 终链捕获收益不依赖服务端
 * 缓存部署（见 `defaultWarmFirstByte`）。
 */
class StreamPrefetcher(
    queueManager: QueueManager,
    private val resolver: StreamUrlResolver,
    private val client: OkHttpClient,
    private val serverUrlStore: ServerUrlStore,
    scope: CoroutineScope,
) : PrefetcherCore(queueManager, resolver, scope) {

    /**
     * 默认首字节 GET：`Range: bytes=0-0` + `followRedirects(false)` + 15s callTimeout。
     *
     * §3.2 302 终链捕获（关键——不依赖服务端部署）：流端点直返 302 → audio-proxy
     * 时，捕获 `Location` 经 `serverUrlStore.absoluteUrl` 归一（`/` 开头拼 base
     * 含前缀、绝对链原样放行、其他形态判 null 弃用）后调
     * `resolver.notePrefetchedStream` 写回 §3.1 正缓存——播放 open 的 resolve
     * 命中的是 `/audio-proxy/t/<token>` 终链（vault token 2h 滑动/24h 封顶 ≫
     * 60s 缓存 TTL），整段服务端重解一跳被跳过；即使服务端未升级 §2 缓存，
     * 预热收益也完整落袋。非 http(s) 终链由 `notePrefetchedStream` 内部挡掉。
     * 回写携 `expectedEpoch`（`prefetchOne` 在 `resolver.resolve` 前快照的本曲
     * 世代）作 F-02 第二写点闸基线——GET 在途期 `invalidate` 后迟到的旧绑定
     * 终链由 resolver 弃写。
     *
     * body 处置（S3-4 记档修订）：`Range: bytes=0-0` 预期 206（≈1 字节 body）
     * ——读尽即弃让 h1 连接回池复用。但服务端不理 Range 回 **200 全量**时，
     * `body.bytes()` 会把**整曲**拉进内存——改为 [drainBodyCapped] 截断消费：
     * Content-Length ≤ cap（206/小响应）照旧读尽回池；超过 cap 或未知长度只
     * 抽首 [WARM_DRAIN_CAP_BYTES] 即 close——放弃该次连接复用，换内存不上
     * 整曲（预热本就可放弃，下一曲重建连接代价可忽略）。3xx 由 `use` 关闭
     * 即够，要的只是 `Location` 头而非内容。
     * `newBuilder()` 派生禁跳转+超时实例，不改动共享 client（§6.1 超时矩阵不
     * 覆盖预热路径）。
     */
    override suspend fun defaultWarmFirstByte(trackId: String, url: String, expectedEpoch: Long): Unit =
        withContext(Dispatchers.IO) {
            val request = Request.Builder()
                .url(url)
                .header("Range", "bytes=0-0")
                .build()
            client.newBuilder()
                .followRedirects(false)
                .callTimeout(WARM_CALL_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                .build()
                .newCall(request)
                .execute()
                .use { response ->
                    if (response.code in 300..399) {
                        response.header("Location")
                            ?.let { serverUrlStore.absoluteUrl(it) }
                            ?.let { resolver.notePrefetchedStream(trackId, it, expectedEpoch) }
                    } else {
                        response.body?.let(::drainBodyCapped)
                    }
                }
        }

    companion object {
        /** 首字节 GET 超时上限——只等链路建立 */
        const val WARM_CALL_TIMEOUT_MS = PrefetcherCore.WARM_CALL_TIMEOUT_MS

        /** 预热 body 消费上限：200 全量/未知长度只抽首段即弃（S3-4 截断记档） */
        const val WARM_DRAIN_CAP_BYTES = PrefetcherCore.WARM_DRAIN_CAP_BYTES

        /**
         * body 截断消费（internal 供单测直测 drain 界）：
         * - Content-Length ≤ [WARM_DRAIN_CAP_BYTES]（206 单字节等）→ 读尽，
         *   h1 连接可回池复用；
         * - 超 cap / 未知长度（chunked 200 全量）→ 只读 cap 前缀即 close——
         *   记档放弃本次连接复用（早断流对 h1 是不可复用标记），
         *   换 `Range` 被无视时整曲不入内存。
         */
        internal fun drainBodyCapped(body: okhttp3.ResponseBody) {
            body.use {
                if (it.contentLength() in 0..WARM_DRAIN_CAP_BYTES) {
                    it.bytes()                          // 小响应读尽——连接回池
                    return
                }
                val stream = it.byteStream()
                val buf = ByteArray(8_192)
                var drained = 0L
                while (drained < WARM_DRAIN_CAP_BYTES) {
                    val n = stream.read(
                        buf, 0,
                        minOf(buf.size.toLong(), WARM_DRAIN_CAP_BYTES - drained).toInt(),
                    )
                    if (n < 0) break
                    drained += n
                }
            }
        }

        /** §3.2 预热目标计算——转发 commonMain `PrefetcherCore.prefetchTargets`（语义/实现单源） */
        internal fun prefetchTargets(
            items: List<QueueItem>,
            currentIndex: Int,
            loopMode: LoopMode,
        ): List<QueueItem> = PrefetcherCore.prefetchTargets(items, currentIndex, loopMode)
    }
}
