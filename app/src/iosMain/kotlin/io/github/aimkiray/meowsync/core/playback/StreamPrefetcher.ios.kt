package io.github.aimkiray.meowsync.core.playback

import io.github.aimkiray.meowsync.core.network.ServerUrlProvider
import io.github.aimkiray.meowsync.core.network.absoluteUrl
import io.ktor.client.HttpClient
import io.ktor.client.plugins.timeout
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpHeaders
import io.ktor.http.contentLength
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.cancel
import io.ktor.utils.io.discard
import kotlinx.coroutines.CoroutineScope

/**
 * §3.2 `StreamPrefetcher`——邻曲首字节预热器（iOS/ktor-darwin 平台壳）。
 *
 * 调度核（queueState collect → 三键 distinct → 世代作废 → 双目标并发预热 →
 * 在途去重 → `resolve`（走 §3.1 正缓存）→ http(s) 终链才发首字节 GET）已在
 * commonMain `PrefetcherCore` 单源；本壳只供传输段：覆写 [defaultWarmFirstByte]
 * 为 ktor-darwin 实现，并保留 `drainBodyCapped`/`prefetchTargets`/常量转发面
 * （既有 iosTest/调用点零改）。
 *
 * 传输差分：
 * - [client] 须以 `followRedirects=false` 构建（302 终链捕获前提——ktor 的
 *   跟随跳转是 client 级配置，等价 android `newBuilder().followRedirects(false)`
 *   派生）；建议复用 `meowSyncHttpClient(Darwin, config) { followRedirects = false }`
 *   使 cookie/UA/`x-download-token` 注入链与 okhttp 链同语义；
 * - 15s 上限按请求挂 `timeout { requestTimeoutMillis }`（ktor 硬截止含建链——
 *   等价 android `callTimeout` 语义面）；
 * - body 处置与 android `drainBodyCapped` 同口径（S3-4 修订）：Content-Length
 *   ≤8KB 读尽；超 cap/未知长度只消费 8KB 前缀即 cancel——记档放弃该次连接
 *   复用（Darwin 侧 NSURLSession 自有复用、task 完成即释槽，动机本来就弱），
 *   换「服务端不理 Range 回 200」时整曲不入内存。须走 `prepareGet().execute{}`
 *   流式面——`client.get` 非流式口径会先把 body 整段 SavedCall 缓冲进内存
 *   再返回（suspend 到整曲下载完），截断无从谈起；
 * - 非 2xx 且非 3xx+Location 会经 MeowSyncTransport 插件抛 ApiException——
 *   `prefetchOne` 的 runCatching 静默吞掉，与 android「读尽即弃」殊途同归。
 */
class StreamPrefetcher(
    queueManager: QueueManager,
    private val resolver: StreamUrlResolver,
    private val client: HttpClient,
    private val serverUrlStore: ServerUrlProvider,
    scope: CoroutineScope,
) : PrefetcherCore(queueManager, resolver, scope) {

    /**
     * 默认首字节 GET：`Range: bytes=0-0` + 禁跳转（client 级配置）+ 15s
     * requestTimeout + **`prepareGet().execute {}` 流式面**（关键——Ktor
     * 的 `client.get` 非流式口径会把 body 先整段 `SavedCall` 缓冲进内存再
     * 返回：服务端不理 Range 回 200 时整曲驻内存且 suspend 到下载完；
     * `execute` 块内 `bodyAsChannel()` 才是真逐字节读，等价 android
     * `byteStream()` 限读修法）。3xx `Location` 经
     * `serverUrlStore.absoluteUrl` 归一（`/` 开头拼 base 含前缀、绝对链
     * 原样放行、其他形态判 null 弃用）后调 `resolver.notePrefetchedStream`
     * 写回 §3.1 正缓存——与 android 同口径。回写携 `expectedEpoch`
     *（`prefetchOne` 在 `resolver.resolve` 前快照的本曲世代）作 F-02
     * 第二写点闸基线——GET 在途期 `invalidate` 后迟到的旧绑定终链由
     * resolver 弃写。非 3xx 响应 body 经
     * [drainBodyCapped] 截断消费；4xx/5xx/无 Location 3xx 由传输插件抛
     * ApiException（prefetchOne 的 runCatching 静默吞掉）。
     */
    override suspend fun defaultWarmFirstByte(trackId: String, url: String, expectedEpoch: Long) {
        client.prepareGet(url) {
            header(HttpHeaders.Range, "bytes=0-0")
            timeout { requestTimeoutMillis = WARM_CALL_TIMEOUT_MS }
        }.execute { response ->
            if (response.status.value in 300..399) {
                response.headers[HttpHeaders.Location]
                    ?.let { serverUrlStore.absoluteUrl(it) }
                    ?.let { resolver.notePrefetchedStream(trackId, it, expectedEpoch) }
            } else {
                drainBodyCapped(response.bodyAsChannel(), response.contentLength())
            }
        }
    }

    companion object {
        /** 首字节 GET 超时上限——只等链路建立 */
        const val WARM_CALL_TIMEOUT_MS = PrefetcherCore.WARM_CALL_TIMEOUT_MS

        /** 预热 body 消费上限：200 全量/未知长度只抽首段即弃（S3-4 截断记档） */
        const val WARM_DRAIN_CAP_BYTES = PrefetcherCore.WARM_DRAIN_CAP_BYTES

        /**
         * body 截断消费（internal 供 iosTest 直测 drain 界）：
         * - Content-Length ≤ [WARM_DRAIN_CAP_BYTES]（206 单字节等）→
         *   `discard()` 读尽——NSURLSession task 走完全程正常释槽（Darwin 侧
         *   连接回池由会话层托管，语义对齐 okhttp「读尽回池」）；
         * - 超 cap / 未知长度（chunked 200 全量）→ 只消费 cap 前缀即
         *   `cancel`——记档放弃该次连接复用（NSURLSession 自有复用池、task
         *   完成即释槽，复用动机本就弱于 okhttp 显式池），换「服务端不理
         *   Range 回 200」时整曲不入内存、不 suspend 到下载完。`execute`
         *   块退出另有 `HttpStatement.cleanup` 再断一次做兜底。
         */
        internal suspend fun drainBodyCapped(
            channel: ByteReadChannel,
            contentLength: Long?,
        ) {
            if (contentLength != null && contentLength <= WARM_DRAIN_CAP_BYTES) {
                channel.discard()              // 小响应读尽——task 正常完成
                return
            }
            channel.discard(WARM_DRAIN_CAP_BYTES)
            channel.cancel()                   // 早断流=不可复用标记——放弃回池
        }

        /** §3.2 预热目标计算——转发 commonMain `PrefetcherCore.prefetchTargets`（语义/实现单源） */
        internal fun prefetchTargets(
            items: List<QueueItem>,
            currentIndex: Int,
            loopMode: LoopMode,
        ): List<QueueItem> = PrefetcherCore.prefetchTargets(items, currentIndex, loopMode)
    }
}
