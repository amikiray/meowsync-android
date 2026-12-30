@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package io.github.aimkiray.meowsync.core.download

import io.github.aimkiray.meowsync.core.network.sameOrigin
import io.github.aimkiray.meowsync.core.util.iosNsLog
import io.ktor.http.Url
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import okio.BufferedSink
import okio.FileSystem
import okio.IOException
import okio.Path
import okio.buffer
import platform.Foundation.NSFileHandle
import platform.Foundation.NSHTTPURLResponse
import platform.Foundation.NSLock
import platform.Foundation.NSURL
import platform.Foundation.NSURLResponse
import platform.Foundation.NSURLSessionResponseAllow
import platform.Foundation.NSURLSessionResponseCancel
import platform.Foundation.NSURLSessionTask
import platform.Foundation.fileHandleForWritingToURL
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * `IosUrlSessionDownloadTransport` 状态域锁具（stateLock）的具名出口——
 * 拆分协作者（`IosDownloadTransfer`/`IosBackgroundSessionEvents`/工件持久化/
 * 重定向摘除）与主类共用**同一 `NSLock` 实例**，临界区互斥口径与拆分前
 * 私有成员 `locked` 逐位相同（原成员体即此三行）。
 */
internal inline fun <T> NSLock.locked(block: () -> T): T {
    lock()
    try {
        return block()
    } finally {
        unlock()
    }
}

// ── 单次传输态（可变字段全在 stateLock 内读写）──

/**
 * 单次传输状态机（自 `IosUrlSessionDownloadTransport` 私有 inner class
 * `Transfer` **逐字平移**——唯一差异：inner→顶层 internal class，新增
 * [stateLock]/[noteServerContact] 构造参接回主类委托；`locked { }` 经成员
 * 委托落同一 `NSLock` 实例，`classify`→[classifyDownloadResponse] 顶层
 * 同包承接，类内可变字段不变式/收口序一字未改）。
 */
internal class IosDownloadTransfer(
    val partFile: PlatformFile,
    val requestUrl: String,
    val resumeFrom: Long,
    val isDownloadTask: Boolean,
    val onStart: suspend (Long?, Long?) -> Unit,
    val scope: CoroutineScope,
    val progressChan: Channel<Pair<Long, Long?>>,
    val cont: CancellableContinuation<DownloadResult>,
    private val stateLock: NSLock,
    private val noteServerContact: (String) -> Unit,
    val lineage: DownloadLineage? = null,
    val validator: ResumeValidator? = null,
    private val serverBaseUrl: () -> String? = { null },
    val startServerBase: String? = null,
    val startGeneration: Long? = null,
    internal val currentCredentialGeneration: () -> Long? = { null },
    private val onSessionExpired: () -> Unit = {},
) {
    var task: NSURLSessionTask? = null
    var finalUrl: String = requestUrl
    var crossedOrigin = false       // 重定向曾跨出初始源（禁授信 x-ms-auth）

    var classified = false          // download task：task.response 已分类
    var sawHttpResponse = false     // 已拿到任意 HTTP 应答（S1 证活记账信号）
    var aborted = false             // 调用方取消/主动中止标记
    var abortError: Throwable? = null
    var responseHandler: ((Long) -> Unit)? = null   // data task 未交付的 disposition
    var acceptDone = false          // 响应门已定案（Allow/Cancel 已交付或后台门已过）
    var accepted = false            // 响应被接受（Allow 交付/后台 onStart 通过）
    var gateJob: Job? = null        // onStart 门控协程——onComplete 判「在飞 vs 未跑」
    var completeSeen = false        // didCompleteWithError 已至
    var completeError: Throwable? = null
    var finishClaimed = false       // maybeFinish 单认领标记
    var contResumed = false         // T-CONT：cont 单次 resume 门闩（resumeOnce 认领）
    val staged: Path = stagedPathFor(partFile)   // download task：didFinish 暂存点
    var responseEtag: String? = null
    var sink: BufferedSink? = null
    var prefix = 0L
    var written = 0L
    var expectedTotal: Long? = null
    var remainingBytes: Long? = null   // G5：本次响应 Content-Length（D4 余量口径）
    var contentType: String? = null
    var contentDisposition: String? = null

    internal inline fun <T> withTransferLock(block: () -> T): T = stateLock.locked(block)

    private inline fun <T> locked(block: () -> T): T = stateLock.locked(block)

    fun aborted(): Boolean = locked { aborted }

    fun setAbort(e: Throwable) {
        locked {
            aborted = true
            if (abortError == null) abortError = e
            closeQuietly(sink)
            sink = null
        }
    }

    /**
     * 响应 disposition 交付——至多一次（取消兜底与正常路径同 funnel）。
     * 交付即响应门定案（acceptDone），供 finish 判定序；尾挂 maybeFinish
     * 收「didComplete 先于 disposition」竞序（data task 管道序下本不
     * 会先到，防御补口）。
     */
    fun deliverResponse(disposition: Long) {
        val handler = locked {
            val h = responseHandler
            responseHandler = null
            if (h != null) {
                acceptDone = true
                accepted = disposition == NSURLSessionResponseAllow
            }
            h
        } ?: return
        handler(disposition)
        maybeFinish()
    }

    /**
     * onStart 门控协程（下载协程子协程——取消随父）：
     * - data task：`onStart` → 开 .part 写口 → Allow；任一步失败 →
     *   abortError 归因 + Cancel；
     * - download task：`onStart` 过 → accepted（体已在 tmp 落盘——写
     *   门语义弱化为「并入 .part 前」）；尾部 maybeFinish 收
     *   「didComplete 先到、门后到」竞序。
     * catch 含 CancellationException——ObjC completionHandler 交付义务
     * 优先于协作取消传播（协程随父取消本身不丢——scope 已取消）。
     */
    fun launchOnStartGate() {
        // LAZY 起跑：gateJob 先于体执行可见——onComplete 以
        // `gateJob?.isCompleted != false` 判定「未起跑/未达」与「在飞」
        val job = scope.launch(start = CoroutineStart.LAZY) {
            var ok = false
            try {
                if (!aborted()) {
                    val (total, remaining) = locked { expectedTotal to remainingBytes }
                    onStart(total, remaining)
                    if (!isDownloadTask) openSink()
                    ok = true
                }
            } catch (e: Throwable) {
                setAbort(e)
            }
            if (isDownloadTask) {
                locked {
                    acceptDone = true
                    accepted = ok && !aborted
                }
                if (!ok) task?.cancel()
                maybeFinish()
            } else {
                deliverResponse(
                    if (ok && !aborted()) {
                        NSURLSessionResponseAllow
                    } else {
                        NSURLSessionResponseCancel
                    },
                )
            }
        }
        job.invokeOnCompletion { cause ->
            // scope 已取消时 LAZY 协程体不会执行——兜底交付 Cancel / 收口 acceptDone，
            // 防止 NSURLSessionDataDelegate completionHandler 与 downloadTask 门控永久泄漏
            if (cause != null) {
                setAbort(cause)
                if (isDownloadTask) {
                    val shouldFinalize = locked {
                        if (!acceptDone) {
                            acceptDone = true
                            accepted = false
                            true
                        } else {
                            false
                        }
                    }
                    if (shouldFinalize) {
                        task?.cancel()
                        maybeFinish()
                    }
                } else {
                    deliverResponse(NSURLSessionResponseCancel)
                }
            }
        }
        locked { gateJob = job }
        job.start()
    }

    /** download task 惰性起点：首个内容回调（didWriteData/didFinish）时分类+起跑门 */
    fun ensureStarted(task: NSURLSessionTask) {
        var launchGate = false
        var missingResponse = false
        var sawHttp = false
        var sessionExpired = false
        var abort: Throwable? = null
        val baseUrl = serverBaseUrl()
        val currentGen = currentCredentialGeneration()
        locked {
            if (!classified) {
                classified = true
                val r = task.response
                if (r == null) {
                    missingResponse = true
                } else {
                    abort = classifyDownloadResponse(this, r, baseUrl, currentGen)
                    launchGate = abort == null
                    sawHttp = sawHttpResponse
                    sessionExpired = (abort as? DownloadHttpException)?.let {
                        it.code == 401 && it.authMarked
                    } == true
                }
            }
        }
        if (sawHttp) noteServerContact(requestUrl)
        if (sessionExpired) runCatching { onSessionExpired() }
        when {
            missingResponse -> {
                setAbort(IOException("no response"))
                task.cancel()
            }
            abort != null -> {
                setAbort(abort)
                task.cancel()
            }
            launchGate -> launchOnStartGate()
            else -> Unit   // 已分类
        }
    }

    /** data task：响应接受后开 .part 写口（append→appendingSink；否则截断重写） */
    fun openSink() {
        locked {
            if (aborted) throw CancellationException("download aborted before opening part")
            partFile.getParentFile()?.let {
                if (!it.exists()) it.mkdirs()
            }
            sink = (
                if (prefix > 0) {
                    if (partFile.diskLength() != prefix) throw DownloadLengthException()
                    FileSystem.SYSTEM.appendingSink(partFile.path)
                } else {
                    lineage?.clear()
                    partFile.removeDownloadPart()
                    lineage?.record(responseEtag, expectedTotal)
                    FileSystem.SYSTEM.sink(partFile.path)
                }
                ).buffer()
        }
    }

    /**
     * 收口单认领：`acceptDone && completeSeen` 双齐后首个调用方执行
     * finish——data task 常态序（门先于 didComplete 定案）下即
     * didComplete 就地收口；download task 竞序下由后到的一方执行。
     */
    fun maybeFinish() {
        val claim = locked {
            if (acceptDone && completeSeen && !finishClaimed) {
                finishClaimed = true
                true
            } else {
                false
            }
        }
        if (claim) finish()
    }

    private fun finish() {
        progressChan.close()
        var failure = locked {
            val s = sink
            sink = null
            closeQuietly(s)
            val e = abortError ?: completeError
            // N2：completeError 为 CancellationException 且非我方取消
            //（我方取消恒先置 aborted/abortError——setAbort 与
            // aborted=true 同源）→ 只剩外部/系统 NSURLErrorCancelled
            //（会话失效/系统级）。CE 对未取消 cont 生效 → runTask
            // `catch(CE){throw}` → 行滞留 RUNNING 至冷启动恢复；
            // 改映射 IOException 与 android `call.cancel()` 表面态
            // `IOException("Canceled")` 同归因口径（→FAILED/PAUSED）。
            if (e is CancellationException && !aborted) {
                IOException("NSURLSession cancelled externally")
            } else {
                e
            }
        }
        if (failure == null && !accepted) {
            failure = IOException("task completed before response accepted")
        }
        if (failure != null) {
            // 中止面：未并入的暂存件清除（已并入的 .part 保留续传语义）
            cleanupStaged()
            fail(failure)
            return
        }
        // 不在 delegateQueue 上并入 partFile / fsync：把终态元数据回传给 executeOnce，
        // 由 worker 协程在 workerDispatcher 上完成 mergeStaged + lineage + fsync，
        // 保证 cancel/redownload/server-switch 的 job.join() 严格等待全部 partFile 写收口。
        val outcome: Any = locked {
            if (aborted) {
                abortError ?: IOException("download aborted before finalizing part")
            } else {
                DownloadResult(
                    bytes = prefix + written,
                    totalBytes = expectedTotal,
                    contentType = contentType,
                    contentDisposition = contentDisposition,
                    url = finalUrl,
                )
            }
        }
        if (outcome is Throwable) {
            cleanupStaged()
            fail(outcome)
            return
        }
        complete(outcome as DownloadResult)
    }

    /**
     * executeOnce 收口段（运行于 workerDispatcher，处于 job.join() 同步边界内）：
     * 对 downloadTask 将 UUID 独占的 staged 合并进 partFile 并写入强 ETag 血缘，
     * 校验盘上实际字节并执行 fsync。
     */
    internal fun finalizePart(result: DownloadResult): DownloadResult {
        val snapshot = locked {
            if (aborted) {
                throw (abortError ?: CancellationException("download aborted before merging part"))
            }
            FinalizeSnapshot(prefix, written, expectedTotal, remainingBytes, responseEtag)
        }
        if (isDownloadTask) {
            mergeStaged(snapshot)
        }
        val actual = partFile.diskLength() ?: throw DownloadLengthException()
        if (actual != snapshot.prefix + snapshot.written ||
            (snapshot.expectedTotal != null && actual != snapshot.expectedTotal)
        ) {
            if (!isDownloadTask && actual == snapshot.prefix + snapshot.written &&
                snapshot.expectedTotal?.let { actual < it } == true && lineage?.read() != null
            ) throw IOException("short download response")
            throw DownloadLengthException()
        }
        fsync()
        iosNsLog(
            "DLTransport: 完成 bytes=$actual total=${snapshot.expectedTotal ?: -1}",
        )
        return result.copy(bytes = actual)
    }

    internal fun cleanupStaged() {
        if (isDownloadTask) {
            runCatching { FileSystem.SYSTEM.delete(staged) }
        }
    }

    /** download task：staged→.part（append→追加写；否则原子改名=截断重写并记录血缘） */
    private fun mergeStaged(snapshot: FinalizeSnapshot) {
        val stagedSize = FileSystem.SYSTEM.metadataOrNull(staged)?.takeIf { it.isRegularFile }?.size
        if (stagedSize == null || stagedSize != snapshot.written ||
            snapshot.remainingBytes?.let { stagedSize != it } == true
        ) throw DownloadLengthException()
        if (snapshot.prefix > 0) {
            if (partFile.diskLength() != snapshot.prefix) throw DownloadLengthException()
            // okio Closeable 非 AutoCloseable（非 JVM）——手管 try/finally
            val sink = FileSystem.SYSTEM.appendingSink(partFile.path).buffer()
            try {
                FileSystem.SYSTEM.read(staged) { sink.writeAll(this) }
            } finally {
                closeQuietly(sink)
            }
            FileSystem.SYSTEM.delete(staged)
        } else {
            partFile.getParentFile()?.let {
                if (!it.exists()) it.mkdirs()
            }
            lineage?.clear()
            partFile.removeDownloadPart()
            FileSystem.SYSTEM.atomicMove(staged, partFile.path)
            lineage?.record(snapshot.responseEtag, snapshot.expectedTotal)
        }
    }

    private data class FinalizeSnapshot(
        val prefix: Long,
        val written: Long,
        val expectedTotal: Long?,
        val remainingBytes: Long?,
        val responseEtag: String?,
    )

    /** android `out.fd.sync()` 等价——`NSFileHandle.synchronizeAndReturnError` */
    private fun fsync() {
        val path = partFile.getAbsolutePath()
        val handle = NSFileHandle.fileHandleForWritingToURL(
            NSURL.fileURLWithPath(path),
            null,
        ) ?: throw IOException("fsync open failed: $path")
        try {
            if (!handle.synchronizeAndReturnError(null)) {
                throw IOException("fsync failed: $path")
            }
        } finally {
            runCatching { handle.closeAndReturnError(null) }
        }
    }

    /**
     * T-CONT cont 单次 resume 收口（flake 修——iosTest 实证 `fail()` 处
     * `alreadyResumedError` 逸出 ObjC 边界致 signal 6 abort）：
     * `CancellableContinuation` 的 resume **非幂等**——`resumeImpl` 在
     * 终态（`CompletedContinuation`/`CompletedExceptionally`，或
     * `CancelledContinuation` 的首发吸收额已耗）上第二发即抛
     * `IllegalStateException`，经 delegate 回调/`invokeOnCancellation`
     * 链逸出 ObjC 边界即 abort。
     * `finishClaimed` 只保「`finish()` 每 transfer 跑一次」——不保 cont
     * 本身：cont 可在本 transfer 收口域外先行终态化，真实覆盖面二类
     * ——取消竞帧（协程取消把 cont 直转 `CancelledContinuation`，首发
     * 生于取消的收口被 `makeResumed` 吸收、再发即炸）与域外终态（占位/
     * 域外 resume 先行落地）。故 resume 边自身收口：
     * - 门闩 [contResumed] + `cont.isCompleted` 快照在 stateLock 内判定
     *  （与 `finishClaimed` 同域）——认领方出锁 resume，与
     *   `maybeFinish`→`finish` 的持锁/执行切分同式（resume 不持锁，
     *   MODE_CANCELLABLE 的 dispatchResume 恒走派发不内联）；不变式钉
     *  ——假定 cont dispatcher 恒需派发（isDispatchNeeded=true，现
     *   workerDispatcher=Default）——若未来挂 Unconfined/Main.immediate，
     *   resume 会内联执行等待方后续体于 try 内，须重评 ISE 窄捕面；
     * - 判→调间残窗（`cont.cancel()` 走 Job 边不取 stateLock、域外
     *   resume 随时可插）仍可能把 cont 在出锁后终态化——窄捕
     *   `IllegalStateException`（`resumeImpl`/`resumeWithException` 唯一
     *   ISE 来源即 alreadyResumedError）按「晚到孤儿/重复完成」静默吞
     *   记 debug，不逸出 ObjC 边界。
     */
    private inline fun resumeOnce(logTag: String, resume: () -> Unit) {
        val claimed = locked {
            if (contResumed || cont.isCompleted) {
                false
            } else {
                contResumed = true
                true
            }
        }
        if (!claimed) {
            iosNsLog("DLTransport: $logTag 晚到收口事件——cont 已终态，静默吞")
            return
        }
        try {
            resume()
        } catch (_: IllegalStateException) {
            iosNsLog("DLTransport: $logTag cont 判后竞帧终态化——重复收口事件吞")
        }
    }

    fun complete(result: DownloadResult) {
        resumeOnce("完成") { cont.resume(result) }
    }

    fun fail(e: Throwable) {
        resumeOnce("失败") { cont.resumeWithException(e) }
    }
}

/**
 * T-GEN task 本体对拍（同轨跨代撞键判据——delegate 事件入口共用件）：
 * 登记时的 task 与回调交付的 task 须为**同一底层 ObjC 对象**——`==`/
 * `isEqual:`（NSObject 指针语义；K/N 包装引用 `===` 非身份稳定面，
 * 与主类 `transfersFor` 的 session 判等事故记档同口径）。
 *
 * 代际判别即本体判别：`taskIdentifier` 仅在会话**单代**内唯一——
 * 杀进程重建 sessionBg（同 identifier 重绑 daemon）后，daemon 把旧代
 * task 的积存 delegate 事件回放到新会话（旧 task 以新材料化 ObjC
 * 实例承载、id 沿用旧值），而引擎 DB 行恢复重跑 `download()` 新建的
 * task 会再占同号（daemon 编号跨代不保证不回卷）——同表同轨同型
 * 同号撞键时，旧代 `didFinishToFile`/`didCompleteWithError` 等事件会
 * 误路由到同号新 transfer（错源字节并入新 `.part`/旧代完成误摘新
 * 登记把新任务收尾）。跨代 task 必为异 ObjC 实例、同代同键恒同实例，
 * 本体判等即代际判据。
 * **不采 URL/originalRequest 对拍**：引擎行恢复重下正是同 URL 同号
 * 异代形态（resumeData 续传的 originalRequest 亦内嵌旧 URL）——URL
 * 无代际判别力，且多一跳错判会把合法新代任务 orphan 误杀。
 * runCatching 护界：delegate 回调内 Throwable 逸出 ObjC 边界=crash，
 * 判等异常按不符收口（孤儿兜底不炸进程——transfersFor 同式）。
 * 调用点在 stateLock 内取 `IosDownloadTransfer.task` 传入（可变字段
 * 锁内读不变式——该字段登记期写一次后不再变）。
 */
internal fun sameTaskIdentity(registered: NSURLSessionTask?, event: NSURLSessionTask): Boolean =
    runCatching { registered != null && registered == event }.getOrDefault(false)

/**
 * 响应对拍（复刻 `OkHttpDownloader.executeOnce` 头校验段——
 * 416/非 2xx 前置短路、206+resume 的 Content-Range 校验、prefix/total/
 * content 头提取）。返回 null=接受；非 null=归因错误。须在 `stateLock` 内调
 *（调用点经 `IosDownloadTransfer.locked`/主类 `locked`——同一锁实例）。
 */
internal fun classifyDownloadResponse(
    t: IosDownloadTransfer,
    response: NSURLResponse,
    serverBaseUrl: String? = null,
    currentCredentialGeneration: Long? = t.currentCredentialGeneration(),
): Throwable? {
    val resp = response as? NSHTTPURLResponse
        ?: return IOException("non-http response")
    // 拿到任意 HTTP 应答（含非 2xx——服务器活着）即证活；记账在调用点
    // 出锁后执行（S1，`ServerContactInterceptor` 同口径）
    t.sawHttpResponse = true
    val code = resp.statusCode
    // D8：x-ms-auth 仅对配置服务端同源、未跨源重定向、且启动时凭据世代与服务基址均未变更的响应授信
    //（对齐 MeowSyncTransport / Android OutboundHopInterceptor 的 CredentialScope.permits 契约），
    // 防第三方 CDN 伪造或旧代/旧部署迟到 401 误清当前新会话。
    val serverOriginUrl = serverBaseUrl?.let { runCatching { Url(it) }.getOrNull() }
    val crossedOrigin = t.crossedOrigin || t.task?.hasCrossedOrigin() == true
    val trustedServerOrigin = serverOriginUrl != null &&
        !crossedOrigin &&
        t.startGeneration != null &&
        currentCredentialGeneration == t.startGeneration &&
        t.startServerBase != null &&
        t.startServerBase == serverBaseUrl &&
        sameOrigin(NSURL.URLWithString(t.requestUrl), serverOriginUrl) &&
        sameOrigin(resp.URL, serverOriginUrl)
    val authMarked = trustedServerOrigin && resp.isAuthMarked()
    when {
        code == HTTP_RANGE_NOT_SATISFIABLE.toLong() -> {
            iosNsLog("DLTransport: 416 resumeFrom=${t.resumeFrom}（清档整下）")
            return DownloadHttpException(
                HTTP_RANGE_NOT_SATISFIABLE,
                "range not satisfiable",
                authMarked,
            )
        }
        code != 200L && code != HTTP_PARTIAL.toLong() -> {
            iosNsLog(
                "DLTransport: HTTP $code resumeFrom=${t.resumeFrom}" +
                    if (authMarked) " x-ms-auth=required（会话失效标记）" else "",
            )
            return DownloadHttpException(
                code.toInt(),
                "unexpected response status",
                authMarked,
            )
        }
    }
    val partial = code == HTTP_PARTIAL.toLong()
    val etag = resp.valueForHTTPHeaderField("ETag")
    val direct = resp.URL?.absoluteString == t.requestUrl
    val encoding = resp.valueForHTTPHeaderField("Content-Encoding")
    if (encoding != null && !encoding.equals("identity", ignoreCase = true)) {
        return if (partial) DownloadRangeMismatchException(-1, t.resumeFrom)
        else IOException("unsupported download content encoding")
    }
    val contentLengthHeader = resp.valueForHTTPHeaderField("Content-Length")
    val contentLength = contentLengthHeader?.trim()?.toLongOrNull()?.takeIf { it >= 0 }
    if (contentLengthHeader != null && contentLength == null) return DownloadLengthException()
    if (partial) {
        t.prefix = t.resumeFrom
        if (t.prefix > 0 && (!direct || etag != t.validator?.etag || t.validator == null)) {
            return DownloadRangeMismatchException(-1, t.prefix)
        }
        t.expectedTotal = try {
            completeRangeTotal(resp.valueForHTTPHeaderField("Content-Range"), t.prefix, contentLength, t.validator?.total)
        } catch (e: DownloadRangeMismatchException) {
            return e
        }
        t.remainingBytes = checkNotNull(t.expectedTotal) - t.prefix
    } else {
        t.expectedTotal = contentLength ?: resp.expectedContentLength.takeIf { it >= 0 }
        t.remainingBytes = t.expectedTotal
    }
    t.responseEtag = etag.takeIf { direct }
    t.contentType = resp.valueForHTTPHeaderField("Content-Type") ?: resp.MIMEType
    t.contentDisposition = resp.valueForHTTPHeaderField("Content-Disposition")
    t.finalUrl = resp.URL?.absoluteString ?: t.requestUrl
    return null
}
