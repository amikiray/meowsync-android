package io.github.aimkiray.meowsync.core.download

import io.ktor.client.network.sockets.SocketTimeoutException
import kotlinx.coroutines.CancellationException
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
 * - `onStart`：响应头到达、写盘前回调预期总长——实现方在此挂存储门，
 *   抛异常即中止（响应体关闭）。二参扩展形（下方 overload）增报
 *   `remainingBytes`=尚需写入字节数（D4：206 续传时总长含盘上前缀，
 *   存储门按全长判会把大文件续传误毙 INSUFFICIENT_STORAGE）；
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

    /**
     * N8 `.resume` 血缘门扩展口（iOS downloadTask 净荷轨 resumeData——
     * `.part`+Range 续传面无此工件）：语义同上方二参 `download`，
     * `resumeGate=null` 时逐位等价。默认桥忽略门参——android
     * `OkHttpDownloadTransport` 与测试 fake 无需跟进。
     */
    suspend fun download(
        url: String,
        partFile: PlatformFile,
        resumeGate: DownloadResumeGate?,
        onStart: suspend (totalBytes: Long?, remainingBytes: Long?) -> Unit,
        onProgress: suspend (bytes: Long, total: Long?) -> Unit,
    ): DownloadResult =
        download(url, partFile, onStart, onProgress)
}

/**
 * N8 `.resume` 血缘门参数——`resumeData` 工件与「当前行代际」的血缘判据。
 * `.resume` 内嵌旧请求 URL 字节流、无 URL 血缘可校验（签名/短链逐轮轮换，
 * 比对不可靠），改用**时间界标**：行当前代际的首个夺行戳（`.tmp/<safe>.epoch`
 * 落盘件，`DownloadLayout.markResumeEpochIfAbsent` 维护——行删除经
 * `sweeper.deleteFor` 连戳同清，新代际重立）。
 *
 * - [consumeBarrier]：消费界标（`.epoch` 现戳）。`.resume` 落盘 mtime 或
 *   内嵌产出代际 claim 戳**早于**此戳 → 陈旧死信（已删行重建残件——
 *   `cancelByProducingResumeData`/`didCompleteWithError` 的 resumeData
 *   回调异步晚于 `deleteFor` 扫件的竞窗产物），清除走整下；`>=` 放行。
 * - [claimStamp]：本 attempt 的夺行戳（`markRunningIfQueued` 的 `now`）——
 *   persist 侧随信封落盘（产出代际自证）。
 * - [rowDeleted]：惰性判「行代际已推进过本 claim」——`.epoch` 戳 >
 *   claimStamp ⇒ 行已删重建（旧 claim 的迟到 resumeData 回调径不落盘，
 *   防陈旧凭据复活）。
 *
 * 时钟同源：claim/界标戳取引擎 `clock()`（iOS `epochMillisNow` 墙钟），
 * mtime 取 `FileSystem.metadata.lastModifiedAtMillis`（同域 epoch ms）。
 */
class DownloadResumeGate(
    val consumeBarrier: Long,
    val claimStamp: Long,
    val rowDeleted: () -> Boolean,
)

/** 一次下载的最终事实 */
data class DownloadResult(
    val bytes: Long,                // .part 落盘总字节（含续传前缀）
    val totalBytes: Long?,          // 预期总长（Content-Length+续传前缀换算；chunked 为 null）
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
 * `Content-Range: bytes <start>-<end>/<total|*>` 起始偏移解析正则——
 * android `OkHttpDownloader` 206 校验与 iOS `contentRangeStart` 共用
 *（两端同值私有副本收敛单源）：`(?i)` 大小写不敏感、`find` 非锚定
 *（前导空白容忍）、`\d+` 拒负号/缺 end/缺 total 判不可信（同 iosTest
 * `contentRangeStart` 钉面口径）。
 */
internal val CONTENT_RANGE_RE = Regex("""(?i)bytes\s+(\d+)-\d+/(\d+|\*)""")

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
