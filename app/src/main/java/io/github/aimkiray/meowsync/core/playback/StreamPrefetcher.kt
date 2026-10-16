package io.github.aimkiray.meowsync.core.playback

import io.github.aimkiray.meowsync.core.network.ServerUrlStore
import io.github.aimkiray.meowsync.core.network.absoluteUrl
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * §3.2 `StreamPrefetcher`——邻曲首字节预热器。
 *
 * 每次 `queueState` 的 `items`/`currentIndex` 变化，后台对「下一曲 + 上一曲」做
 * `resolver.resolve()` + `Range: bytes=0-0` 首字节 GET——让服务端三端点 10min
 * 正缓存（§2）与 TCP/TLS/302 链路在用户切歌前备好，冷跳 7.2s → 预期 <1s（§0/§4）。
 * 首字节 GET 禁跳转（`followRedirects(false)`）亲手捕获 3xx `Location` 终链回写
 * `resolver` 正缓存（见 `defaultWarmFirstByte`）——收益不依赖服务端缓存部署。
 *
 * 红线（§3.3）：
 * - 只读 `queueManager.queueState`，绝不碰 `QueuePlayer`/`QueueManager.mutex`；
 * - 预热并发 ≤2 协程、零副作用——resolve/GET 全部异常吞掉（离线/限流静默放弃，
 *   下一次 transition 自然重试）；
 * - `start()` 幂等——`PlaybackController.init` 在 service 链拉起后调用一次即可，
 *   重复调用直接返回。
 */
actual class StreamPrefetcher(
    private val queueManager: QueueManager,
    private val resolver: StreamUrlResolver,
    private val client: OkHttpClient,
    private val serverUrlStore: ServerUrlStore,
    private val scope: CoroutineScope,
) {

    private val started = AtomicBoolean(false)

    /** 世代令牌——每批 ++，旧批 Job cancel；发射与检查跨线程，须原子量保证可见性 */
    private val generation = AtomicLong(0)

    @Volatile private var batchJob: Job? = null
    private var collectJob: Job? = null

    /**
     * 同曲在途去重集（trackId）：prev/next 目标可能同曲（同 id 两次入队），批间
     * 切换也可能撞在途——`add` 原子判重，完成即移除允许下批重热。
     */
    private val inflight = ConcurrentHashMap.newKeySet<String>()

    /**
     * 首字节 GET 段——internal 可变供单测注入计数/挂起 fake（默认实参=真实
     * OkHttp 实现）。抽成可替换 lambda 而非固定走 `client`：JVM 单测不必为断言
     * 调用面起 MockWebServer（默认实现本身另有 MockWebServer 用例直调覆盖）。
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
                //（StateFlow 同值发射也被 distinct 挡下）
                .distinctUntilChanged { old, new ->
                    old.items == new.items &&
                        old.currentIndex == new.currentIndex &&
                        old.loopMode == new.loopMode
                }
                .collect { scheduleBatch(it.items, it.currentIndex, it.loopMode) }
        }
    }

    private fun scheduleBatch(items: List<QueueItem>, currentIndex: Int, loopMode: LoopMode) {
        val gen = generation.incrementAndGet()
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
        if (!inflight.add(trackId)) return           // 同曲在途——去重
        try {
            if (gen != generation.get()) return      // 批已作废——不发起解析
            val resolved = runCatching { resolver.resolve(trackId) }
                .onFailure { if (it is CancellationException) throw it }   // 协作取消不吞
                .getOrNull() ?: return                // Unplayable/离线等——预热静默放弃
            if (gen != generation.get()) return      // 解析完成时批已换——结果弃用（缓存仍留）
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
     * 默认首字节 GET：`Range: bytes=0-0` + `followRedirects(false)` + 15s callTimeout。
     *
     * §3.2 302 终链捕获（关键——不依赖服务端部署）：流端点直返 302 → audio-proxy
     * 时，捕获 `Location` 经 `serverUrlStore.absoluteUrl` 归一（`/` 开头拼 base
     * 含前缀、绝对链原样放行、其他形态判 null 弃用）后调
     * `resolver.notePrefetchedStream` 写回 §3.1 正缓存——播放 open 的 resolve
     * 命中的是 `/audio-proxy/t/<token>` 终链（vault token 2h 滑动/24h 封顶 ≫
     * 60s 缓存 TTL），整段服务端重解一跳被跳过；即使服务端未升级 §2 缓存，
     * 预热收益也完整落袋。非 http(s) 终链由 `notePrefetchedStream` 内部挡掉。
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
    private suspend fun defaultWarmFirstByte(trackId: String, url: String): Unit =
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
                            ?.let { resolver.notePrefetchedStream(trackId, it) }
                    } else {
                        response.body?.let(::drainBodyCapped)
                    }
                }
        }

    companion object {
        /** 首字节 GET 超时上限——只等链路建立 */
        const val WARM_CALL_TIMEOUT_MS = 15_000L

        /** 预热 body 消费上限：200 全量/未知长度只抽首段即弃（S3-4 截断记档） */
        const val WARM_DRAIN_CAP_BYTES = 8L * 1024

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

        /**
         * §3.2 预热目标计算（纯函数，单测直测）：`currentIndex+1` 下一曲优先，
         * `currentIndex-1` 上一曲兜底——双向都可能是用户去向。
         * S3-2：`loopMode != NONE` 时按下标模 size 回卷（队尾 next→队首、队首
         * prev→队尾），NONE 保持越界 `getOrNull` 自然落空。回卷后 next/prev 可能
         * 撞同格（双曲队列）或撞 `currentIndex` 本身（单曲队列）——去重且排除当前曲。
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
