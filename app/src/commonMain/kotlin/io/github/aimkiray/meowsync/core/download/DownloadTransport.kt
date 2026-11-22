package io.github.aimkiray.meowsync.core.download

import io.ktor.client.network.sockets.SocketTimeoutException
import kotlinx.coroutines.CancellationException
import okio.IOException

/**
 * A transport may append only to a verified part, after validating the server's complete 206 tail.
 * onStart reports resource length and bytes still needed separately; throwing aborts the transfer.
 * onProgress includes the retained prefix. A cancelled transfer must not publish a final file.
 */
interface DownloadTransport {
    suspend fun download(
        url: String,
        partFile: PlatformFile,
        onStart: suspend (totalBytes: Long?) -> Unit = {},
        onProgress: suspend (bytes: Long, total: Long?) -> Unit = { _, _ -> },
    ): DownloadResult

    /**
     * D4 扩展口：`onStart` 增报 `remainingBytes`（尚需写入字节数）——
     * 206 续传 = Content-Length 余量（盘上前缀不重复计），200/无 Range
     * = Content-Length 全长；chunked 时 `totalBytes`/`remainingBytes` 同 null。
     *
     * 默认实现桥回一参 `onStart` 旧口（remaining=total——与拆分前逐位等价，
     * 即 iOS 传输层跟进前的原语义）；Android `OkHttpDownloadTransport` 覆盖
     * 本口报真余量。两 overload 同名 `onStart` 参数——按 lambda arity 分派：
     * 一参 lambda → 旧口，二参 lambda → 本口。
     */
    suspend fun download(
        url: String,
        partFile: PlatformFile,
        onStart: suspend (totalBytes: Long?, remainingBytes: Long?) -> Unit,
        onProgress: suspend (bytes: Long, total: Long?) -> Unit,
    ): DownloadResult =
        download(url, partFile, { total -> onStart(total, total) }, onProgress)

    /** Passes the validator-bound part identity to platform transports. */
    suspend fun download(
        url: String,
        partFile: PlatformFile,
        resumeGate: DownloadResumeGate?,
        onStart: suspend (totalBytes: Long?, remainingBytes: Long?) -> Unit,
        onProgress: suspend (bytes: Long, total: Long?) -> Unit,
    ): DownloadResult =
        download(url, partFile, onStart, onProgress)
}

class DownloadResumeGate internal constructor(internal val lineage: DownloadLineage)

/** [bytes] is the actual complete part length; [totalBytes] is the resource length if known. */
data class DownloadResult(
    val bytes: Long,                // .part 落盘总字节（含续传前缀）
    val totalBytes: Long?,          // 资源全长（206 从 Content-Range 取得；未知为 null）
    val contentType: String?,       // 供 §11.3 ext 推导
    val contentDisposition: String?,
    val url: String,                // 重定向后的最终请求 URL
)

/**
 * 非 2xx（且非可恢复 416）终败；`code` 供引擎归因。
 * [authMarked]：响应带 `x-ms-auth: required`（头名大小写不敏感，传输层
 * 提取——D8）——SPEC §6.6 仅 `401 + x-ms-auth: required` 判会话失效，
 * 引擎据此 `401 && authMarked → AUTH`，裸 401 → `HTTP_401`（登录密码错
 * 等不误归因 AUTH）。
 * [retryable]：失败可重试位（F-03 建模预备——消费侧接线在后续批次）。
 * 按引擎 `errorReason` 现行词表填：HTTP_4xx 段确定性败 → false
 * （AUTH 含其中——authMarked 仅 401 有意义，天然落 4xx 桶）；5xx 服务端
 * 瞬态 → true。产出点默认按 `code` 派生即可，个别语义可显式覆写。
 */
open class DownloadHttpException(
    val code: Int,
    message: String,
    val authMarked: Boolean = false,
    val retryable: Boolean = code !in 400..499,
) : IOException("HTTP $code: $message")

/**
 * 206 `Content-Range` 起始偏移 ≠ 请求的 resumeFrom——错位续传若直接
 * 追加写会静默拼损坏数据；传输层按「清档无 Range 重试一次」恢复，
 * 再发仍错位才上抛（引擎按 `IO:` 类归因）。
 *（自 `OkHttpDownloader` 私有件上提——iOS 传输层同义私有副本
 * `IosUrlSessionDownloadTransport.RangeMismatchException` 已收敛本类。）
 */
open class DownloadRangeMismatchException(start: Long, expected: Long) :
    IOException("Content-Range start=$start != resumeFrom=$expected")


/**
 * 下载失败可重试性统一判别（F-03 `retryable` 建模——本批只产类型位，
 * `TrackDownloadManager`/UI 的重试分流接线在后续批次）：
 * - [DownloadHttpException]：随自身 [DownloadHttpException.retryable]
 *   （HTTP_4xx/AUTH → false；5xx 服务端瞬态 → true；词表边界钉死——
 *   `code < 200 || code in 300..399` 亦按「非 2xx 失败 → retryable=true」
 *   落桶，不另行发明行为）
 * - [DownloadUnplayableException]：false（曲目确定性不可播）
 * - [CancellationException]：false（协程取消非失败——引擎不上 errorReason）
 * - [DownloadRangeMismatchException]：false——「清档无 Range 重试一次」
 *   预算已在传输层烧掉，二次错位按确定性败（重启即再清档恢复）
 * - `InterruptedIOException` 及其子类：false——IO 中断/取消诱导表面化，
 *   重试复活被取消传输无意义。公共型在 commonMain 无可名入口（ktor
 *   `io.ktor.client.network.sockets.InterruptedIOException` expect 的 JVM
 *   actual 为 internal typealias，okio/kotlinx-io 均无此型），按等价口径
 *   截流：公开可名子类 [SocketTimeoutException] 走 `is` 判（JVM actual
 *   = `java.net.SocketTimeoutException`，即 `java.io.InterruptedIOException`
 *   子类；nonJvm actual 同为 ktor InterruptedIOException 子类），裸类本形
 *   按 `simpleName == "InterruptedIOException"` 名钉（JVM `java.io.` 与
 *   ktor nonJvm actual 同名）
 * - 其余 [IOException]（网络断连/超时等未类型化传输失败）：true——对齐
 *   `errorReason` 现行 NETWORK/`IO:` 归类的可恢复语义；唯 `message` 含
 *   "Canceled"/"cancelled"（大小写不敏感）的取消诱导形 → false；
 *   INSUFFICIENT_STORAGE 细分随失败 codec 波次再钉
 * - 非传输面 Throwable（编程错误等）：false——重试无意义
 *
 * 接线注记（评审批注）：本谓词只按类型/消息词表截流，**不查协程 job 态**——
 * 引擎 `call.cancel()` 收尾的取消以 `IOException("Canceled")`/
 * `InterruptedIOException` 等形回流，词表之外仍可能有漏网取消形；消费侧
 * （F-03 重试分流）按本位自动重试前须先以 job 活跃态/暂停标记再截一道
 * ——被取消下载不得复活。
 */
val Throwable.isRetryableDownloadFailure: Boolean
    get() = when (this) {
        is CancellationException -> false
        is DownloadHttpException -> retryable
        is DownloadUnplayableException -> false
        is DownloadRangeMismatchException -> false
        is SocketTimeoutException -> false
        is IOException -> when {
            // InterruptedIOException 本形——commonMain 无可名公共型（ktor
            // expect 的 JVM actual 为 internal typealias），按类名钉死；
            // 其子类以公开可名口 [SocketTimeoutException] 承接（上一条已截）
            this::class.simpleName == "InterruptedIOException" -> false
            // 取消诱导 IO——`call.cancel()` 收尾的 "Canceled" 及英式 "cancelled"
            // 表面化形（SSLException-cancelled 同口径）按取消截流
            message?.contains("Canceled", ignoreCase = true) == true -> false
            message?.contains("cancelled", ignoreCase = true) == true -> false
            else -> true
        }
        else -> false
    }

/** No part of an untrusted or signed download URL belongs in diagnostics. */
internal fun redactUrlForLog(url: String): String =
    when {
        url.startsWith("https://", ignoreCase = true) -> "https://[redacted]"
        url.startsWith("http://", ignoreCase = true) -> "http://[redacted]"
        else -> "[redacted URL]"
    }
