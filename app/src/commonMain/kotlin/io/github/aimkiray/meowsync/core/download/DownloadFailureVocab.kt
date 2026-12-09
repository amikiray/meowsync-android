package io.github.aimkiray.meowsync.core.download

import okio.IOException

/**
 * 失败归因 → `error` 列词表 与 FAILED 行重试门 的纯判定面（自
 * `TrackDownloadManager` 平移——产出/消费同文件共址的 F-01 口径保持，
 * 词表增改只须同步本文件内两侧映射）。
 *
 * 落库字面量被 `DownloadStateMachineTest` 等值断言钉死
 * （"AUTH"/"HTTP_n"/"UNPLAYABLE:*"/"IO:*"/"INSUFFICIENT_STORAGE"/"NETWORK"）
 * ——词表扩位即破测试。
 */

/** 存储不足终败标记（§11.4 error=INSUFFICIENT_STORAGE） */
internal class InsufficientStorageException : IOException("insufficient storage")

private const val HTTP_UNAUTHORIZED = 401

/**
 * §11.4 失败归因 → `error` 列词表。落库字面量被 `DownloadStateMachineTest`
 * 等值断言钉死（"AUTH"/"HTTP_n"/"UNPLAYABLE:*"/"IO:*"/"INSUFFICIENT_STORAGE"/
 * "NETWORK"）——词表扩位即破测试，故 F-03 retryable 位不改列扩位：
 * 本词表与失败类型一一对应，即 `isRetryableDownloadFailure` 的持久化投影面，
 * 消费侧重判谓词 [downloadErrorRetryable] 同文件共址（F-01 上提收敛——
 * 行级 `DownloadRowUi.retryable` 闸与批量 `retryFailed()` 同一函数源）
 * ——词表增改须同步对侧映射。
 */
internal fun errorReason(e: Throwable, offline: Boolean): String = when {
    e.isStorageFull() -> "INSUFFICIENT_STORAGE"
    offline -> TrackDownloadManager.ERR_NETWORK
    e is DownloadHttpException ->
        // D8：SPEC §6.6——仅 401 + x-ms-auth: required 判会话失效；
        // 裸 401（登录密码错、provider 直链鉴权等）记 HTTP_401 不误归 AUTH
        if (e.code == HTTP_UNAUTHORIZED && e.authMarked) "AUTH" else "HTTP_${e.code}"
    e is DownloadUnplayableException -> "UNPLAYABLE:${e.reason}"
    else -> "IO:${e.brief()}"
}

/** ENOSPC 归因：因链任一 IOException 消息含 "ENOSPC"/"No space left" → 存储不足 */
internal fun Throwable.isStorageFull(): Boolean =
    generateSequence(this) { it.cause }.any {
        it is InsufficientStorageException ||
            (it is IOException && it.message?.let { m ->
                m.contains("ENOSPC") || m.contains("No space left", ignoreCase = true)
            } == true)
    }

internal fun Throwable.brief(): String =
    (message ?: this::class.simpleName ?: "Throwable").take(64)

/**
 * FAILED 行重试可行性——`Throwable.isRetryableDownloadFailure`（F-03 类型位）
 * 在持久化 `error` 词表上的消费侧重判（DB schema/词表零改动：
 * `DownloadStateMachineTest` 对落库字面量 `"AUTH"`/`"HTTP_401"`/`"HTTP_503"`/
 * `"IO:disk gone"`/`"UNPLAYABLE:UNLOCK_FAILED"`/`"INSUFFICIENT_STORAGE"`/
 * `"NETWORK"` 的等值断言钉死词表，扩位即破；而词表与失败类型一一对应，
 * 按同口径重判即还原类型位）：
 * - `AUTH`/`UNPLAYABLE:*` → false（会话失效须重登 / 内容侧确定性不可播——
 *   重试必再败）
 * - `HTTP_n` → `n !in 400..499`（同 `DownloadHttpException.retryable` 的
 *   code 派生；非数字后缀 → true——未知码不藏重试口）
 * - `IO:<brief>` → true，截流类型位 IOException 桶的两款已知例外：
 *   `Content-Range start` 前缀 = `DownloadRangeMismatchException` 二次错位
 *   （「清档无 Range 重试一次」预算已在传输层烧掉）、brief 含
 *   "Canceled"/"cancelled" = 取消诱导表面化（`call.cancel()` 收尾回流形）。
 *   `SocketTimeout`/`InterruptedIOException` 本形与编程错误的 brief 同可重试
 *   IO 不可分（brief 仅留 64 字符消息头、类型信息不随词表持久化）——放行：
 *   真实超时重试常可成，残余误放行代价不高于原「统一重试」现状
 * - `INSUFFICIENT_STORAGE`/`NETWORK`/`ERR:*`/未知词 → true（清出空间即可
 *   重试；NETWORK 仅挂 PAUSED 行不经本判；未识别词保守放行——FAILED 行
 *   历史上全量带重试口）
 *
 * F-01 收敛：本谓词自 feature/downloads/DownloadsViewModel.kt 上提本包，
 * 与词表产出侧 `errorReason` 共址——行级 `DownloadRowUi.retryable` 闸与
 * 批量 `retryFailed()` 过滤共用同一函数源（同一过滤结果机械保证）；
 * 词表增改只须同步本函数一处。
 */
internal fun downloadErrorRetryable(error: String?): Boolean = when {
    error.isNullOrBlank() -> true
    error == "AUTH" -> false
    error.startsWith("UNPLAYABLE:") -> false
    error.startsWith("HTTP_") ->
        error.removePrefix("HTTP_").toIntOrNull()?.let { it !in 400..499 || it == 408 || it == 429 } ?: true
    error.startsWith("IO:") -> ioBriefRetryable(error.removePrefix("IO:"))
    else -> true
}

/**
 * `IO:<brief>` 细节串的不可重试形截流——对应 `isRetryableDownloadFailure`
 * IOException 桶的例外枝（取消诱导消息词表 / RangeMismatch 二次错位——
 * "Content-Range start" 前缀与 `DownloadRangeMismatchException` 消息头
 * 字面耦合，格式改动须同步）。
 */
private fun ioBriefRetryable(brief: String): Boolean = when {
    brief.startsWith("Content-Range start") -> false
    brief.contains("Canceled", ignoreCase = true) -> false
    brief.contains("cancelled", ignoreCase = true) -> false
    else -> true
}
