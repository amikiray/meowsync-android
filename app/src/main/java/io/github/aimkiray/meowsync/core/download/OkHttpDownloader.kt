package io.github.aimkiray.meowsync.core.download

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit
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
open class OkHttpDownloader(client: OkHttpClient) {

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

    /**
     * 非 2xx（且非可恢复 416）终败；`code` 供 manager 归因（401→AUTH 等）。
     * [authMarked]：响应带 `x-ms-auth: required`（D8——SPEC §6.6 会话失效
     * 判定面；裸 401 无此头不归 AUTH）。
     */
    class HttpFailure(
        val code: Int,
        message: String,
        val authMarked: Boolean = false,
    ) : IOException("HTTP $code: $message")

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
     *   `Content-Range` 起始偏移==resumeFrom，错位/缺失按不可信处理；
     *   N-d：未发 Range 却收 206 亦按错位），200 截断重写，416/错位 206
     *   删档后无 Range 重试一次。
     * - [onStart]：响应头到达、写文件之前回调 `(预期总长, 尚需写入字节)`——
     *   206 续传时总长含盘上前缀而余量仅 Content-Length（D4：存储门按
     *   剩余量判，防大文件续传被全长误毙 INSUFFICIENT_STORAGE）；chunked
     *   响应两值同 null。manager 在此做存储检查，抛异常即中止
     *   （response 经 use 关闭）。
     * - [onProgress]：每缓冲块回调 `(已落盘字节, 预期总长)`；落库节流由调用侧决定。
     * - 协程取消 → `call.cancel()`，OkHttp 线程以 IOException 收尾。
     */
    open suspend fun download(
        url: String,
        partFile: File,
        onStart: suspend (totalBytes: Long?, remainingBytes: Long?) -> Unit = { _, _ -> },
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
                // 错位 206——同 416 语义：清档无 Range 整下；
                // resumeFrom==0 时同路径重发一次（同请求再发，惯性错响第二次即抛）
                if (!rangeRetried) {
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
        onStart: suspend (Long?, Long?) -> Unit,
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
                    throw HttpFailure(resp.code, "range not satisfiable", resp.isAuthMarked())
                }
                if (!resp.isSuccessful) {
                    throw HttpFailure(resp.code, resp.message, resp.isAuthMarked())
                }
                val body = resp.body ?: throw IOException("empty body: $url")
                if (resp.code == HTTP_PARTIAL) {
                    // 续传校验：Content-Range 起始偏移必须 == resumeFrom——
                    // N-d：未发 Range（resumeFrom==0）却回 206 同样按错位处理，
                    // 该响应体只是资源后缀段，当全量写即产出截断数据；
                    // 错位/缺失一律抛 RangeMismatch → 清档重下
                    val start = CONTENT_RANGE_RE
                        .find(resp.header("Content-Range") ?: "")
                        ?.groupValues?.get(1)
                        ?.toLongOrNull()
                    if (start != resumeFrom) {
                        throw RangeMismatchException(start ?: -1L, resumeFrom)
                    }
                }
                // 校验通过后 206 的 start 必 == resumeFrom；>0 才续写，=0 全量写
                val append = resp.code == HTTP_PARTIAL && resumeFrom > 0
                val prefix = if (append) resumeFrom else 0L
                val contentLength = body.contentLength().takeIf { it >= 0 }
                val total = contentLength?.plus(prefix)
                // D4：onStart 第二参 = 尚需写入字节（=Content-Length——206 续传
                // 时总长含盘上 prefix，余量仅本次传输部分；200 截断重写时
                // prefix=0 两者同值）。chunked → 双 null（存储门放行旧语义）。
                onStart(total, contentLength)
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

    /** D8：会话失效标记——`x-ms-auth: required`（头名/值均大小写不敏感，§6.6 同口径） */
    private fun okhttp3.Response.isAuthMarked(): Boolean =
        header(AUTH_HEADER).equals(AUTH_REQUIRED, ignoreCase = true)

    private companion object {
        const val CHUNK = 64 * 1024
        const val HTTP_PARTIAL = 206
        const val HTTP_RANGE_NOT_SATISFIABLE = 416
        // §6.6 会话失效判定头（与 SessionExpiryInterceptor 同名同值）
        const val AUTH_HEADER = "x-ms-auth"
        const val AUTH_REQUIRED = "required"
        // Content-Range: bytes <start>-<end>/<total|*>
        val CONTENT_RANGE_RE = Regex("""(?i)bytes\s+(\d+)-\d+/(\d+|\*)""")
    }
}
