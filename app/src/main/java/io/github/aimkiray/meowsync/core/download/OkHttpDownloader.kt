package io.github.aimkiray.meowsync.core.download

import io.github.aimkiray.meowsync.core.network.SESSION_AUTH_HEADER
import io.github.aimkiray.meowsync.core.network.isSessionAuthMarked
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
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

    /** 流式派生客户端：总耗时不限（callTimeout=0），但设有限包间读超时防死 TCP 永久占槽 */
    private val streamClient: OkHttpClient = client.newBuilder()
        .callTimeout(0, TimeUnit.MILLISECONDS)
        .readTimeout(STREAM_READ_TIMEOUT_SEC, TimeUnit.SECONDS)
        .build()

    /**
     * 非 2xx（且非可恢复 416）终败——F-01 收敛为 common
     * `DownloadHttpException` 薄别名（子类），`code`/`authMarked` 双带供
     * manager 归因（401→AUTH 等），`retryable` 随基类按 code 派生；
     * `OkHttpDownloadTransport` 不再做异常翻译直通上抛。
     * [authMarked]：响应带 `x-ms-auth: required`（D8——SPEC §6.6 会话失效
     * 判定面；裸 401 无此头不归 AUTH）。
     */
    class HttpFailure(
        code: Int,
        message: String,
        authMarked: Boolean = false,
    ) : DownloadHttpException(code, message, authMarked)

    open suspend fun download(
        url: String,
        partFile: File,
        onStart: suspend (totalBytes: Long?, remainingBytes: Long?) -> Unit = { _, _ -> },
        onProgress: suspend (bytes: Long, total: Long?) -> Unit = { _, _ -> },
    ): DownloadResult = downloadWithLineage(url, partFile, null, onStart, onProgress)

    internal suspend fun downloadWithLineage(
        url: String,
        partFile: File,
        lineage: DownloadLineage?,
        onStart: suspend (Long?, Long?) -> Unit,
        onProgress: suspend (Long, Long?) -> Unit,
    ): DownloadResult = withContext(Dispatchers.IO) {
        var validator = lineage?.read()
        var resumeFrom = if (validator != null) partFile.diskLength() ?: 0L else 0L
        var rangeRetried = false
        while (true) {
            try {
                return@withContext executeOnce(url, partFile, resumeFrom, validator, lineage, onStart, onProgress)
            } catch (e: IOException) {
                coroutineContext.ensureActive()
                if (e is DownloadLengthException) {
                    lineage?.clear()
                    partFile.removeDownloadPart()
                }
                if (rangeRetried || (e !is DownloadRangeMismatchException &&
                        !(e is HttpFailure && e.code == HTTP_RANGE_NOT_SATISFIABLE && resumeFrom > 0))
                ) throw e
                lineage?.clear()
                partFile.removeDownloadPart()
                rangeRetried = true
                resumeFrom = 0L
                validator = null
            }
        }
        @Suppress("UNREACHABLE_CODE")
        error("unreachable")
    }

    private suspend fun executeOnce(
        url: String,
        partFile: File,
        resumeFrom: Long,
        validator: ResumeValidator?,
        lineage: DownloadLineage?,
        onStart: suspend (Long?, Long?) -> Unit,
        onProgress: suspend (Long, Long?) -> Unit,
    ): DownloadResult {
        val request = Request.Builder().url(url).header("Accept-Encoding", "identity").apply {
            if (resumeFrom > 0) {
                header("Range", "bytes=$resumeFrom-")
                header("If-Range", checkNotNull(validator).etag)
            }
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
                if (resp.code != 200 && resp.code != HTTP_PARTIAL) {
                    throw HttpFailure(resp.code, "unexpected response status", resp.isAuthMarked())
                }
                val body = resp.body
                val partial = resp.code == HTTP_PARTIAL
                val etag = resp.headers.values("ETag").singleOrNull()
                val direct = resp.priorResponse == null && resp.request.url == request.url
                if (partial && resumeFrom > 0 && (!direct || etag != validator?.etag ||
                        partFile.diskLength() != resumeFrom)
                ) throw DownloadRangeMismatchException(-1, resumeFrom)
                val encoding = resp.header("Content-Encoding")
                if (encoding != null && !encoding.equals("identity", ignoreCase = true)) {
                    if (partial) throw DownloadRangeMismatchException(-1, resumeFrom)
                    throw IOException("unsupported download content encoding")
                }
                val lengths = resp.headers.values("Content-Length")
                val headerLength = lengths.singleOrNull()?.toLongOrNull()?.takeIf { it >= 0 }
                val reportedLength = body.contentLength().takeIf { it >= 0 }
                if (lengths.isNotEmpty() && (headerLength == null ||
                        (reportedLength != null && reportedLength != headerLength))
                ) {
                    if (partial) throw DownloadRangeMismatchException(-1, resumeFrom)
                    throw DownloadLengthException()
                }
                val length = headerLength ?: reportedLength
                val prefix = if (partial) resumeFrom else 0L
                val total = if (partial) {
                    completeRangeTotal(resp.headers.values("Content-Range").singleOrNull(), prefix, length, validator?.total)
                } else length
                val remaining = total?.minus(prefix)
                onStart(total, remaining)
                if (prefix == 0L) {
                    // Invalidate the old marker before replacing any bytes.
                    lineage?.clear()
                    partFile.removeDownloadPart()
                    if (direct) lineage?.record(etag, total)
                }
                partFile.parentFile?.mkdirs()
                var written = 0L
                FileOutputStream(partFile, prefix > 0).use { out ->
                    val input = body.byteStream()
                    val buf = ByteArray(CHUNK)
                    while (true) {
                        coroutineContext.ensureActive()
                        val n = input.read(buf)
                        if (n < 0) break
                        if (remaining != null && n > remaining - written) throw DownloadLengthException()
                        out.write(buf, 0, n)
                        written += n
                        onProgress(prefix + written, total)
                    }
                    out.fd.sync()
                }
                val bytes = partFile.diskLength() ?: throw DownloadLengthException()
                if (bytes != prefix + written || (total != null && bytes != total)) {
                    // A short, validator-bound prefix can still be resumed.
                    if (bytes == prefix + written && total != null && bytes < total && lineage?.read() != null) {
                        throw IOException("short download response")
                    }
                    throw DownloadLengthException()
                }
                return DownloadResult(
                    bytes = bytes,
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

    /** D8：会话失效标记——`x-ms-auth: required`（头名/值均大小写不敏感，谓词本体见 common `isSessionAuthMarked`，§6.6 同口径） */
    private fun okhttp3.Response.isAuthMarked(): Boolean =
        isSessionAuthMarked(header(SESSION_AUTH_HEADER))

    private companion object {
        const val STREAM_READ_TIMEOUT_SEC = 60L
        const val CHUNK = 64 * 1024
        const val HTTP_PARTIAL = 206
        const val HTTP_RANGE_NOT_SATISFIABLE = 416
    }
}
