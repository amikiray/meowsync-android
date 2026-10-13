@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package app.meowsync.core.download

import app.meowsync.core.network.ServerReachability
import app.meowsync.core.network.ServerUrlProvider
import app.meowsync.core.network.SessionCookies
import app.meowsync.core.network.serverCredentialHeaders
import app.meowsync.core.util.iosNsLog
import io.ktor.http.Url
import io.ktor.http.encodedPath
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.readBytes
import kotlinx.cinterop.reinterpret
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import okio.BufferedSink
import okio.FileSystem
import okio.IOException
import okio.Path
import okio.Path.Companion.toPath
import okio.buffer
import platform.Foundation.NSData
import platform.Foundation.NSError
import platform.Foundation.NSFileHandle
import platform.Foundation.NSHTTPURLResponse
import platform.Foundation.NSLock
import platform.Foundation.NSMutableURLRequest
import platform.Foundation.NSOperationQueue
import platform.Foundation.NSURL
import platform.Foundation.NSURLRequest
import platform.Foundation.NSURLResponse
import platform.Foundation.NSURLSession
import platform.Foundation.NSURLSessionConfiguration
import platform.Foundation.NSURLSessionDataDelegateProtocol
import platform.Foundation.NSURLSessionDataTask
import platform.Foundation.NSURLSessionDownloadDelegateProtocol
import platform.Foundation.NSURLSessionDownloadTask
import platform.Foundation.NSURLSessionResponseAllow
import platform.Foundation.NSURLSessionResponseCancel
import platform.Foundation.NSURLSessionTask
import platform.Foundation.NSURLErrorCancelled
import platform.Foundation.fileHandleForWritingToURL
import platform.Foundation.setValue
import platform.darwin.NSObject
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * `DownloadTransport` 的 iOS 生产实现：`NSURLSession` data task 流式落
 * `.part`——语义逐条对齐 android `OkHttpDownloader`（契约表见 common
 * `DownloadTransport` KDoc）：
 *
 * - `resumeFrom = partFile` 已落盘字节（okio metadata `size`）：>0 发
 *   `Range: bytes=<n>-`；206 追加写（`Content-Range` 起始偏移必须 ==
 *   resumeFrom，错位/缺失按不可信清档重试一次），200 截断重写，416 清档后
 *   无 Range 重试一次；其余非 2xx → `DownloadHttpException`（code 供引擎归因）。
 * - `onStart`：响应头到达、写盘前挂起回调预期总长——data task 路径经
 *   `didReceiveResponse` disposition 门实现：门内起跑子协程跑 `onStart`，
 *   成功开 okio sink 后 `completionHandler(Allow)`，失败/取消 `Cancel`。
 * - `onProgress`：每 `didReceiveData` 写盘+flush 后投 `(已落盘字节,
 *   预期总长)` 进 `Channel`，单消费协程保序执行（对齐 okhttp 行内
 *   回调序；落库节流归引擎 `persistProgress`）。
 * - 协程取消 → `invokeOnCancellation`：置 aborted/abortError + `task.cancel()`
 *   + 响应门兜底放行（Cancel 处置）——**不摘表**：摘表/置 completeSeen/
 *   close sink/清暂存统一归随后的 `didCompleteWithError`→`onComplete`→
 *   `maybeFinish`→`finish` 收口径（取消先摘表会让该径全部落空——onComplete
 *   查表已空早返，`finish()` 永不跑，已开 `.part` sink fd 漏至进程退出）；
 *   在已取消的 continuation 上 resume 是 no-op。
 *
 * 传输差异记档（非契约面）：android 链 `readTimeout=0`（流式不限读超时）
 * vs `NSURLSession` `timeoutIntervalForRequest` 默认 60s 空闲线——持续
 * 传数不触发，死链早夭由引擎 PAUSED+Range 续传自愈，方向等价且更稳；
 * `waitsForConnectivity=false` 对齐 okhttp 失败即抛（引擎自建在线 watcher）；
 * `URLCache=null`/`HTTPCookieStorage=null`/`HTTPShouldSetCookies=false`——
 * 媒体流不入缓存、cookie 走 `SessionCookies` 手动注入（与播放器同口径，
 * 防 NSHTTPCookieStorage 共享池叠加 Cookie 头）。
 *
 * 凭据注入：S2③ 共享件 `serverCredentialHeaders`（`core/network/`——自
 * `IosQueuePlayer` 同源逻辑提取）；host 门控外终链只带 `User-Agent`
 * （对齐 android okhttp 链全局 UA 注入——外部 provider 直链同样带 UA）。
 *
 * §7.5 可达性记账（`ServerContactInterceptor` 等价）：裸 NSURLSession 绕
 * 开 ktor 插件链——server host:port 的任意 HTTP 应答（含非 2xx）→
 * `noteContact`（classify 证活点）、非取消传输层错误 → `noteFailure`
 *（`onComplete` 归因点）；`sameServerAs` host+port 口径与 `/ping` 豁免
 * 同拦截器，取消非失联证据不计（`!isCanceled` 等价）。
 *
 * **后台会话（§3 尽力而为）**：[backgroundSessionIdentifier] 非空即用
 * `backgroundSessionConfigurationWithIdentifier` 建会话并改走
 * `downloadTaskWithRequest`（后台会话禁用 data task）——体由系统先落
 * 临时文件：`didWriteData` 首调时经 `task.response` 走同一分类器并起跑
 * onStart 门，`didFinishDownloadingToURL` 内先把 tmp 改名进 `.tmp`
 * 暂存（`<safe>.staged.part`——改名免费且保回调返回后存活），收口统一
 * 走 `maybeFinalize` 单认领：接受→按 append/截断语义并入 `.part`+fsync→
 * resume；中止→清暂存→失败归因。delegate 事件按 `taskIdentifier`→
 * `Transfer` 表喂回挂起协程；[handleEventsForBackgroundSession] 供
 * AppDelegate `handleEventsForBackgroundURLSession` 接线。
 *
 * v1 DI 走前台默认配置（`IosModules.kt`）；杀进程续传由引擎 DB 状态机
 * +.part Range 兜底，NSURLSession 级后台续跑是增强项。
 */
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
) : DownloadTransport {

    private val sessionIdentifier = backgroundSessionIdentifier

    /** delegate 回调串行队列（响应→数据→完成序天然成立） */
    private val delegateQueue = NSOperationQueue().apply {
        name = "app.meowsync.download.urlsession"
        maxConcurrentOperationCount = 1
    }

    private val delegate = SessionDelegate()

    private val session: NSURLSession = NSURLSession.sessionWithConfiguration(
        configuration = (
            if (backgroundSessionIdentifier != null) {
                NSURLSessionConfiguration
                    .backgroundSessionConfigurationWithIdentifier(backgroundSessionIdentifier)
            } else {
                NSURLSessionConfiguration.defaultSessionConfiguration()
            }
            ).apply {
                // 媒体流不缓存（okhttp 无缓存同口径）；cookie/credential 手动注入
                URLCache = null
                HTTPCookieStorage = null
                HTTPShouldSetCookies = false
                // 离线快速失败——引擎 watcher 恢复后重排（对齐 okhttp 无等待语义）
                waitsForConnectivity = false
            },
        delegate = delegate,
        delegateQueue = delegateQueue,
    )

    /**
     * taskIdentifier → 传输态。delegate 队列（串行）与协程线程都会触达——
     * 全表与各 `Transfer` 可变字段统一由 [stateLock] 守卫。
     */
    private val stateLock = NSLock()
    private val transfers = HashMap<ULong, Transfer>()

    /** §3：后台会话事件流收尾回调（`URLSessionDidFinishEventsForBackgroundURLSession` → 应用侧 handler） */
    private var backgroundEventsHandler: (() -> Unit)? = null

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
     * 时调用；identifier 匹配本传输后台会话则登记 handler，delegate 在
     * `URLSessionDidFinishEventsForBackgroundURLSession` 回放后调用之。
     * 会话须先于事件回放创建——本传输 `init` 即建 `session`，DI 侧
     * `get<DownloadTransport>()` 即完成重建（iosApp Swift 侧
     * `UIApplicationDelegateAdaptor` 缺位——接线属后续分片）。
     */
    fun handleEventsForBackgroundSession(identifier: String, completionHandler: () -> Unit) {
        if (identifier == sessionIdentifier) {
            locked { backgroundEventsHandler = completionHandler }
        }
    }

    // ── DownloadTransport ──

    override suspend fun download(
        url: String,
        partFile: PlatformFile,
        onStart: suspend (totalBytes: Long?) -> Unit,
        onProgress: suspend (bytes: Long, total: Long?) -> Unit,
    ): DownloadResult {
        // 复刻 OkHttpDownloader.download：已落盘字节→Range；416/错位 206
        // 清档无 Range 重试一次
        var resumeFrom = partFile.size()
        var rangeRetried = false
        while (true) {
            // 续传语义对拍留痕（G4）：Range 发不发出/从哪续一目了然
            iosNsLog(
                "DLTransport: GET resumeFrom=$resumeFrom file=${partFile.getName()} " +
                    "url=${redactUrlForLog(url)}",
            )
            try {
                return executeOnce(url, partFile, resumeFrom, onStart, onProgress)
            } catch (e: DownloadHttpException) {
                // 服务端不满足 Range（本地残件可能比资源还长）——清档整下
                if (e.code == HTTP_RANGE_NOT_SATISFIABLE && resumeFrom > 0 && !rangeRetried) {
                    rangeRetried = true
                    partFile.delete()
                    resumeFrom = 0
                    continue
                }
                throw e
            } catch (e: RangeMismatchException) {
                // 错位 206——同 416 语义：清档无 Range 整下
                if (resumeFrom > 0 && !rangeRetried) {
                    rangeRetried = true
                    partFile.delete()
                    resumeFrom = 0
                    continue
                }
                throw e
            }
        }
    }

    /**
     * 单次尝试：建 task → delegate 事件驱动 → suspendCancellableCoroutine
     * 挂起至 `Transfer` finalize。
     * `coroutineScope` 包住挂起段：onStart 门控协程与 progress 消费协程作
     * 为子协程，取消/失败全链传播，`download()` 返回前排干 progress。
     */
    private suspend fun executeOnce(
        url: String,
        partFile: PlatformFile,
        resumeFrom: Long,
        onStart: suspend (Long?) -> Unit,
        onProgress: suspend (Long, Long?) -> Unit,
    ): DownloadResult = coroutineScope {
        val scope = this
        val progressChan = Channel<Pair<Long, Long?>>(Channel.UNLIMITED)
        // 串行消费保序——onProgress 为 suspend 口，逐块顺序执行对齐 okhttp 行内回调
        launch {
            for ((bytes, total) in progressChan) onProgress(bytes, total)
        }
        try {
            suspendCancellableCoroutine { cont ->
                val request = buildRequest(url, resumeFrom)
                val transfer = Transfer(
                    partFile = partFile,
                    requestUrl = url,
                    resumeFrom = resumeFrom,
                    isDownloadTask = sessionIdentifier != null,
                    onStart = onStart,
                    scope = scope,
                    progressChan = progressChan,
                    cont = cont,
                )
                val task: NSURLSessionTask =
                    if (transfer.isDownloadTask) {
                        session.downloadTaskWithRequest(request)
                    } else {
                        session.dataTaskWithRequest(request)
                    }
                transfer.task = task
                locked { transfers[task.taskIdentifier] = transfer }
                cont.invokeOnCancellation { onCallerCancel(transfer, task) }
                task.resume()
            }
        } finally {
            // didComplete/cancel 路径已 close；此处兜底（含建 task 前抛错）
            progressChan.close()
        }
    }

    private fun buildRequest(url: String, resumeFrom: Long): NSURLRequest {
        val nsUrl = NSURL.URLWithString(url)
            ?: throw IllegalArgumentException("malformed url: $url")
        val request = NSMutableURLRequest.requestWithURL(nsUrl)
        request.setValue(userAgent, forHTTPHeaderField = "User-Agent")
        if (resumeFrom > 0) request.setValue("bytes=$resumeFrom-", forHTTPHeaderField = "Range")
        serverCredentialHeaders(serverUrlProvider, sessionCookies, downloadToken, url)
            .forEach { (k, v) -> request.setValue(v, forHTTPHeaderField = k) }
        return request
    }

    /**
     * 协程取消收口：置 aborted/abortError + 响应门兜底放行 + `task.cancel()`。
     * **不摘表**——`cancel()` 必触发 `didCompleteWithError(Cancelled)`（task
     * 已 resume；系统对取消 task 保证该回调），摘表/置 completeSeen/close
     * sink/清暂存统一归 `onComplete`→`maybeFinish`→`finish` 径。先摘表则
     * `onComplete` 查表落空早返：completeSeen 永不置、finish 永不跑，已开
     * `.part` sink fd 漏至进程退出（K/N 无 finalizer，高频 pause/resume
     * 累计 EMFILE）。fail 对已取消 cont no-op，归因无差。
     */
    private fun onCallerCancel(t: Transfer, task: NSURLSessionTask) {
        t.setAbort(CancellationException("download coroutine cancelled"))
        t.progressChan.close()
        t.deliverResponse(NSURLSessionResponseCancel)
        task.cancel()
    }

    // ── delegate 事件入口（串行 delegateQueue 上执行）──

    /** data task：响应门——分类→起跑 onStart 门控协程→交付 disposition */
    private fun onResponse(
        task: NSURLSessionDataTask,
        response: NSURLResponse,
        handler: (Long) -> Unit,
    ) {
        val t = locked { transfers[task.taskIdentifier] }
        if (t == null) {
            handler(NSURLSessionResponseCancel)
            return
        }
        var sawHttp = false
        val abort = locked {
            t.responseHandler = handler
            classify(t, response).also { sawHttp = t.sawHttpResponse }
        }
        if (sawHttp) noteServerContact(t.requestUrl)
        if (abort != null) {
            t.setAbort(abort)
            t.deliverResponse(NSURLSessionResponseCancel)
            return
        }
        t.launchOnStartGate()
    }

    /** data task：写盘块——sink 已随 Allow 开好；写失败归因+取消 */
    private fun onData(task: NSURLSessionDataTask, data: NSData) {
        val t = locked { transfers[task.taskIdentifier] } ?: return
        val len = data.length.toInt()
        val bytes = data.bytes
        if (len <= 0 || bytes == null) return
        val progress = try {
            // readBytes 的 ByteArray 分配移入 try——分配失败 Throwable 逸出
            // delegate 回调在 K/N 下穿透 ObjC 边界=crash，按写失败归因收口
            val chunk = bytes.reinterpret<ByteVar>().readBytes(len)
            locked {
                val sink = t.sink ?: throw IOException("data before response accepted")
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
        task: NSURLSessionDownloadTask,
        totalBytesWritten: Long,
    ) {
        val t = locked { transfers[task.taskIdentifier] } ?: return
        t.ensureStarted(task)
        val progress = locked {
            t.written = totalBytesWritten
            t.prefix + t.written to t.expectedTotal
        }
        t.progressChan.trySend(progress)
    }

    /**
     * download task：体已全落系统临时文件——改名进 `.tmp` 暂存保活
     * （系统在本回调返回后删除 tmp；收口在 maybeFinalize 统一并入 .part）。
     */
    private fun onFinishedToFile(task: NSURLSessionDownloadTask, location: NSURL) {
        val t = locked { transfers[task.taskIdentifier] } ?: return
        t.ensureStarted(task)   // 0 字节响应不触发 didWriteData——此处兜底分类
        val tmp = location.path?.toPath()
        if (tmp == null) {
            t.setAbort(IOException("download tmp file missing"))
            task.cancel()
            return
        }
        // written 兜底校准：tmp 实际大小（didWriteData 未发时保持账面一致）
        val tmpSize = FileSystem.SYSTEM.metadataOrNull(tmp)?.size ?: 0L
        val staged = locked {
            t.written = tmpSize
            t.staged
        }
        try {
            staged.parent?.let {
                if (!FileSystem.SYSTEM.exists(it)) FileSystem.SYSTEM.createDirectories(it)
            }
            // 上次中止尝试可能留同名暂存件——先清再移
            if (FileSystem.SYSTEM.exists(staged)) FileSystem.SYSTEM.delete(staged)
            FileSystem.SYSTEM.atomicMove(tmp, staged)
        } catch (e: Throwable) {
            t.setAbort(e)
            task.cancel()
        }
    }

    private fun onComplete(task: NSURLSessionTask, error: NSError?) {
        val t = locked { transfers.remove(task.taskIdentifier) } ?: return
        // S1 失败记账：非取消的传输层错误（无 HTTP 应答到手的 IO 失败面）
        // → noteFailure；取消（我方 abort/外部 cancelled）非失联证据豁免
        //（`ServerContactInterceptor` 的 `!isCanceled` 同口径）
        if (error != null && error.code != NSURLErrorCancelled) {
            noteServerFailure(t.requestUrl)
        }
        // 响应门未达即终（headers 前失败/门协程被取消未起跑）——强制定案
        // 收口，否则 download() 无事件续推挂起；残余 disposition 兜底 Cancel
        // 释放。门协程在飞（job.isActive）时不抢跑——其尾部必然自收口。
        val orphanHandler = locked {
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

    private fun NSError.toThrowable(): Throwable =
        if (code == NSURLErrorCancelled) {
            // 我方主动 Cancel 的归因先于本路径生效（abortError 优先），到达
            // 此处的 Cancelled 只剩外部/系统取消——先映射协程取消语义，
            // finish() 按 `!aborted` 再判定改映射 IOException（N2 归因）
            CancellationException("download task cancelled")
        } else {
            IOException("NSURLSession error $code ($domain): $localizedDescription")
        }

    // ── §7.5 可达性记账（`ServerContactInterceptor` 等价——裸 NSURLSession 不
    //    经 ktor 插件链，下载流量须自行回灌）──

    /**
     * 拿到 HTTP 应答（含非 2xx——服务器活着）→ `noteContact(host, port)`。
     * host/port 传 request URL 实拍（不重读 provider——应答到手时 base 或已
     * 切换，重读会把旧应答记到新 host 名下=TOCTOU，同拦截器注释）。
     */
    private fun noteServerContact(url: String) {
        val hp = serverHostPort(url) ?: return
        reachability()?.noteContact(hp.first, hp.second)
    }

    /** server host:port 的 IO 失败（取消不记账——调用点已豁免）→ `noteFailure` */
    private fun noteServerFailure(url: String) {
        if (serverHostPort(url) == null) return
        reachability()?.noteFailure()
    }

    /**
     * `Url.sameServerAs` 口径（`MeowSyncTransport` 私有同源——host+port 精确
     * 匹配，ktor `Url.port` 为生效端口）+ `/ping` 豁免（本传输不打探活路径，
     * 豁免为口径对齐的防御位）。非命中 → null。
     */
    private fun serverHostPort(url: String): Pair<String, Int>? {
        val base = serverUrlProvider.currentHttpUrlString()
            ?.let { runCatching { Url(it) }.getOrNull() } ?: return null
        val req = runCatching { Url(url) }.getOrNull() ?: return null
        if (req.host != base.host || req.port != base.port || req.encodedPath == "/ping") {
            return null
        }
        return req.host to req.port
    }

    /**
     * 惰性槽解析+异常静默：delegate 回调内抛 Throwable 会穿透 ObjC 边界
     *（K/N 下 crash）——记账失败只丢一次证活，看门狗探测兜底裁决。
     */
    private fun reachability(): ServerReachability? =
        runCatching { serverReachability() }.getOrNull()

    /**
     * 响应对拍（复刻 `OkHttpDownloader.executeOnce` 头校验段——
     * 416/非 2xx 前置短路、206+resume 的 Content-Range 校验、prefix/total/
     * content 头提取）。返回 null=接受；非 null=归因错误。须在 [stateLock] 内调。
     */
    private fun classify(t: Transfer, response: NSURLResponse): Throwable? {
        val resp = response as? NSHTTPURLResponse
            ?: return IOException("non-http response")
        // 拿到任意 HTTP 应答（含非 2xx——服务器活着）即证活；记账在调用点
        // 出锁后执行（S1，`ServerContactInterceptor` 同口径）
        t.sawHttpResponse = true
        val code = resp.statusCode
        when {
            code == HTTP_RANGE_NOT_SATISFIABLE.toLong() -> {
                iosNsLog("DLTransport: 416 resumeFrom=${t.resumeFrom}（清档整下）")
                return DownloadHttpException(HTTP_RANGE_NOT_SATISFIABLE, "range not satisfiable")
            }
            code < 200 || code > 299 -> {
                iosNsLog("DLTransport: HTTP $code resumeFrom=${t.resumeFrom}")
                return DownloadHttpException(
                    code.toInt(),
                    NSHTTPURLResponse.localizedStringForStatusCode(code),
                )
            }
        }
        val append = code == HTTP_PARTIAL.toLong() && t.resumeFrom > 0
        if (append) {
            // 续传校验：Content-Range 起始偏移必须 == resumeFrom，
            // 错位/缺失一律按不可信处理（RangeMismatch → 清档重下）
            val start = CONTENT_RANGE_RE
                .find(resp.valueForHTTPHeaderField("Content-Range") ?: "")
                ?.groupValues?.get(1)
                ?.toLongOrNull()
            if (start != t.resumeFrom) {
                iosNsLog(
                    "DLTransport: 206 Content-Range 错位 start=${start ?: -1} " +
                        "!= resumeFrom=${t.resumeFrom}（清档整下）",
                )
                return RangeMismatchException(start ?: -1L, t.resumeFrom)
            }
            iosNsLog("DLTransport: 206 续传命中 start=$start")
        } else if (t.resumeFrom > 0) {
            iosNsLog("DLTransport: HTTP $code 全量重写（服务端未按 Range 回 206）")
        }
        t.prefix = if (append) t.resumeFrom else 0L
        val contentLength = resp.expectedContentLength.takeIf { it >= 0 }
        t.expectedTotal = contentLength?.plus(t.prefix)
        t.contentType = resp.valueForHTTPHeaderField("Content-Type") ?: resp.MIMEType
        t.contentDisposition = resp.valueForHTTPHeaderField("Content-Disposition")
        t.finalUrl = resp.URL?.absoluteString ?: t.requestUrl
        return null
    }

    // ── 单次传输态（可变字段全在 stateLock 内读写）──

    private inner class Transfer(
        val partFile: PlatformFile,
        val requestUrl: String,
        val resumeFrom: Long,
        val isDownloadTask: Boolean,
        val onStart: suspend (Long?) -> Unit,
        val scope: CoroutineScope,
        val progressChan: Channel<Pair<Long, Long?>>,
        val cont: CancellableContinuation<DownloadResult>,
    ) {
        var task: NSURLSessionTask? = null
        var finalUrl: String = requestUrl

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
        val staged: Path = stagedPathFor(partFile)   // download task：didFinish 暂存点
        var sink: BufferedSink? = null
        var prefix = 0L
        var written = 0L
        var expectedTotal: Long? = null
        var contentType: String? = null
        var contentDisposition: String? = null

        fun aborted(): Boolean = locked { aborted }

        fun setAbort(e: Throwable) {
            locked {
                aborted = true
                if (abortError == null) abortError = e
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
                        onStart(locked { expectedTotal })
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
            locked { gateJob = job }
            job.start()
        }

        /** download task 惰性起点：首个内容回调（didWriteData/didFinish）时分类+起跑门 */
        fun ensureStarted(task: NSURLSessionTask) {
            var launchGate = false
            var missingResponse = false
            var sawHttp = false
            var abort: Throwable? = null
            locked {
                if (!classified) {
                    classified = true
                    val r = task.response
                    if (r == null) {
                        missingResponse = true
                    } else {
                        abort = classify(this, r)
                        launchGate = abort == null
                        sawHttp = sawHttpResponse
                    }
                }
            }
            if (sawHttp) noteServerContact(requestUrl)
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
                partFile.getParentFile()?.let {
                    if (!it.exists()) it.mkdirs()
                }
                sink = (
                    if (prefix > 0) {
                        FileSystem.SYSTEM.appendingSink(partFile.path)
                    } else {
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
                runCatching { FileSystem.SYSTEM.delete(staged) }
                fail(failure)
                return
            }
            try {
                mergeStaged()
                fsync()
            } catch (e: Throwable) {
                runCatching { FileSystem.SYSTEM.delete(staged) }
                fail(e)
                return
            }
            // 锁外读字段安全：finish 仅经 maybeFinish 的 finishClaimed 单认领
            // 进入——锁获取建立 happens-before，此前所有锁内写对本方可见
            iosNsLog(
                "DLTransport: 完成 file=${partFile.getName()} " +
                    "bytes=${prefix + written} total=${expectedTotal ?: -1}",
            )
            complete(
                DownloadResult(
                    bytes = prefix + written,
                    totalBytes = expectedTotal,
                    contentType = contentType,
                    contentDisposition = contentDisposition,
                    url = finalUrl,
                ),
            )
        }

        /** download task：staged→.part（append→追加写；否则原子改名=截断重写） */
        private fun mergeStaged() {
            if (!isDownloadTask || !FileSystem.SYSTEM.exists(staged)) return
            if (prefix > 0) {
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
                if (partFile.exists()) partFile.delete()
                FileSystem.SYSTEM.atomicMove(staged, partFile.path)
            }
        }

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

        fun complete(result: DownloadResult) {
            cont.resume(result)
        }

        fun fail(e: Throwable) {
            cont.resumeWithException(e)
        }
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
            onResponse(dataTask, didReceiveResponse, completionHandler)
        }

        override fun URLSession(
            session: NSURLSession,
            dataTask: NSURLSessionDataTask,
            didReceiveData: NSData,
        ) {
            onData(dataTask, didReceiveData)
        }

        override fun URLSession(
            session: NSURLSession,
            downloadTask: NSURLSessionDownloadTask,
            didWriteData: Long,
            totalBytesWritten: Long,
            totalBytesExpectedToWrite: Long,
        ) {
            onWriteData(downloadTask, totalBytesWritten)
        }

        override fun URLSession(
            session: NSURLSession,
            downloadTask: NSURLSessionDownloadTask,
            didFinishDownloadingToURL: NSURL,
        ) {
            onFinishedToFile(downloadTask, didFinishDownloadingToURL)
        }

        override fun URLSession(
            session: NSURLSession,
            task: NSURLSessionTask,
            didCompleteWithError: NSError?,
        ) {
            onComplete(task, didCompleteWithError)
        }

        override fun URLSessionDidFinishEventsForBackgroundURLSession(session: NSURLSession) {
            locked { backgroundEventsHandler }?.invoke()
        }
    }

    private class RangeMismatchException(start: Long, expected: Long) :
        IOException("Content-Range start=$start != resumeFrom=$expected")

    private companion object {
        const val HTTP_PARTIAL = 206
        const val HTTP_RANGE_NOT_SATISFIABLE = 416

        // Content-Range: bytes <start>-<end>/<total|*>
        val CONTENT_RANGE_RE = Regex("""(?i)bytes\s+(\d+)-\d+/(\d+|\*)""")

        /** .part 落盘字节数（缺件=0——对齐 `File.length()` 缺件 0 语义） */
        fun PlatformFile.size(): Long =
            FileSystem.SYSTEM.metadataOrNull(path)?.size ?: 0L

        fun closeQuietly(s: BufferedSink?) {
            if (s != null) runCatching { s.close() }
        }

        /**
         * download task 暂存点名：`<part 名去 .part>.staged.part`——同目录、
         * `.part` 后缀命中 `reapOrphanParts` 清扫口径（记档：它不在引擎
         * `protectedNames` 集合内——中止残留暂存件按孤儿 .part 超龄清，
         * v1 后台会话路径休眠，语义可接受）。
         */
        fun stagedPathFor(partFile: PlatformFile): Path {
            val parent = requireNotNull(partFile.getParentFile()) {
                "partFile 无父目录: ${partFile.getAbsolutePath()}"
            }
            return parent.path / (partFile.getName().removeSuffix(".part") + ".staged.part")
        }
    }
}
