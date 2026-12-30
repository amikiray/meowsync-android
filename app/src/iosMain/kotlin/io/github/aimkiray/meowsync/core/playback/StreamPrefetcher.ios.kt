package io.github.aimkiray.meowsync.core.playback

import io.github.aimkiray.meowsync.core.network.ServerUrlProvider
import io.github.aimkiray.meowsync.core.playback.StreamUrlResolver.ResolveSnapshot
import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpSend
import io.ktor.client.plugins.plugin
import io.ktor.client.plugins.timeout
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpHeaders
import io.ktor.http.contentLength
import io.ktor.util.AttributeKey
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.cancel
import io.ktor.utils.io.discard
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.ExperimentalAtomicApi

/**
 * §3.2 `StreamPrefetcher`——邻曲首字节预热器（iOS/ktor-darwin 平台壳）。
 *
 * iOS pins the queue's credential context before resolving or warming neighbor links.
 * Target selection and transport limits still use [PrefetcherCore].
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
 *   预热协程忽略这些失败，播放负责错误上报。
 */
@OptIn(ExperimentalAtomicApi::class)
class StreamPrefetcher(
    private val queueManager: QueueManager,
    private val resolver: StreamUrlResolver,
    private val client: HttpClient,
    @Suppress("UNUSED_PARAMETER") serverUrlStore: ServerUrlProvider,
    private val scope: CoroutineScope,
) {
    private val started = AtomicBoolean(false)
    private val stillCurrent = AttributeKey<() -> Boolean>("meowsync-ios-media-prewarm-context")

    init {
        client.plugin(HttpSend).intercept { request ->
            // The transport has already pinned its credentials in onRequest at this point.
            check(request.attributes.getOrNull(stillCurrent)?.invoke() != false) { "Media resolution context changed" }
            execute(request)
        }
    }

    /** 启动配置变更观察（独立于 prefetcher.start，底层 AtomicBoolean 保证幂等；跑在后台 scope） */
    internal fun ensureObservingConfiguration() {
        scope.launch { resolver.observeConfiguration() }
    }

    internal fun start(resolution: IosMediaResolution) {
        if (!started.compareAndSet(false, true)) return
        // 运行于注入 scope（生产为 applicationScopeQualifier = Dispatchers.Default），
        // 不占 Dispatchers.Main 执行网络/文件 I/O
        scope.launch {
            launch(start = CoroutineStart.UNDISPATCHED) { resolver.observeConfiguration() }
            var batch: Job? = null
            val activeIntent = queueManager.playback
                .map { it.playingIntent || it.isPlaying }
                .distinctUntilChanged()
            combine(queueManager.queueState, activeIntent) { state, active ->
                if (!active) {
                    Triple(-1, state.loopMode, emptyList())
                } else {
                    Triple(
                        state.currentIndex,
                        state.loopMode,
                        prefetchTargets(state.items, state.currentIndex, state.loopMode),
                    )
                }
            }
                .distinctUntilChanged { (oldIdx, oldLoop, oldTargets), (newIdx, newLoop, newTargets) ->
                    oldIdx == newIdx &&
                        oldLoop == newLoop &&
                        oldTargets.size == newTargets.size &&
                        oldTargets.indices.all { i -> oldTargets[i].queueId == newTargets[i].queueId }
                }
                .collect { (_, _, rawTargets) ->
                batch?.cancel()
                if (rawTargets.isEmpty()) {
                    batch = null
                    return@collect
                }
                val context = resolution.capture()
                val targets = rawTargets.distinctBy { it.track.id }
                batch = launch {
                    supervisorScope {
                        for (item in targets) launch prefetch@{
                            val trackId = item.track.id
                            try {
                                val snapshot = resolution.snapshot(trackId, context)
                                val stream = resolver.resolve(snapshot)
                                if ((stream.uri.startsWith("http:") || stream.uri.startsWith("https:")) &&
                                    resolver.isCurrent(snapshot) && resolution.isCurrent(context)
                                ) {
                                    currentCoroutineContext().ensureActive()
                                    warmFirstByte(trackId, stream.uri, snapshot, resolution, context)
                                }
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                // Prewarm is best-effort; playback owns failure reporting.
                            }
                        }
                    }
                }
            }
        }
    }

    /**
     * 默认首字节 GET：`Range: bytes=0-0` + 禁跳转（client 级配置）+ 15s
     * requestTimeout + **`prepareGet().execute {}` 流式面**（关键——Ktor
     * 的 `client.get` 非流式口径会把 body 先整段 `SavedCall` 缓冲进内存再
     * 返回：服务端不理 Range 回 200 时整曲驻内存且 suspend 到下载完；
     * `execute` 块内 `bodyAsChannel()` 才是真逐字节读；3xx Location 只按发起快照回写。
     * 非 3xx 响应 body 经
     * [drainBodyCapped] 截断消费；4xx/5xx/无 Location 3xx 由传输插件抛
     * ApiException（由预热协程忽略）。
     */
    private suspend fun warmFirstByte(
        trackId: String,
        url: String,
        snapshot: ResolveSnapshot,
        resolution: IosMediaResolution,
        context: IosMediaContext,
    ) {
        client.prepareGet(url) {
            attributes.put(stillCurrent) { resolution.isCurrent(context) }
            header(HttpHeaders.Range, "bytes=0-0")
            timeout { requestTimeoutMillis = WARM_CALL_TIMEOUT_MS }
        }.execute { response ->
            if (!resolution.isCurrent(context)) return@execute
            if (response.status.value in 300..399) {
                response.headers[HttpHeaders.Location]
                    ?.let { resolver.notePrefetchedStream(trackId, it, snapshot) }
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
