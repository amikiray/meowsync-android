@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package io.github.aimkiray.meowsync.core.download

import io.github.aimkiray.meowsync.core.network.ServerReachability
import io.github.aimkiray.meowsync.core.network.ServerUrlProvider
import io.github.aimkiray.meowsync.core.network.SessionCookies
import io.github.aimkiray.meowsync.core.network.serverCredentialHeaders
import io.github.aimkiray.meowsync.core.util.iosNsLog
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.readBytes
import kotlinx.cinterop.reinterpret
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import okio.FileSystem
import okio.IOException
import okio.Path.Companion.toPath
import platform.Foundation.NSData
import platform.Foundation.NSError
import platform.Foundation.NSHTTPURLResponse
import platform.Foundation.NSMutableURLRequest
import platform.Foundation.NSLock
import platform.Foundation.NSURL
import platform.Foundation.NSURLRequest
import platform.Foundation.NSURLResponse
import platform.Foundation.NSURLSession
import platform.Foundation.NSURLSessionDataDelegateProtocol
import platform.Foundation.NSURLSessionDataTask
import platform.Foundation.NSURLSessionDownloadDelegateProtocol
import platform.Foundation.NSURLSessionDownloadTask
import platform.Foundation.NSURLSessionResponseCancel
import platform.Foundation.NSURLSessionTask
import platform.Foundation.NSURLErrorCancelled
import platform.Foundation.setValue
import platform.darwin.NSObject

/** Foreground dataTask for authenticated requests; credential-free requests can use downloadTask. */
class IosUrlSessionDownloadTransport(
    private val serverUrlProvider: ServerUrlProvider,
    private val sessionCookies: SessionCookies,
    private val downloadToken: () -> String?,
    private val userAgent: String,
    backgroundSessionIdentifier: String? = null,
    /**
     * §7.5 可达性记账口（`ServerContactInterceptor` 等价——本传输走裸
     * NSURLSession 不经 ktor 插件链，server host:port 的应答/IO 失败需
     * 自行回灌 `noteContact`/`noteFailure`，否则下载流量不证活、banner
     * 与下载实态漂移）。`() ->` 惰性槽防 DI 环（android `dagger.Lazy` 同式）。
     */
    private val serverReachability: () -> ServerReachability? = { null },
    /** 同源 401 + x-ms-auth: required 时同步通知 SessionManager（对齐 Android SessionExpiryInterceptor） */
    private val onSessionExpired: () -> Unit = {},
) : DownloadTransport {

    private val sessionIdentifier = backgroundSessionIdentifier

    /** delegate 回调串行队列（响应→数据→完成序天然成立） */
    private val delegateQueue = newDownloadDelegateQueue()

    private val delegate = SessionDelegate()

    /**
     * S1b 凭据轨：默认（前台）会话 dataTask——`willPerformHTTPRedirection`
     * 在前台会话上逐跳回调，S1 凭据门实时生效；所有将携带会话凭据的请求
     * 走此轨（`.part`+Range 续传面，android `OkHttpDownloader` 同件）。
     * [backgroundSessionIdentifier] 缺位时本轨即唯一会话（旧语义不变）。
     * 构造口径见 `IosUrlSessionDownloadSession.kt`（`applyDownloadPolicy`/
     * `sessionWithConfiguration` 调用序逐字提取）。
     */
    // internal：iosTest 钉测口（分轨路由钉测需对自有会话实参回查分表）
    internal val sessionFg: NSURLSession =
        newForegroundDownloadSession(delegate, delegateQueue)

    /**
     * S1b 净荷轨：后台（daemon 代管）会话 downloadTask——**只接零凭据请求**
     *（daemon 自动跟跳重定向不回调 S1 门；零凭据=结构性无泄面）。
     * [backgroundSessionIdentifier] 缺位为 null——凭据轨兜底全部流量；
     * 杀进程后事件回放经 [handleEventsForBackgroundSession] 收口。
     */
    // internal：同 sessionFg——iosTest 分轨路由钉测口
    internal val sessionBg: NSURLSession? = backgroundSessionIdentifier?.let {
        newBackgroundDownloadSession(it, delegate, delegateQueue)
    }

    /**
     * taskIdentifier → 传输态（按会话分表——S1b：taskIdentifier 仅会话内
     * 唯一，凭据轨/净荷轨各自从 1 编号会撞键）。delegate 队列（串行）与
     * 协程线程都会触达——全表与各 `IosDownloadTransfer` 可变字段统一由
     * [stateLock] 守卫（协作者持同一锁实例——`IosUrlSessionTransfer.kt`
     * 顶层 `NSLock.locked` 与下方成员 `locked` 同语义）。
     */
    private val stateLock = NSLock()
    private val transfersFg = HashMap<ULong, IosDownloadTransfer>()
    private val transfersBg = HashMap<ULong, IosDownloadTransfer>()

    /**
     * S1b：task 所属会话的分表——**值语义**判净荷轨（delegate 回调的
     * `session` 实参即路由依据），双信号任一命中 → transfersBg，否则
     * transfersFg：
     * - `session == sessionBg`——ObjC `isEqual:`：回调侧与字段持同一底层
     *   会话对象即真（覆盖 K/N 包装引用非身份稳定面——同对象不同 Kotlin
     *   包装实例 `===` 为假、`isEqual:` 为真）；
     * - `session.configuration.identifier == sessionIdentifier`——值语
     *   义：`backgroundSessionConfigurationWithIdentifier` 所建会话及其
     *   回调侧交付对象的配置副本 identifier 恒为注册值（覆盖回调交付
     *   不同底层 ObjC 实例/代理对象面）。
     *
     * 事故记档（为何弃 `session === sessionBg`）：Kotlin/Native 的
     * NSURLSession 包装对象非身份稳定——delegate 回调回灌的 session 与
     * `sessionBg` 字段可为不同 Kotlin 实例，`===` 失配使净荷轨回调全部
     * 误路由 transfersFg：查表 miss → 孤儿收割误杀（nsurlsessiond 记
     * `cancelTaskWithIdentifier`，烟测实证 sessionBg downloadTask 建后
     * ~60-100ms 首个 delegate 回调即被杀——该时延即首个回调到达延迟，
     * 非建任务/登记竞窗：登记 `table[task.taskIdentifier]=transfer` 在
     * `task.resume()` 前完成，挂起态任务不可能先产回调）；或撞键误并
     * 同号凭据轨 transfer（两轨 taskIdentifier 各自从 1 编号）。失配方
     * 向不对称——凭据轨 sessionFg 任务判等失败时恰落正确的 fg 兜底表
     * 不误伤，唯净荷轨显症。
     * [sessionIdentifier] 缺位（无净荷轨部署）恒 transfersFg——
     * nil-identifier 会话判等防 null==null 误命中。runCatching 护界：
     * delegate 回调内 Throwable 逸出 ObjC 边界=crash——判等异常按
     * 凭据轨收口（miss→孤儿兜底，不炸进程）。
     *
     * 边界记档（T-GEN 收口归下层键级对拍）：本件只负 session→分表；
     * `taskIdentifier` 键仅在会话**单代**内唯一——杀进程重建同
     * identifier 会话后，daemon 回放旧代 task 积存事件可与本代新建
     * task 同号撞键（同表同轨同型）。键命中≠本体相符——同号异代
     * 截流归 [lookupTransferForTask]/[claimTransferForCompletion] 的
     * `sameTaskIdentity` 判据（旧代 `didFinishToFile` 错源字节并入新
     * `.part`、旧代完成误摘新登记两形态皆堵于此）。
     * internal：iosTest 钉测口（同会话异实例/异包装引用路由钉测）。
     */
    internal fun transfersFor(session: NSURLSession): HashMap<ULong, IosDownloadTransfer> =
        if (
            runCatching {
                session == sessionBg ||
                    (sessionIdentifier != null &&
                        session.configuration.identifier == sessionIdentifier)
            }.getOrDefault(false)
        ) {
            transfersBg
        } else {
            transfersFg
        }

    /**
     * delegate 事件查表口（T-ROUTE 轨型 + T-GEN 本体 双重对拍同一落点，
     * 读径 handler 共用）：`transfersFor(session)` 分表 → `taskIdentifier`
     * 键 → 轨型须符 [expectDownloadTask] 且 task **本体相符**
     *（`sameTaskIdentity`——`==`/`isEqual:` 同底层 ObjC 对象）。
     *
     * **T-GEN 为何还要本体对拍（本修根因）**：7208d83 只堵了跨轨撞键
     *（fg/bg 异表），同轨**跨代**撞键仍裸奔——`taskIdentifier` 仅在会话
     * 单代内唯一：杀进程重建 sessionBg（同 identifier 重绑 daemon）后，
     * daemon 把旧代 task 的积存 delegate 事件回放到新会话（旧 task 以
     * 新材料化 ObjC 实例承载、id 沿用旧值），而引擎 DB 行恢复重跑
     * `download()` 新建的 task 会再占同号——旧代 `didFinishToFile`/
     * `didCompleteWithError`/`didWriteData` 即撞键误路由到同号新
     * transfer：错源字节并入新 `.part`（赃数据落盘）、或旧代完成误摘
     * 新登记把新任务收尾。
     * 本体不符/miss/异轨 → 返回 null，调用点统一按孤儿路收口
     *（`cancelOrphan`/`Cancel` disposition——cancel 告知 daemon 杀旧代
     * 残留任务，**不喂字节、不摘在册登记**）。
     * internal：iosTest 钉测口（同号异代撞键路由钉测——键位任意可造，
     * 钉面即「同键位的值可持异本体」）。
     */
    internal fun lookupTransferForTask(
        session: NSURLSession,
        task: NSURLSessionTask,
        expectDownloadTask: Boolean,
    ): IosDownloadTransfer? = locked {
        transfersFor(session)[task.taskIdentifier]
            ?.takeIf {
                it.isDownloadTask == expectDownloadTask &&
                    sameTaskIdentity(it.task, task)
            }
    }

    /**
     * `didCompleteWithError` 摘表口（[lookupTransferForTask] 同判据 +
     * 误摘归位，完成径单认领）：摘出的 transfer 与本 task 异轨
     *（T-ROUTE 跨轨撞键）或本体不符（T-GEN 同号异代完成事件误摘
     * 新代登记）→ 原键归位（其自有事件链仍须收口）+ 返回 null →
     * 调用点孤儿收口。摘→判→归位全段在 stateLock 内原子完成，
     * 无「摘后判前」竞窗。
     */
    internal fun claimTransferForCompletion(
        session: NSURLSession,
        task: NSURLSessionTask,
    ): IosDownloadTransfer? {
        val table = transfersFor(session)
        val isDl = task is NSURLSessionDownloadTask
        return locked {
            val t = table.remove(task.taskIdentifier) ?: return@locked null
            if (t.isDownloadTask != isDl || !sameTaskIdentity(t.task, task)) {
                // 误摘归位——本键登记仍属在册（新代/异轨）transfer
                table[task.taskIdentifier] = t
                null
            } else {
                t
            }
        }
    }

    /**
     * §3 后台会话事件回放收口（登记/竞序记位/DidFinishEvents 交付）——
     * 持有独立锁，不与传输表/磁盘 I/O 锁竞争。
     */
    private val backgroundEvents = IosBackgroundSessionEvents(sessionIdentifier)

    /**
     * §7.5 可达性记账协作者（`IosUrlSessionDownloadReachability.kt`
     * `TransportServerReachability`——`noteServerContact`/`noteServerFailure`/
     * `serverHostPort`/`reachability` 四私有成员逐字提取件）；本类调用点与
     * `IosDownloadTransfer` 注入的 `noteServerContact` lambda 同引本实例，
     * 惰性槽 `serverReachability` 直传（DI 环防口不变）。
     */
    private val transportReachability =
        TransportServerReachability(serverUrlProvider, serverReachability)

    private inline fun <T> locked(block: () -> T): T {
        stateLock.lock()
        try {
            return block()
        } finally {
            stateLock.unlock()
        }
    }

    /**
     * AppDelegate 接线口：`application(handleEventsForBackgroundURLSession:)`
     * 时经 `io.github.aimkiray.meowsync.di.handleBackgroundUrlSessionEvents` 调用；identifier
     * 匹配本传输后台会话则登记 handler，delegate 在
     * `URLSessionDidFinishEventsForBackgroundURLSession` 回放后调用之
     *（一次性语义——交付即清槽，下一轮事件回放由系统再发 handleEvents 重新登记）。
     * 会话须先于事件回放创建——本传输 `init` 即建双轨会话（`sessionFg`
     * 凭据轨恒建、`sessionBg` 净荷轨随 [backgroundSessionIdentifier] 非空
     * 同建），DI 侧 `get<DownloadTransport>()` 即完成重建。返回是否登记/受理：
     * identifier 不匹配（本会话非后台配置）→ false，调用方须直调
     * completionHandler 防系统挂起。
     */
    fun handleEventsForBackgroundSession(identifier: String, completionHandler: () -> Unit): Boolean =
        backgroundEvents.registerCompletionHandler(identifier, completionHandler)

    // ── DownloadTransport ──

    // G5：一参旧口桥进二参实现——remainingBytes 对一参调用方不可见，
    // 语义与拆分前逐位不变（契约默认桥 remaining=total 的反向）
    override suspend fun download(
        url: String,
        partFile: PlatformFile,
        onStart: suspend (totalBytes: Long?) -> Unit,
        onProgress: suspend (bytes: Long, total: Long?) -> Unit,
    ): DownloadResult =
        download(url, partFile, { total, _ -> onStart(total) }, onProgress)

    override suspend fun download(
        url: String,
        partFile: PlatformFile,
        onStart: suspend (totalBytes: Long?, remainingBytes: Long?) -> Unit,
        onProgress: suspend (bytes: Long, total: Long?) -> Unit,
    ): DownloadResult =
        download(url, partFile, resumeGate = null, onStart, onProgress)

    /**
     * N8 `.resume` 血缘门口（common `DownloadTransport` 扩展 overload）：
     * `resumeGate` 透到净荷轨 consume/persist 两径——`.resume` 消费经
     * 门检（mtime/内嵌戳 vs 行代际戳），resumeData 落盘经「行已删」抑制。
     */
    override suspend fun download(
        url: String,
        partFile: PlatformFile,
        resumeGate: DownloadResumeGate?,
        onStart: suspend (totalBytes: Long?, remainingBytes: Long?) -> Unit,
        onProgress: suspend (bytes: Long, total: Long?) -> Unit,
    ): DownloadResult {
        val lineage = resumeGate?.lineage
        var validator = lineage?.read()
        var resumeFrom = if (validator != null) partFile.diskLength() ?: 0L else 0L
        var rangeRetried = false
        while (true) {
            try {
                return executeOnce(url, partFile, resumeFrom, validator, lineage, onStart, onProgress)
            } catch (e: IOException) {
                currentCoroutineContext().ensureActive()
                if (e is DownloadLengthException) {
                    lineage?.clear()
                    partFile.removeDownloadPart()
                }
                val retry = e is DownloadRangeMismatchException ||
                    (e is DownloadHttpException && shouldRetryRangeNotSatisfiable(e.code, resumeFrom, rangeRetried))
                if (!retry || rangeRetried) throw e
                lineage?.clear()
                partFile.removeDownloadPart()
                rangeRetried = true
                resumeFrom = 0L
                validator = null
            }
        }
    }

    /**
     * 单次尝试：建 task → delegate 事件驱动 → suspendCancellableCoroutine
     * 挂起至 `IosDownloadTransfer` finalize。
     * `coroutineScope` 包住挂起段：onStart 门控协程与 progress 消费协程作
     * 为子协程，取消/失败全链传播，`download()` 返回前排干 progress。
     */
    private suspend fun executeOnce(
        url: String,
        partFile: PlatformFile,
        resumeFrom: Long,
        validator: ResumeValidator?,
        lineage: DownloadLineage?,
        onStart: suspend (Long?, Long?) -> Unit,
        onProgress: suspend (Long, Long?) -> Unit,
    ): DownloadResult = coroutineScope {
        val scope = this
        val progressChan = Channel<Pair<Long, Long?>>(Channel.CONFLATED)
        // 串行消费保序——onProgress 为 suspend 口，逐块顺序执行对齐 okhttp 行内回调
        launch {
            for ((bytes, total) in progressChan) onProgress(bytes, total)
        }
        var transferRef: IosDownloadTransfer? = null
        try {
            val rawResult = suspendCancellableCoroutine<DownloadResult> { cont ->
                // S1b 分轨判定：路由谓词=注入谓词——`serverCredentialHeaders`
                // 返回非空（本请求将携带会话凭据）→ 凭据轨 sessionFg dataTask
                //（前台会话 S1 门 live）；空（外部直链/免鉴权路径）→ 净荷轨
                // sessionBg downloadTask（daemon 自动跟跳亦无凭据可泄）。
                // sessionBg 缺位恒凭据轨——无 identifier 部署语义不变。
                val startServerBase = serverUrlProvider.currentHttpUrlString()
                val startGeneration = sessionCookies.generation()
                val credentialHeaders =
                    serverCredentialHeaders(serverUrlProvider, sessionCookies, downloadToken, url)
                val viaBackground = sessionBg != null && credentialHeaders.isEmpty()
                iosNsLog(
                    "DLTransport: 分轨 ${if (viaBackground) "净荷轨 sessionBg downloadTask" else "凭据轨 sessionFg dataTask"} " +
                        "url=${redactUrlForLog(url)}",
                )
                val request = buildDownloadRequest(
                    url, resumeFrom, credentialHeaders, viaBackground, userAgent,
                ).mutableCopyWithZone(null) as NSMutableURLRequest
                request.setValue("identity", forHTTPHeaderField = "Accept-Encoding")
                if (resumeFrom > 0) request.setValue(checkNotNull(validator).etag, forHTTPHeaderField = "If-Range")
                val transfer = IosDownloadTransfer(
                    partFile = partFile,
                    requestUrl = url,
                    resumeFrom = resumeFrom,
                    isDownloadTask = viaBackground,
                    onStart = onStart,
                    scope = scope,
                    progressChan = progressChan,
                    cont = cont,
                    stateLock = NSLock(),
                    noteServerContact = transportReachability::noteServerContact,
                    lineage = lineage,
                    validator = validator,
                    serverBaseUrl = serverUrlProvider::currentHttpUrlString,
                    startServerBase = startServerBase,
                    startGeneration = startGeneration,
                    currentCredentialGeneration = sessionCookies::generation,
                    onSessionExpired = onSessionExpired,
                )
                transferRef = transfer
                val task: NSURLSessionTask =
                    if (transfer.isDownloadTask) {
                        // Opaque resumeData cannot be bound to this plan/validator. Never replay it.
                        requireNotNull(sessionBg).downloadTaskWithRequest(request)
                    } else {
                        sessionFg.dataTaskWithRequest(request)
                    }
                // S1b：分表键位——taskIdentifier 仅会话内唯一，凭据轨/净荷轨
                // 各自编号会撞键，按轨入对应分表（delegate 回调以 session 实参
                // 经 transfersFor 同径回查）。transfer.task 同锁赋值——IosDownloadTransfer
                // 可变字段统一 stateLock 守卫不变式（D-F6）。
                val table = if (transfer.isDownloadTask) transfersBg else transfersFg
                locked {
                    transfer.task = task
                    table[task.taskIdentifier] = transfer
                }
                cont.invokeOnCancellation { onCallerCancel(transfer, task) }
                if (transfer.isDownloadTask) backgroundEvents.clearFinishedMarker()
                task.resume()
            }
            currentCoroutineContext().ensureActive()
            checkNotNull(transferRef).finalizePart(rawResult)
        } finally {
            // didComplete/cancel 路径已 close；此处兜底（含建 task 前抛错）
            progressChan.close()
            transferRef?.cleanupStaged()
        }
    }

    // 请求构造 `buildDownloadRequest`（S1b——净荷轨出站摘帽双保险）上提
    // `IosUrlSessionDownloadCredentials.kt` 顶层 internal（同包可见，
    // userAgent 入参化，体逐字不变）。

    /**
     * 协程取消收口：置 aborted/abortError + 响应门兜底放行 + `task.cancel()`。
     * **不摘表**——`cancel()` 必触发 `didCompleteWithError(Cancelled)`（task
     * 已 resume；系统对取消 task 保证该回调），摘表/置 completeSeen/close
     * sink/清暂存统一归 `onComplete`→`maybeFinish`→`finish` 径。先摘表则
     * `onComplete` 查表落空早返：completeSeen 永不置、finish 永不跑，已开
     * `.part` sink fd 漏至进程退出（K/N 无 finalizer，高频 pause/resume
     * 累计 EMFILE）。fail 对已取消 cont no-op，归因无差。
     */
    private fun onCallerCancel(t: IosDownloadTransfer, task: NSURLSessionTask) {
        t.setAbort(CancellationException("download coroutine cancelled"))
        t.progressChan.close()
        t.deliverResponse(NSURLSessionResponseCancel)
        task.cancel()
    }

    // ── delegate 事件入口（串行 delegateQueue 上执行）──

    /** data task：响应门——分类→起跑 onStart 门控协程→交付 disposition（internal 供 iosTest 钉测） */
    internal fun onResponse(
        session: NSURLSession,
        task: NSURLSessionDataTask,
        response: NSURLResponse,
        handler: (Long) -> Unit,
    ) {
        // T-ROUTE+T-GEN 不变式：miss/异轨命中/同号异代本体不符——不喂不摘，
        // 仅拒本响应（判据明细见 lookupTransferForTask；被保护的 transfer
        // 属异轨/新代，自有事件链仍收口）
        val t = lookupTransferForTask(session, task, expectDownloadTask = false)
        if (t == null) {
            handler(NSURLSessionResponseCancel)
            return
        }
        var sawHttp = false
        var alreadyAborted = false
        val serverBase = serverUrlProvider.currentHttpUrlString()
        val currentGen = sessionCookies.generation()
        val abort = t.withTransferLock {
            if (t.aborted) {
                alreadyAborted = true
                null
            } else {
                t.responseHandler = handler
                classifyDownloadResponse(t, response, serverBase, currentGen).also { sawHttp = t.sawHttpResponse }
            }
        }
        if (alreadyAborted) {
            handler(NSURLSessionResponseCancel)
            return
        }
        if (sawHttp) transportReachability.noteServerContact(t.requestUrl)
        if (abort != null) {
            if (abort is DownloadHttpException && abort.code == 401 && abort.authMarked) {
                runCatching { onSessionExpired() }
            }
            t.setAbort(abort)
            t.deliverResponse(NSURLSessionResponseCancel)
            return
        }
        t.launchOnStartGate()
    }

    /** data task：写盘块——sink 已随 Allow 开好；写失败归因+取消 */
    private fun onData(session: NSURLSession, task: NSURLSessionDataTask, data: NSData) {
        // S4：查表 miss=孤儿 task（杀进程后回放入空表/旧 identifier 残留）
        // ——cancel 兜底不让 daemon 侧续传烧带宽（已完成 task cancel 为 no-op）。
        // T-ROUTE+T-GEN：异轨命中/同号异代本体不符同孤儿收口——
        // 防字节误并异轨 .part、防旧代 data 块写入新代同号登记名下
        val t = lookupTransferForTask(session, task, expectDownloadTask = false)
            ?: return cancelOrphan(task)
        val len = data.length.toInt()
        val bytes = data.bytes
        if (len <= 0 || bytes == null) return
        val progress = try {
            // readBytes 的 ByteArray 分配移入 try——分配失败 Throwable 逸出
            // delegate 回调在 K/N 下穿透 ObjC 边界=crash，按写失败归因收口
            val chunk = bytes.reinterpret<ByteVar>().readBytes(len)
            t.withTransferLock {
                if (t.aborted) return
                val sink = t.sink ?: throw IOException("data before response accepted")
                val remaining = t.remainingBytes
                if (remaining != null && chunk.size > remaining - t.written) throw DownloadLengthException()
                sink.write(chunk)
                sink.flush()
                t.written += chunk.size
                t.prefix + t.written to t.expectedTotal
            }
        } catch (e: Throwable) {
            t.setAbort(e)
            task.cancel()
            return
        }
        t.progressChan.trySend(progress)
    }

    /** download task：首个 didWriteData 时响应已就位——惰性分类+起跑 onStart 门 */
    private fun onWriteData(
        session: NSURLSession,
        task: NSURLSessionDownloadTask,
        totalBytesWritten: Long,
    ) {
        // T-ROUTE+T-GEN：异轨命中/同号异代本体不符——孤儿收口
        //（防旧代 didWriteData 进度误记新代同号 transfer 账面）
        val t = lookupTransferForTask(session, task, expectDownloadTask = true)
            ?: return cancelOrphan(task)
        t.ensureStarted(task)
        val progress = t.withTransferLock {
            if (t.aborted) return
            t.written = totalBytesWritten
            t.prefix + t.written to t.expectedTotal
        }
        t.progressChan.trySend(progress)
    }

    /**
     * download task：体已全落系统临时文件——改名进 `.tmp` 暂存保活
     * （系统在本回调返回后删除 tmp；收口在 maybeFinalize 统一并入 .part）。
     */
    private fun onFinishedToFile(session: NSURLSession, task: NSURLSessionDownloadTask, location: NSURL) {
        // T-ROUTE+T-GEN：同 onWriteData——异轨命中/同号异代本体不符按孤儿收口
        //（防异轨/异代 replay 的 tmp 改名并进新代 transfer 的 .part——
        // 错源错字节落盘即本修所堵形态）
        val t = lookupTransferForTask(session, task, expectDownloadTask = true)
            ?: return cancelOrphan(task)
        t.ensureStarted(task)   // 0 字节响应不触发 didWriteData——此处兜底分类
        val tmp = location.path?.toPath()
        if (tmp == null) {
            t.setAbort(IOException("download tmp file missing"))
            task.cancel()
            return
        }
        // written 兜底校准：tmp 实际大小（didWriteData 未发时保持账面一致）
        val staged = t.staged
        try {
            val tmpSize = FileSystem.SYSTEM.metadata(tmp).size ?: throw DownloadLengthException()
            val allowMove = t.withTransferLock {
                if (t.aborted) {
                    false
                } else {
                    val remaining = t.remainingBytes
                    if (remaining != null && tmpSize != remaining) throw DownloadLengthException()
                    true
                }
            }
            if (!allowMove) return
            // 目录创建与原子改名在锁外执行；随后锁内登记 written（若期间并发中止则清理暂存）
            staged.parent?.let { FileSystem.SYSTEM.createDirectories(it) }
            FileSystem.SYSTEM.atomicMove(tmp, staged)
            val abortedAfterMove = t.withTransferLock {
                if (t.aborted) {
                    true
                } else {
                    t.written = tmpSize
                    false
                }
            }
            if (abortedAfterMove) {
                runCatching { FileSystem.SYSTEM.delete(staged) }
            }
        } catch (e: Throwable) {
            t.setAbort(e)
            task.cancel()
        }
    }

    private fun onComplete(session: NSURLSession, task: NSURLSessionTask, error: NSError?) {
        // T-ROUTE+T-GEN 同一误摘归位径（claim 口内摘→判→归位原子完成）：
        // 异轨撞键/同号异代本体不符——在册登记保留收口自有事件链，
        // 外来/旧代 task 按孤儿取消（防旧代完成误摘新登记把新任务收尾）
        val t = claimTransferForCompletion(session, task)
            ?: return cancelOrphan(task)
        // S1 失败记账：非取消的传输层错误（无 HTTP 应答到手的 IO 失败面）
        // → noteFailure；取消（我方 abort/外部 cancelled）非失联证据豁免
        //（`ServerContactInterceptor` 的 `!isCanceled` 同口径）。
        // code 单锚足够：didCompleteWithError 顶层 NSError 由 NSURLSession
        // 直产、恒属 NSURLErrorDomain；`NetworkPlatform.ios` 双锚
        //（domain+code）针对 ktor `DarwinHttpRequestException.origin`
        // 包装链上域未筛的 NSError——两径语境不同，判据不冲突。
        if (error != null && error.code != NSURLErrorCancelled && !error.isDiskFullError() && !t.sawHttpResponse) {
            transportReachability.noteServerFailure(t.requestUrl)
        }
        // 响应门未达即终（headers 前失败/门协程被取消未起跑）——强制定案
        // 收口，否则 download() 无事件续推挂起；残余 disposition 兜底 Cancel
        // 释放。门协程在飞（job.isActive）时不抢跑——其尾部必然自收口。
        val orphanHandler = t.withTransferLock {
            t.completeSeen = true
            if (t.completeError == null && error != null) {
                t.completeError = error.toThrowable()
            }
            if (!t.acceptDone && t.gateJob?.isCompleted != false) {
                t.acceptDone = true
                val h = t.responseHandler
                t.responseHandler = null
                h
            } else {
                null
            }
        }
        orphanHandler?.invoke(NSURLSessionResponseCancel)
        t.maybeFinish()
    }

    /**
     * S4 孤儿 task 收口（外来 task 统一出口）：查表 miss（杀进程后回放
     * 入 `transfers` 空表、旧 identifier 残留任务）、异轨撞键
     *（T-ROUTE）、同号异代本体不符（T-GEN——daemon 回放旧代 task
     * 事件撞同号新代登记）皆归此——downloadTask 在 daemon 侧会继续
     * 烧带宽，统一 `cancel()` 兜底（顺带杀旧代 daemon 残留任务）；
     * dataTask/已完成 task cancel 为无害 no-op。
     */
    private fun cancelOrphan(task: NSURLSessionTask) {
        iosNsLog(
            "DLTransport: 孤儿 task id=${task.taskIdentifier}" +
                "（查表 miss/轨型·本体不符）——cancel",
        )
        task.cancel()
    }

    // ── NSURLSession delegate（ObjC protocol 直接实现——K/N 下 protocol
    //    成员是 Kotlin 接口方法，非 selector 派发）──

    private inner class SessionDelegate :
        NSObject(),
        NSURLSessionDataDelegateProtocol,
        NSURLSessionDownloadDelegateProtocol {

        override fun URLSession(
            session: NSURLSession,
            dataTask: NSURLSessionDataTask,
            didReceiveResponse: NSURLResponse,
            completionHandler: (Long) -> Unit,
        ) {
            onResponse(session, dataTask, didReceiveResponse, completionHandler)
        }

        override fun URLSession(
            session: NSURLSession,
            dataTask: NSURLSessionDataTask,
            didReceiveData: NSData,
        ) {
            onData(session, dataTask, didReceiveData)
        }

        override fun URLSession(
            session: NSURLSession,
            downloadTask: NSURLSessionDownloadTask,
            didWriteData: Long,
            totalBytesWritten: Long,
            totalBytesExpectedToWrite: Long,
        ) {
            onWriteData(session, downloadTask, totalBytesWritten)
        }

        override fun URLSession(
            session: NSURLSession,
            downloadTask: NSURLSessionDownloadTask,
            didFinishDownloadingToURL: NSURL,
        ) {
            onFinishedToFile(session, downloadTask, didFinishDownloadingToURL)
        }

        /**
         * S1：跨域重定向凭据门（ObjC selector
         * `URLSession:task:willPerformHTTPRedirection:newRequest:completionHandler:`）——
         * 剥离本体上提 `IosUrlSessionDownloadCredentials.kt`
         * `stripRedirectSessionCredentials`（同包 internal；stateLock/
         * transfersFor 实参化接回主类，判据/兜底/留痕逐字不变）。
         * S1b：本门只在 [sessionFg]（前台会话）上真实触发——background
         * 会话恒自动跟跳不回调；净荷轨请求构造期即零凭据（`buildDownloadRequest`
         * 出站摘帽），即使本门在 daemon 上缺席亦无凭据可泄。
         * T-GEN 边界：本入口不走 [lookupTransferForTask] 本体对拍（六条
         * 数据回调的对拍面不覆盖此门）——fg task 随进程同亡、daemon
         * 不代管不回放其事件，无跨代撞键面；同代内 `taskIdentifier`
         * 唯一，查表止步轨型判据即足。
         */
        override fun URLSession(
            session: NSURLSession,
            task: NSURLSessionTask,
            willPerformHTTPRedirection: NSHTTPURLResponse,
            newRequest: NSURLRequest,
            completionHandler: (NSURLRequest?) -> Unit,
        ) {
            stripRedirectSessionCredentials(
                session, task, willPerformHTTPRedirection, newRequest,
                stateLock, this@IosUrlSessionDownloadTransport::transfersFor,
                completionHandler,
            )
        }

        override fun URLSession(
            session: NSURLSession,
            task: NSURLSessionTask,
            didCompleteWithError: NSError?,
        ) {
            onComplete(session, task, didCompleteWithError)
        }

        override fun URLSessionDidFinishEventsForBackgroundURLSession(session: NSURLSession) {
            // 一次性交付/竞序记位归 `IosBackgroundSessionEvents`（同 stateLock 实例）
            backgroundEvents.deliverFinishedEvents()
        }
    }
}
