package app.meowsync.core.download

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * §11 方案 B 的流式下载执行体：OkHttp `execute()` 在 `Dispatchers.IO` 上跑同步流式
 * 读，写 `.part`；`Range: bytes=<已落盘>-` 续传（206 续写、200 重写、416 清档重试一次）。
 *
 * `readTimeout=0`（流式不限读超时——服务端侧单次响应可能远超默认 30s；
 * 数据链不套 API 超时，§4.12）经 `newBuilder()` 派生客户端实现，
 * 连接池/拦截器链（Cookie/UA/会话失效感知）与全局单例共享。
 *
 * 声明为 `open` 供 JVM 单测替换执行体（`TrackDownloadManager` 单测不碰真实网络）。
 */
open class OkHttpDownloader @Inject constructor(client: OkHttpClient) {

    /** 流式派生客户端：同 pool/拦截器，readTimeout 归零 */
    private val streamClient: OkHttpClient = client.newBuilder()
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .build()

    /** 一次下载的最终事实 */
    data class Result(
        val bytes: Long,                // .part 落盘总字节（含续传前缀）
        val totalBytes: Long?,          // 预期总长（Content-Length+续传前缀换算；chunked 为 null）
        val contentType: String?,       // 供 §11.3 ext 推导
        val contentDisposition: String?,
        val url: String,                // 重定向后的最终请求 URL
    )

    /** 非 2xx（且非可恢复 416）终败；`code` 供 manager 归因（401→AUTH 等） */
    class HttpFailure(val code: Int, message: String) : IOException("HTTP $code: $message")

    /**
     * 206 Content-Range 起始偏移 ≠ 请求的 resumeFrom——错位续传若直接
     * 追加写会静默拼损坏数据；与 416 同走「清档无 Range 重试一次」恢复。
     */
    private class RangeMismatchException(start: Long, expected: Long) :
        IOException("Content-Range start=$start != resumeFrom=$expected")

    /**
     * 把 [url] 流式写入 [partFile]。
     *
     * - `resumeFrom = partFile.length()`：>0 发 `Range`；206 追加写（先校验
     *   `Content-Range` 起始偏移==resumeFrom，错位/缺失按不可信处理），200
     *   截断重写，416/错位 206 删档后无 Range 重试一次。
     * - [onStart]：响应头到达、写文件之前回调预期总长——manager 在此做存储检查，
     *   抛异常即中止（response 经 use 关闭）。
     * - [onProgress]：每缓冲块回调 `(已落盘字节, 预期总长)`；落库节流由调用侧决定。
     * - 协程取消 → `call.cancel()`，OkHttp 线程以 IOException 收尾。
     */
    open suspend fun download(
        url: String,
        partFile: File,
        onStart: suspend (totalBytes: Long?) -> Unit = {},
        onProgress: suspend (bytes: Long, total: Long?) -> Unit = { _, _ -> },
    ): Result = withContext(Dispatchers.IO) {
        var resumeFrom = partFile.length().coerceAtLeast(0)
        var rangeRetried = false
        while (true) {
            try {
                return@withContext executeOnce(url, partFile, resumeFrom, onStart, onProgress)
            } catch (e: HttpFailure) {
                // 服务端不满足 Range（本地残件可能比资源还长）——清档整下
                if (e.code == HTTP_RANGE_NOT_SATISFIABLE && resumeFrom > 0 && !rangeRetried) {
                    rangeRetried = true
                    partFile.delete()
                    resumeFrom = 0
                    continue
                }
                throw e
            } catch (e: RangeMismatchException) {
                // 错位 206——同 416 语义：清档无 Range 整下
                if (resumeFrom > 0 && !rangeRetried) {
                    rangeRetried = true
                    partFile.delete()
                    resumeFrom = 0
                    continue
                }
                throw e
            }
        }
        @Suppress("UNREACHABLE_CODE")
        error("unreachable")
    }

    private suspend fun executeOnce(
        url: String,
        partFile: File,
        resumeFrom: Long,
        onStart: suspend (Long?) -> Unit,
        onProgress: suspend (Long, Long?) -> Unit,
    ): Result {
        val request = Request.Builder().url(url).apply {
            if (resumeFrom > 0) header("Range", "bytes=$resumeFrom-")
        }.build()
        val call = streamClient.newCall(request)
        // 协程取消桥：取消传播到 OkHttp 线程
        val cancelBridge = coroutineContext[Job]
            ?.invokeOnCompletion { if (it is CancellationException) call.cancel() }
        try {
            call.execute().use { resp ->
                if (resp.code == HTTP_RANGE_NOT_SATISFIABLE) {
                    throw HttpFailure(resp.code, "range not satisfiable")
                }
                if (!resp.isSuccessful) throw HttpFailure(resp.code, resp.message)
                val body = resp.body ?: throw IOException("empty body: $url")
                val append = resp.code == HTTP_PARTIAL && resumeFrom > 0
                if (append) {
                    // 续传校验：Content-Range 起始偏移必须 == resumeFrom，
                    // 错位/缺失一律按不可信处理（抛 RangeMismatch → 清档重下）
                    val start = CONTENT_RANGE_RE
                        .find(resp.header("Content-Range") ?: "")
                        ?.groupValues?.get(1)
                        ?.toLongOrNull()
                    if (start != resumeFrom) {
                        throw RangeMismatchException(start ?: -1L, resumeFrom)
                    }
                }
                val prefix = if (append) resumeFrom else 0L
                val contentLength = body.contentLength().takeIf { it >= 0 }
                val total = contentLength?.plus(prefix)
                onStart(total)
                partFile.parentFile?.mkdirs()
                var written = 0L
                FileOutputStream(partFile, append).use { out ->
                    val buf = ByteArray(CHUNK)
                    while (true) {
                        val n = body.byteStream().read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        written += n
                        onProgress(prefix + written, total)
                    }
                    out.fd.sync()
                }
                return Result(
                    bytes = prefix + written,
                    totalBytes = total,
                    contentType = resp.header("Content-Type"),
                    contentDisposition = resp.header("Content-Disposition"),
                    url = resp.request.url.toString(),
                )
            }
        } finally {
            cancelBridge?.dispose()
        }
    }

    private companion object {
        const val CHUNK = 64 * 1024
        const val HTTP_PARTIAL = 206
        const val HTTP_RANGE_NOT_SATISFIABLE = 416
        // Content-Range: bytes <start>-<end>/<total|*>
        val CONTENT_RANGE_RE = Regex("""(?i)bytes\s+(\d+)-\d+/(\d+|\*)""")
    }
}
