package io.github.aimkiray.meowsync.core.playback

import io.github.aimkiray.meowsync.core.network.ServerUrlStore
import io.github.aimkiray.meowsync.core.playback.StreamUrlResolver.ResolveSnapshot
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
    @Suppress("UNUSED_PARAMETER") serverUrlStore: ServerUrlStore,
    scope: CoroutineScope,
) : PrefetcherCore(queueManager, resolver, scope) {

    /**
     * 默认首字节 GET：`Range: bytes=0-0` + `followRedirects(false)` + 15s callTimeout。
     *
     * 3xx Location is written back only against the original resolution snapshot.
     *
     * `newBuilder()` 派生禁跳转+超时实例，不改动共享 client（§6.1 超时矩阵不
     * 覆盖预热路径）。
     */
    override suspend fun defaultWarmFirstByte(trackId: String, url: String, snapshot: ResolveSnapshot): Unit =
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
                            ?.let { resolver.notePrefetchedStream(trackId, it, snapshot) }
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
