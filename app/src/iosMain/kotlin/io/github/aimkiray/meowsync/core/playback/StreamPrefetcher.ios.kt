package io.github.aimkiray.meowsync.core.playback

import io.github.aimkiray.meowsync.core.download.PlatformConcurrentMap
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
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.AtomicLong
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.concurrent.atomics.incrementAndFetch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope

/**
 * §3.2 `StreamPrefetcher`——邻曲首字节预热器（iOS/ktor-darwin actual）。
 *
 * 调度逻辑与 androidMain actual 逐段同构：queueState collect →
 * items/currentIndex/loopMode distinct → 世代作废 → 双目标并发预热 →
 * 在途去重 → `resolve`（走 §3.1 正缓存）→ http(s) 终链才发首字节 GET。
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
@OptIn(ExperimentalAtomicApi::class)
actual class StreamPrefetcher(
    private val queueManager: QueueManager,
    private val resolver: StreamUrlResolver,
    private val client: HttpClient,
    private val serverUrlStore: ServerUrlProvider,
    private val scope: CoroutineScope,
) {

    private val started = AtomicBoolean(false)

    /** 世代令牌——每批 ++，旧批 Job cancel；发射与检查跨线程，须原子量保证可见性 */
    private val generation = AtomicLong(0)

    private var batchJob: Job? = null
    private var collectJob: Job? = null

    /**
     * 同曲在途去重集（trackId）：prev/next 目标可能同曲（同 id 两次入队），批间
     * 切换也可能撞在途——`putIfAbsent` 原子判重（PlatformConcurrentMap 语义），
     * 完成即移除允许下批重热。
     */
    private val inflight = PlatformConcurrentMap<String, Unit>()

    /**
     * 首字节 GET 段——internal 可变与 android 同形缝（注入计数/挂起 fake）。
     * 形参 `(trackId, url)`：trackId 供默认实现的 302 终链捕获定位回写缓存键。
     */
    internal var warmFirstByte: suspend (String, String) -> Unit =
        { trackId, url -> defaultWarmFirstByte(trackId, url) }

    /** 幂等启动：开始 collect 队列态；重复调用判重直接返回 */
    actual fun start() {
        if (!started.compareAndSet(false, true)) return
        collectJob = scope.launch {
            queueManager.queueState
                // 只在 items/currentIndex/loopMode 变化时重算——loopMode 决定队首/队尾
                // 是否回卷预热（S3-2）；nextUpCount/revision 等字段抖动不触发新批
                .distinctUntilChanged { old, new ->
                    old.items == new.items &&
                        old.currentIndex == new.currentIndex &&
                        old.loopMode == new.loopMode
                }
                .collect { scheduleBatch(it.items, it.currentIndex, it.loopMode) }
        }
    }

    private fun scheduleBatch(items: List<QueueItem>, currentIndex: Int, loopMode: LoopMode) {
        val gen = generation.incrementAndFetch()
        batchJob?.cancel()                           // 世代作废：旧批协程整体取消
        val targets = prefetchTargets(items, currentIndex, loopMode)
        if (targets.isEmpty()) {
            batchJob = null
            return
        }
        batchJob = scope.launch {
            // supervisorScope：单目标失败不连坐另一目标（双曲并发隔离）
            supervisorScope {
                for (item in targets) launch { prefetchOne(item, gen) }
            }
        }
    }

    /** 单目标：`resolve`（走 §3.1 正缓存）→ http(s) 终链才发首字节 GET */
    private suspend fun prefetchOne(item: QueueItem, gen: Long) {
        val trackId = item.track.id
        if (inflight.putIfAbsent(trackId, Unit) != null) return   // 同曲在途——去重
        try {
            if (gen != generation.load()) return     // 批已作废——不发起解析
            val resolved = runCatching { resolver.resolve(trackId) }
                .onFailure { if (it is CancellationException) throw it }   // 协作取消不吞
                .getOrNull() ?: return                // Unplayable/离线等——预热静默放弃
            if (gen != generation.load()) return     // 解析完成时批已换——结果弃用（缓存仍留）
            // file:/content:/其他 scheme 跳过 GET——本地工件无需预热
            val scheme = resolved.uri.substringBefore(':', "")
            if (scheme != "http" && scheme != "https") return
            runCatching { warmFirstByte(trackId, resolved.uri) }
                .onFailure { if (it is CancellationException) throw it }
        } finally {
            inflight.remove(trackId)
        }
    }

    /**
     * 默认首字节 GET：`Range: bytes=0-0` + 禁跳转（client 级配置）+ 15s
     * requestTimeout + **`prepareGet().execute {}` 流式面**（关键——Ktor
     * 的 `client.get` 非流式口径会把 body 先整段 `SavedCall` 缓冲进内存再
     * 返回：服务端不理 Range 回 200 时整曲驻内存且 suspend 到下载完；
     * `execute` 块内 `bodyAsChannel()` 才是真逐字节读，等价 android
     * `byteStream()` 限读修法）。3xx `Location` 经
     * `serverUrlStore.absoluteUrl` 归一（`/` 开头拼 base 含前缀、绝对链
     * 原样放行、其他形态判 null 弃用）后调 `resolver.notePrefetchedStream`
     * 写回 §3.1 正缓存——与 android 同口径。非 3xx 响应 body 经
     * [drainBodyCapped] 截断消费；4xx/5xx/无 Location 3xx 由传输插件抛
     * ApiException（prefetchOne 的 runCatching 静默吞掉）。
     */
    private suspend fun defaultWarmFirstByte(trackId: String, url: String) {
        client.prepareGet(url) {
            header(HttpHeaders.Range, "bytes=0-0")
            timeout { requestTimeoutMillis = WARM_CALL_TIMEOUT_MS }
        }.execute { response ->
            if (response.status.value in 300..399) {
                response.headers[HttpHeaders.Location]
                    ?.let { serverUrlStore.absoluteUrl(it) }
                    ?.let { resolver.notePrefetchedStream(trackId, it) }
            } else {
                drainBodyCapped(response.bodyAsChannel(), response.contentLength())
            }
        }
    }

    companion object {
        /** 首字节 GET 超时上限——只等链路建立 */
        const val WARM_CALL_TIMEOUT_MS = 15_000L

        /** 预热 body 消费上限：200 全量/未知长度只抽首段即弃（S3-4 截断记档——android 同名常量同值） */
        const val WARM_DRAIN_CAP_BYTES = 8L * 1024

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

        /**
         * §3.2 预热目标计算（纯函数，与 android actual 逐字同逻辑）：`currentIndex+1`
         * 下一曲优先，`currentIndex-1` 上一曲兜底——双向都可能是用户去向。
         * `loopMode != NONE` 时按下标模 size 回卷，NONE 保持越界 `getOrNull`
         * 自然落空；回卷同格/撞当前曲去重排除。
         */
        internal fun prefetchTargets(
            items: List<QueueItem>,
            currentIndex: Int,
            loopMode: LoopMode,
        ): List<QueueItem> {
            if (loopMode == LoopMode.NONE || items.isEmpty() || currentIndex !in items.indices) {
                return listOfNotNull(
                    items.getOrNull(currentIndex + 1),
                    items.getOrNull(currentIndex - 1),
                )
            }
            val size = items.size
            val nextIdx = (currentIndex + 1) % size
            val prevIdx = (currentIndex - 1 + size) % size
            return buildList {
                if (nextIdx != currentIndex) add(items[nextIdx])
                if (prevIdx != currentIndex && prevIdx != nextIdx) add(items[prevIdx])
            }
        }
    }
}
