@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package io.github.aimkiray.meowsync.core.download

import io.ktor.http.Url
import io.ktor.http.encodedPath
import io.github.aimkiray.meowsync.core.network.SESSION_AUTH_HEADER
import io.github.aimkiray.meowsync.core.network.isSessionAuthMarked
import kotlinx.coroutines.CancellationException
import okio.IOException
import platform.Foundation.NSError
import platform.Foundation.NSHTTPURLResponse
import platform.Foundation.NSPOSIXErrorDomain
import platform.Foundation.NSURLErrorCancelled
import platform.Foundation.NSURLErrorCannotCreateFile
import platform.Foundation.NSURLErrorCannotMoveFile
import platform.Foundation.NSURLErrorCannotWriteToFile
import platform.Foundation.NSUnderlyingErrorKey

// ── 纯判定面（internal——iosTest 直测钉面，判定面微切口提取件）──
// 以下符号自 `IosUrlSessionDownloadTransport` 的 `private` 成员/companion/
// 文件尾段 **逐字提取**：唯一差异为可见性（private→internal/文件顶层
// private）与 `serverUrlProvider` 读口入参化（serverHostPortMatch 的 base
// 参数）；判定逻辑、分支序、留痕一字未改。
// iosTest 为 iosMain friend 模块，internal 可直接钉测。
// HTTP_PARTIAL/HTTP_RANGE_NOT_SATISFIABLE 现为 internal——
// `classifyDownloadResponse`（IosUrlSessionTransfer.kt）跨文件裸名引用。

internal const val HTTP_PARTIAL = 206
internal const val HTTP_RANGE_NOT_SATISFIABLE = 416

/** G5：`NSPOSIXErrorDomain` 底层 errno——`ENOSPC`=28（Darwin 全平台同值） */
private const val POSIX_ENOSPC = 28L

// D8 §6.6 会话失效判定头收敛 common `SessionAuthMarker`
//（SESSION_AUTH_HEADER/isSessionAuthMarked——调用点经下方
// `isAuthMarked` 薄委托接入，与 SessionExpiryInterceptor/OkHttpDownloader/
// MeowSyncTransport 同单源）

// Content-Range 起始偏移正则收敛 common `DownloadTransport.kt` 顶层
// internal CONTENT_RANGE_RE（同包裸名直用，`contentRangeStart` 语义不变）

/**
 * 416 清档重试门（`download()` catch 段提取）：服务端不满足 Range 且
 * 本地有残件（resumeFrom>0）且一次性预算未耗 → 放行一次清档整下。
 * resumeFrom==0 的 416 为终败（无残件可清，重发同请求无意义）。
 */
internal fun shouldRetryRangeNotSatisfiable(
    code: Int,
    resumeFrom: Long,
    rangeRetried: Boolean,
): Boolean =
    code == HTTP_RANGE_NOT_SATISFIABLE && resumeFrom > 0 && !rangeRetried

/**
 * 错位 206 清档重试门（同 416 语义，一次性预算）：resumeFrom==0 的野生
 * 206 同路径重发一次（同请求再发，惯性错响第二次即抛）。
 */
internal fun shouldRetryRangeMismatch(rangeRetried: Boolean): Boolean = !rangeRetried

/**
 * `Content-Range` 起始偏移解析（classify 206 校验提取件）：头缺失/畸形 →
 * null（调用点按不可信 RangeMismatch 清档整下）。
 */
internal fun contentRangeStart(headerValue: String?): Long? =
    CONTENT_RANGE_RE
        .find(headerValue ?: "")
        ?.groupValues?.get(1)
        ?.toLongOrNull()

/**
 * G5：磁盘满判定——file-op 错误码（`NSURLErrorCannotCreateFile`/
 * `CannotWriteToFile`/`CannotMoveFile`：daemon 建 tmp、写体、移件
 * 失败面）或 `NSUnderlyingErrorKey` 链上任一级 `NSPOSIXErrorDomain`
 * `ENOSPC`(28——底层 errno 原样上卷)。
 */
internal fun NSError.isDiskFullError(): Boolean {
    if (code == NSURLErrorCannotCreateFile ||
        code == NSURLErrorCannotWriteToFile ||
        code == NSURLErrorCannotMoveFile
    ) return true
    var cur: NSError? = this
    while (cur != null) {
        if (cur.domain == NSPOSIXErrorDomain && cur.code == POSIX_ENOSPC) return true
        cur = cur.userInfo[NSUnderlyingErrorKey] as? NSError
    }
    return false
}

/**
 * D8：会话失效标记——响应头 `x-ms-auth: required`（谓词本体收敛 common
 * `isSessionAuthMarked`，与 android `OkHttpDownloader.isAuthMarked`、
 * `SessionExpiryInterceptor`、`MeowSyncTransport` 同单源口径；
 * `NSHTTPURLResponse` 头名查询本身大小写不敏感）。SPEC §6.6 仅
 * `401 + x-ms-auth: required` 判会话失效，裸 401（登录密码错/provider
 * 直链鉴权）不误归 AUTH。iosTest 钉面保留本薄委托形。
 */
internal fun NSHTTPURLResponse.isAuthMarked(): Boolean =
    isSessionAuthMarked(valueForHTTPHeaderField(SESSION_AUTH_HEADER))

/**
 * `Url.sameServerAs` 口径（`MeowSyncTransport` 私有同源——host+port 精确
 * 匹配，ktor `Url.port` 为生效端口）+ `/ping` 豁免（本传输不打探活路径，
 * 豁免为口径对齐的防御位）。非命中 → null。
 * base 为调用点入参（入参化仅 iosTest 钉面切口——**不等于**防重读：
 * `serverHostPort` 每次调用现读 `serverUrlProvider.currentHttpUrlString()`，
 * 应答到手时 base 或已切换）。TOCTOU 防位在返回侧——命中返回 req 侧
 * 实拍 `req.host to req.port`（记账坐标取自应答实际所属请求，不取
 * 当时的 base 重读值）；base 已切换则匹配落空 → null，旧应答不会
 * 记到新 host 名下。
 */
internal fun serverHostPortMatch(baseUrlString: String?, requestUrl: String): Pair<String, Int>? {
    val base = baseUrlString
        ?.let { runCatching { Url(it) }.getOrNull() } ?: return null
    val req = runCatching { Url(requestUrl) }.getOrNull() ?: return null
    if (req.host != base.host || req.port != base.port || req.encodedPath == "/ping") {
        return null
    }
    return req.host to req.port
}

/**
 * NSError → Throwable 归因映射（自 `IosUrlSessionDownloadTransport` 私有
 * 成员扩展逐字提取）——`didCompleteWithError` 的 `error` 统一经本件归口。
 */
internal fun NSError.toThrowable(): Throwable =
    if (code == NSURLErrorCancelled) {
        // 我方主动 Cancel 的归因先于本路径生效（abortError 优先），到达
        // 此处的 Cancelled 只剩外部/系统取消——先映射协程取消语义，
        // finish() 按 `!aborted` 再判定改映射 IOException（N2 归因）
        CancellationException("download task cancelled")
    } else if (isDiskFullError()) {
        // G5：daemon 写盘失败（downloadTask 体由 daemon 落 tmp、didFinish
        // 移件）——本地化文案不含 "ENOSPC"/"No space left"，显式注入
        // 归因串对齐引擎 `isStorageFull` 口径（→INSUFFICIENT_STORAGE
        // 而非通用 FAILED；`InsufficientStorageException` 已 internal
        // 可见（DownloadFailureVocab.kt），类型直抛同命中词表位——
        // 本处沿用 ENOSPC 文案针原口径，与 android 归因面一致）
        IOException("NSURLSession error $code ($domain): ENOSPC: $localizedDescription")
    } else {
        IOException("NSURLSession error $code ($domain): $localizedDescription")
    }
