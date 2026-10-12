package app.meowsync.core.download

import okio.IOException

/**
 * T4 下载传输语义面：`DownloadEngine` 对 HTTP 执行体的唯一依赖。
 *
 * - Android actual：`OkHttpDownloadTransport` 薄包 `OkHttpDownloader`
 *   （OkHttp `execute()` 流式 + Range 续传——连接池/拦截器链共享，行为零变化）；
 * - iOS actual：Phase-4 D1 `NSURLSession` background 实现（`.part`+Range 语义复刻）。
 *
 * 语义契约（与 `OkHttpDownloader` 现行行为逐条对齐）：
 * - `resumeFrom = partFile` 已落盘字节：>0 发 `Range: bytes=<n>-`；
 *   206 追加写（Content-Range 起始偏移必须 == resumeFrom，错位/缺失按不可信
 *   清档重试一次），200 截断重写，416 清档后无 Range 重试一次；
 * - [onStart]：响应头到达、写盘前回调预期总长——实现方在此挂存储门，
 *   抛异常即中止（响应体关闭）；
 * - [onProgress]：每缓冲块回调 `(已落盘字节, 预期总长)`；落库节流归调用侧；
 * - 协程取消须传播中止传输。
 */
interface DownloadTransport {
    suspend fun download(
        url: String,
        partFile: PlatformFile,
        onStart: suspend (totalBytes: Long?) -> Unit = {},
        onProgress: suspend (bytes: Long, total: Long?) -> Unit = { _, _ -> },
    ): DownloadResult
}

/** 一次下载的最终事实 */
data class DownloadResult(
    val bytes: Long,                // .part 落盘总字节（含续传前缀）
    val totalBytes: Long?,          // 预期总长（Content-Length+续传前缀换算；chunked 为 null）
    val contentType: String?,       // 供 §11.3 ext 推导
    val contentDisposition: String?,
    val url: String,                // 重定向后的最终请求 URL
)

/** 非 2xx（且非可恢复 416）终败；`code` 供引擎归因（401→AUTH 等） */
open class DownloadHttpException(val code: Int, message: String) :
    IOException("HTTP $code: $message")
