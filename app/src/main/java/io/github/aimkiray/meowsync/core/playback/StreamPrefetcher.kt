package io.github.aimkiray.meowsync.core.playback

import io.github.aimkiray.meowsync.core.network.ServerUrlStore
import io.github.aimkiray.meowsync.core.playback.StreamUrlResolver.ResolveSnapshot
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

/**
 * §3.2 `StreamPrefetcher`——邻曲首字节预热器（android 平台壳）。
 */
class StreamPrefetcher(
    queueManager: QueueManager,
    private val resolver: StreamUrlResolver,
    private val client: OkHttpClient,
    @Suppress("UNUSED_PARAMETER") serverUrlStore: ServerUrlStore,
    scope: CoroutineScope,
) : PrefetcherCore(queueManager, resolver, scope) {

    private val warmClient: OkHttpClient by lazy {
        client.newBuilder()
            .followRedirects(false)
            .callTimeout(WARM_CALL_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .build()
    }

    override suspend fun defaultWarmFirstByte(trackId: String, url: String, snapshot: ResolveSnapshot): Unit =
        withContext(Dispatchers.IO) {
            val request = Request.Builder()
                .url(url)
                .header("Range", "bytes=0-0")
                .build()
            val call = warmClient.newCall(request)
            val redirectLocation = suspendCancellableCoroutine<String?> { cont ->
                cont.invokeOnCancellation { call.cancel() }
                call.enqueue(object : Callback {
                    override fun onFailure(call: Call, e: IOException) {
                        if (cont.isActive) cont.resumeWithException(e)
                    }

                    override fun onResponse(call: Call, response: Response) {
                        try {
                            val loc = response.use { resp ->
                                if (resp.code in 300..399) {
                                    resp.header("Location")
                                } else {
                                    drainBodyCapped(resp.body)
                                    null
                                }
                            }
                            if (cont.isActive) cont.resume(loc)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Throwable) {
                            if (cont.isActive) cont.resumeWithException(e)
                        }
                    }
                })
            }
            redirectLocation?.let { resolver.notePrefetchedStream(trackId, it, snapshot) }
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
