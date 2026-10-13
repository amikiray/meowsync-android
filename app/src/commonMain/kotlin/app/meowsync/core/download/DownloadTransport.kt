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

/** 日志 URL 截尾长度（防超长链接刷爆日志） */
internal const val LOG_URL_TAIL = 72

private const val AUDIO_PROXY_PATH = "/audio-proxy/"

/** `/audio-proxy/` 之后保留的定位前缀长度（`t/` + token 前 6） */
private const val AUDIO_PROXY_TAIL_KEEP = 8

/**
 * 下载日志 URL 脱敏（G4 收口）：vault 凭证在 `/audio-proxy/t/<32 字符
 * token>` 尾段——全量落日志=凭证留痕。命中 `/audio-proxy/` 只记到 token
 * 前 6 字符 + `…`（`file=`/`resumeFrom` 已够定位）；未命中按
 * [LOG_URL_TAIL] 截尾（外部 provider 直链防刷爆同口径）。
 */
internal fun redactUrlForLog(url: String): String {
    val idx = url.indexOf(AUDIO_PROXY_PATH)
    if (idx < 0) return url.takeLast(LOG_URL_TAIL)
    val headEnd = idx + AUDIO_PROXY_PATH.length
    val keep = minOf(AUDIO_PROXY_TAIL_KEEP, url.length - headEnd)
    return url.take(headEnd + keep) + "…"
}
