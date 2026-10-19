@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package io.github.aimkiray.meowsync.core.download

import io.github.aimkiray.meowsync.core.network.SESSION_AUTH_HEADER
import io.github.aimkiray.meowsync.core.network.SESSION_CREDENTIAL_HEADERS
import io.github.aimkiray.meowsync.core.network.ServerReachability
import io.github.aimkiray.meowsync.core.network.ServerUrlProvider
import io.github.aimkiray.meowsync.core.network.SessionCookies
import io.github.aimkiray.meowsync.core.network.epochMillisNow
import io.github.aimkiray.meowsync.core.network.isSessionAuthMarked
import io.github.aimkiray.meowsync.core.network.sameOrigin
import io.github.aimkiray.meowsync.core.network.serverCredentialHeaders
import io.github.aimkiray.meowsync.core.network.withoutSessionCredentials
import io.github.aimkiray.meowsync.core.util.iosNsLog
import io.ktor.http.Url
import io.ktor.http.encodedPath
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.readBytes
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.usePinned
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
import platform.Foundation.NSPOSIXErrorDomain
import platform.Foundation.NSURL
import platform.Foundation.NSURLRequest
import platform.Foundation.NSURLResponse
import platform.Foundation.NSURLSession
import platform.Foundation.NSURLSessionConfiguration
import platform.Foundation.NSURLSessionDataDelegateProtocol
import platform.Foundation.NSURLSessionDataTask
import platform.Foundation.NSURLSessionDownloadDelegateProtocol
import platform.Foundation.NSURLSessionDownloadTask
import platform.Foundation.NSURLSessionDownloadTaskResumeData
import platform.Foundation.NSURLSessionResponseAllow
import platform.Foundation.NSURLSessionResponseCancel
import platform.Foundation.NSURLSessionTask
import platform.Foundation.NSURLErrorCancelled
import platform.Foundation.NSURLErrorCannotCreateFile
import platform.Foundation.NSURLErrorCannotMoveFile
import platform.Foundation.NSURLErrorCannotWriteToFile
import platform.Foundation.NSUnderlyingErrorKey
import platform.Foundation.dataWithBytes
import platform.Foundation.fileHandleForWritingToURL
import platform.Foundation.setValue
import platform.darwin.NSObject
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue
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
 *   G5：二参 overload 实报 `(预期总长, 尚需写入字节)`——尚需写入=本次
 *   响应 Content-Length（206 续传余量/200 全长，与 `OkHttpDownloader`
 *   `onStart(total, contentLength)` 同口径，D4 存储门按余量判）。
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
 * background 会话下停滞/挂起归 `timeoutIntervalForResource` 裁决（默认
 * 7 天整任务资源时限，request 档不再约束 daemon 代管传输）；
 * `waitsForConnectivity=false` 对齐 okhttp 失败即抛（引擎自建在线 watcher）；
 * `URLCache=null`/`HTTPCookieStorage=null`/`HTTPShouldSetCookies=false`——
 * 媒体流不入缓存、cookie 走 `SessionCookies` 手动注入（与播放器同口径，
 * 防 NSHTTPCookieStorage 共享池叠加 Cookie 头）。
 *
 * 凭据注入：S2③ 共享件 `serverCredentialHeaders`（`core/network/`——自
 * `IosQueuePlayer` 同源逻辑提取）；host 门控外终链只带 `User-Agent`
 * （对齐 android okhttp 链全局 UA 注入——外部 provider 直链同样带 UA）。
 *
 * **重定向凭据隔离（S1b——S1 的生产修复）**：服务端 `/stream`、
 * `/audio-proxy/t/<token>`、尾段 `/img-proxy` 以 302 跳外部 CDN，`NSURLSession`
 * 默认把原请求头（含上述 Cookie/x-download-token）原样转带到重定向
 * 目标。S1 的拦截件——delegate `willPerformHTTPRedirection` 按 host 摘
 * 帽——只在**前台会话**生效：Apple 明文 background 会话恒自动跟跳、
 * 该回调永不触发（生产恒注入 [backgroundSessionIdentifier]，S1 门在
 * daemon 路径上是死代码，跨域 302 即泄凭据）。S1b 改为**会话级分轨**：
 * - **凭据轨**（[sessionFg]，默认会话 dataTask）：`serverCredentialHeaders`
 *   判定将注入凭据的请求一律走此——前台会话逐跳回调 S1 门，跨域摘帽
 *  （mutable copy 摘除会话凭据头后放行）、同域原样放行语义逐位不变；
 *   `.part`+Range 续传与 android `OkHttpDownloader` 原口径同件。
 * - **净荷轨**（[sessionBg]，后台会话 downloadTask）：判定零凭据的请求
 *  （外部 provider 直链/免鉴权路径）——daemon 自动跟跳亦无可泄头；
 *   resumeData/staged 续传面不变。「daemon 永不持会话凭据」由构造保证：
 *   净荷轨请求注入表为空、出站再经 `withoutSessionCredentials` 机械
 *   摘帽一遍（防注入面回归），而非仅靠路由判定。
 * 路由谓词即注入谓词（同一 `serverCredentialHeaders` 返回值）——「将携
 * 带秘密」与「交给 daemon」由单一口径裁决互斥，无第二判定面漂移。
 * [backgroundSessionIdentifier] 缺位（单测/非生产注入）则无净荷轨，全部
 * 走凭据轨——与旧「无 identifier=default+dataTask」语义逐位一致。
 *
 * §7.5 可达性记账（`ServerContactInterceptor` 等价）：裸 NSURLSession 绕
 * 开 ktor 插件链——server host:port 的任意 HTTP 应答（含非 2xx）→
 * `noteContact`（classify 证活点）、非取消传输层错误 → `noteFailure`
 *（`onComplete` 归因点）；`sameServerAs` host+port 口径与 `/ping` 豁免
 * 同拦截器，取消非失联证据不计（`!isCanceled` 等价）。
 *
 * **后台会话（§3 尽力而为——S1b 净荷轨）**：[backgroundSessionIdentifier]
 * 非空即用 `backgroundSessionConfigurationWithIdentifier` 建 [sessionBg]
 * 并改走 `downloadTaskWithRequest`（后台会话禁用 data task）——体由系统
 * 先落临时文件：`didWriteData` 首调时经 `task.response` 走同一分类器并
 * 起跑 onStart 门，`didFinishDownloadingToURL` 内先把 tmp 改名进 `.tmp`
 * 暂存（`<safe>.staged.part`——改名免费且保回调返回后存活），收口统一
 * 走 `maybeFinalize` 单认领：接受→按 append/截断语义并入 `.part`+fsync→
 * resume；中止→清暂存→失败归因。delegate 事件按 `taskIdentifier`→
 * `Transfer` 分表喂回挂起协程（S1b：taskIdentifier 仅会话内唯一，两会话
 * 各自编号会撞键，按会话分表）；[handleEventsForBackgroundSession] 供
 * AppDelegate `handleEventsForBackgroundURLSession` 接线。
 * S1b 边界：净荷轨只接零凭据 URL（daemon 自动跟跳无凭据可泄）——挂起
 * 代管收益保留在外部直链/免鉴权路径上；凭据轨（server host 门控路径）
 * 走 [sessionFg] 前台 dataTask，挂起时按失败→引擎 PAUSED+`.part`+Range
 * 续传收口（= P5a 前既有语义，中断不丢已落盘字节）。
 *
 * **downloadTask 路径的中断续传（N1）**：`.part` 只在成功收口时产出，
 * 中断（pause/断网/失败）期间体在 daemon tmp——续传语义改由 resumeData
 * 承载（= android `.part`+Range 的等效件，daemon 已下字节不丢）：
 * - 捕获：引擎主动停走 `cancelByProducingResumeData` 回调；失败走
 *   `didCompleteWithError` 的 `userInfo[NSURLSessionDownloadTaskResumeData]`；
 *   data 可 null（未起传/服务端不可续——ETag/Last-Modified 缺位）→ 不产件整下。
 * - 持久化：`.tmp/<safe>.resume`（`stagedPathFor` 同目录规范，原子写
 *   `.wip`→atomicMove）；进程存活期续传与跨进程续传同吃这一件。
 *   S1b：落盘体带魔数信封——自证产自净荷轨零凭据请求。
 * - 消费：`download()` 的 downloadTask 分支 `partFile.size()==0 &&
 *   .resume 在` → `downloadTaskWithResumeData`（消费即删；S1b 信封门——
 *   无魔数的旧版凭据态残件按死信整下，不喂 daemon）；`.part>0`
 *   的既有 Range-append 路径优先（老 .part 兼容面保留）；resume task
 *   成功/200 全量重写后清 `.resume`。
 * - 清扫：`.resume` 纳入 `reapOrphanParts` 清扫面（孤儿超龄清），
 *   非终态行同名件受 `protectedNames` 保护；行删除走
 *   `deleteArtifacts` 同清。
 *
 * **daemon 代管边界（杀进程续传实况）**：
 * - app 挂起（进程存活）：`transfers` 表在内存——daemon 事件正常回放
 *   并入本路径，挂起态完成走同一 maybeFinalize 收口；
 * - 杀进程后：DB 行 RUNNING→QUEUED（引擎冷启动恢复）→ `download()`
 *   重跑——`.resume` 已捕获时 resumeData 续传，未捕获窗口（daemon
 *   事件回放入 `transfers` 空表早返、daemon tmp 被弃）引擎全量重下，
 *   即「DB 行恢复兜底」——不再由 `.part` Range 兜底（downloadTask
 *   路径 `.part` 恒 0）。
 * - data task 路径（S1b 凭据轨，含无 backgroundSessionIdentifier 部署）
 *   无 resumeData 机制——`.part`+Range 原语义不动；中断即盘内残件
 *   续传，杀进程后 DB 行恢复+Range 同兜底。
 * - S1b 升级边界：旧版生产的 `.resume` 凭据态工件（凭据轨 URL 曾在
 *   daemon 上跑的残留）因同 URL 改走凭据轨不再被消费——陈旧件按
 *   `reapOrphanParts` 超龄清扫，不会把内嵌凭据重新喂给 daemon。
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
        name = "io.github.aimkiray.meowsync.download.urlsession"
        maxConcurrentOperationCount = 1
    }

    private val delegate = SessionDelegate()

    /** 两会话共用配置口径（S1b 提取——与原单会话 apply 块逐位同语义） */
    private fun NSURLSessionConfiguration.applyDownloadPolicy(): NSURLSessionConfiguration = apply {
        // 媒体流不缓存（okhttp 无缓存同口径）；cookie/credential 手动注入
        URLCache = null
        HTTPCookieStorage = null
        HTTPShouldSetCookies = false
        // 离线快速失败——引擎 watcher 恢复后重排（对齐 okhttp 无等待语义）
        waitsForConnectivity = false
    }

    /**
     * S1b 凭据轨：默认（前台）会话 dataTask——`willPerformHTTPRedirection`
     * 在前台会话上逐跳回调，S1 凭据门实时生效；所有将携带会话凭据的请求
     * 走此轨（`.part`+Range 续传面，android `OkHttpDownloader` 同件）。
     * [backgroundSessionIdentifier] 缺位时本轨即唯一会话（旧语义不变）。
     */
    private val sessionFg: NSURLSession = NSURLSession.sessionWithConfiguration(
        configuration = NSURLSessionConfiguration.defaultSessionConfiguration()
            .applyDownloadPolicy(),
        delegate = delegate,
        delegateQueue = delegateQueue,
    )

    /**
     * S1b 净荷轨：后台（daemon 代管）会话 downloadTask——**只接零凭据请求**
     *（daemon 自动跟跳重定向不回调 S1 门；零凭据=结构性无泄面）。
     * [backgroundSessionIdentifier] 缺位为 null——凭据轨兜底全部流量；
     * 杀进程后事件回放经 [handleEventsForBackgroundSession] 收口。
     */
    private val sessionBg: NSURLSession? = backgroundSessionIdentifier?.let {
        NSURLSession.sessionWithConfiguration(
            configuration = NSURLSessionConfiguration
                .backgroundSessionConfigurationWithIdentifier(it)
                .applyDownloadPolicy(),
            delegate = delegate,
            delegateQueue = delegateQueue,
        )
    }

    /**
     * taskIdentifier → 传输态（按会话分表——S1b：taskIdentifier 仅会话内
     * 唯一，凭据轨/净荷轨各自从 1 编号会撞键）。delegate 队列（串行）与
     * 协程线程都会触达——全表与各 `Transfer` 可变字段统一由 [stateLock] 守卫。
     */
    private val stateLock = NSLock()
    private val transfersFg = HashMap<ULong, Transfer>()
    private val transfersBg = HashMap<ULong, Transfer>()

    /**
     * S1b：task 所属会话的分表——`session === sessionBg` 判净荷轨
     *（sessionBg 缺位时恒凭据轨表；delegate 回调的 `session` 实参即路由依据）。
     */
    private fun transfersFor(session: NSURLSession): HashMap<ULong, Transfer> =
        if (session === sessionBg) transfersBg else transfersFg

    /** §3：后台会话事件流收尾回调（`URLSessionDidFinishEventsForBackgroundURLSession` → 应用侧 handler） */
    private var backgroundEventsHandler: (() -> Unit)? = null

    /**
     * DidFinish 先于 handler 登记的竞序记位：`get<DownloadTransport>()` 建会话
     * 即触发回放（delegateQueue 并发），若回放完毕（DidFinish 已发）时
     * AppDelegate 侧 handler 尚未登记，登记点读此位立即直调——
     * `completionHandler` 不丢即不触系统看门狗。
     * S3：记位带时间戳——合法「wake→登记」竞序窗亚秒级；运行期
     * DidFinish（非 wake 场景：TDM lazy 建会话后 daemon 投递批收尾）也会
     * 置位，若不界窗，隔久的下一次登记会被污染成「就地交付」误放。
     * 仅 `now - didFinishAtMs < 60s` 才就地交付，过期位消费即弃。
     */
    private var backgroundEventsFinishedAtMs: Long? = null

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
     * 会话须先于事件回放创建——本传输 `init` 即建 `session`，DI 侧
     * `get<DownloadTransport>()` 即完成重建。返回是否登记/受理：
     * identifier 不匹配（本会话非后台配置）→ false，调用方须直调
     * completionHandler 防系统挂起。
     */
    fun handleEventsForBackgroundSession(identifier: String, completionHandler: () -> Unit): Boolean {
        if (identifier != sessionIdentifier) return false
        var displaced: (() -> Unit)? = null
        var staleDropped = false
        val fireNow = locked {
            val finishedAt = backgroundEventsFinishedAtMs
            backgroundEventsFinishedAtMs = null     // 竞序位消费即清（过期位同弃）
            if (finishedAt != null &&
                epochMillisNow() - finishedAt < BG_EVENTS_RACE_WINDOW_MS
            ) {
                // 合法 wake 竞序：回放先于登记完毕——就地交付
                true
            } else {
                staleDropped = finishedAt != null
                // S5：同 identifier 二次登记覆盖旧 handler——旧值就地交付
                // 防泄漏（completionHandler 不调会触系统看门狗挂起）
                displaced = backgroundEventsHandler
                backgroundEventsHandler = completionHandler
                false
            }
        }
        displaced?.let {
            iosNsLog("BGSession: 同 identifier 二次登记——就地交付被覆盖的旧 handler")
            dispatch_async(dispatch_get_main_queue()) { it() }
        }
        when {
            fireNow -> {
                // n4：就地交付与登记待回放两分支分别留痕
                iosNsLog("BGSession: DidFinish 已回放先于登记——completionHandler 就地交付")
                dispatch_async(dispatch_get_main_queue()) { completionHandler() }
            }
            staleDropped -> iosNsLog(
                "BGSession: 过期 DidFinish 竞序位（>${BG_EVENTS_RACE_WINDOW_MS / 1000}s，" +
                    "运行期回放污染）丢弃——handler 正常登记待下轮回放",
            )
            else -> iosNsLog("BGSession: completionHandler 已登记——待 DidFinishEvents 回放交付")
        }
        return true
    }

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
                if (shouldRetryRangeNotSatisfiable(e.code, resumeFrom, rangeRetried)) {
                    rangeRetried = true
                    partFile.delete()
                    resumeFrom = 0
                    continue
                }
                throw e
            } catch (e: DownloadRangeMismatchException) {
                // 错位 206——同 416 语义：清档无 Range 整下；
                // G5：resumeFrom==0 的野生 206 同路径重发一次（同请求再发，
                // 惯性错响第二次即抛；partFile.delete() 对 0 字节件为 no-op）
                if (shouldRetryRangeMismatch(rangeRetried)) {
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
        onStart: suspend (Long?, Long?) -> Unit,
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
                // S1b 分轨判定：路由谓词=注入谓词——`serverCredentialHeaders`
                // 返回非空（本请求将携带会话凭据）→ 凭据轨 sessionFg dataTask
                //（前台会话 S1 门 live）；空（外部直链/免鉴权路径）→ 净荷轨
                // sessionBg downloadTask（daemon 自动跟跳亦无凭据可泄）。
                // sessionBg 缺位恒凭据轨——无 identifier 部署语义不变。
                val credentialHeaders =
                    serverCredentialHeaders(serverUrlProvider, sessionCookies, downloadToken, url)
                val viaBackground = sessionBg != null && credentialHeaders.isEmpty()
                iosNsLog(
                    "DLTransport: 分轨 ${if (viaBackground) "净荷轨 sessionBg downloadTask" else "凭据轨 sessionFg dataTask"} " +
                        "url=${redactUrlForLog(url)}",
                )
                val request = buildRequest(url, resumeFrom, credentialHeaders, viaBackground)
                val transfer = Transfer(
                    partFile = partFile,
                    requestUrl = url,
                    resumeFrom = resumeFrom,
                    isDownloadTask = viaBackground,
                    onStart = onStart,
                    scope = scope,
                    progressChan = progressChan,
                    cont = cont,
                )
                val task: NSURLSessionTask =
                    if (transfer.isDownloadTask) {
                        // N1 消费点：.part 恒 0 且有 .resume → resumeData
                        // 续传（daemon 已下字节不丢）；resumeFrom>0 走既有
                        // Range-append 路径（老 .part 兼容面保留）。
                        // S1b：.resume 工件由净荷轨自产自销——内嵌原始请求
                        // 零凭据，跟跳无泄；凭据轨 URL 恒不产/不消费 .resume
                        val bg = requireNotNull(sessionBg) {
                            "净荷轨缺 sessionBg（viaBackground 判定不一致）"
                        }
                        val resumeData =
                            if (resumeFrom == 0L) consumeResumeData(transfer.resumeFile) else null
                        if (resumeData != null) {
                            locked { transfer.usedResumeData = true }
                            iosNsLog(
                                "DLTransport: resumeData 续传 file=${partFile.getName()}"
                            )
                            bg.downloadTaskWithResumeData(resumeData)
                        } else {
                            bg.downloadTaskWithRequest(request)
                        }
                    } else {
                        sessionFg.dataTaskWithRequest(request)
                    }
                // S1b：分表键位——taskIdentifier 仅会话内唯一，凭据轨/净荷轨
                // 各自编号会撞键，按轨入对应分表（delegate 回调以 session 实参
                // 经 transfersFor 同径回查）。transfer.task 同锁赋值——Transfer
                // 可变字段统一 stateLock 守卫不变式（D-F6）。
                val table = if (transfer.isDownloadTask) transfersBg else transfersFg
                locked {
                    transfer.task = task
                    table[task.taskIdentifier] = transfer
                }
                cont.invokeOnCancellation { onCallerCancel(transfer, task) }
                task.resume()
            }
        } finally {
            // didComplete/cancel 路径已 close；此处兜底（含建 task 前抛错）
            progressChan.close()
        }
    }

    /**
     * 请求构造（S1b）：[credentialHeaders] 由调用点一次算定并兼作分轨谓词；
     * [forDaemon]=true 的净荷轨请求出站再经 `withoutSessionCredentials`
     * 机械摘帽一遍——「daemon 永不持会话凭据」由构造保证（分轨判定已保证
     * 注入表为空，此处防今后注入面回归的双保险）；剥离失败亦无凭据可留，
     * 原件兜底放行。
     */
    private fun buildRequest(
        url: String,
        resumeFrom: Long,
        credentialHeaders: Map<String, String>,
        forDaemon: Boolean,
    ): NSURLRequest {
        val nsUrl = NSURL.URLWithString(url)
            ?: throw IllegalArgumentException("malformed url: ${redactUrlForLog(url)}")
        val request = NSMutableURLRequest.requestWithURL(nsUrl)
        request.setValue(userAgent, forHTTPHeaderField = "User-Agent")
        if (resumeFrom > 0) request.setValue("bytes=$resumeFrom-", forHTTPHeaderField = "Range")
        credentialHeaders.forEach { (k, v) -> request.setValue(v, forHTTPHeaderField = k) }
        if (!forDaemon) return request
        return runCatching { request.withoutSessionCredentials() }
            .getOrElse { request }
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
        if (t.isDownloadTask && task is NSURLSessionDownloadTask) {
            // N1① 引擎主动停（pause/cancel/断网自动停经同径）——产出
            // resumeData 持久化，daemon 已下字节不丢（= android .part+Range
            // 等效件）；data 可 null（未起传/服务端无 ETag/Last-Modified
            // 不可续）→ 不产 .resume，下轮整下。取消本身仍触发
            // didCompleteWithError(Cancelled)——收口径不变
            task.cancelByProducingResumeData { data ->
                data?.let { persistResumeData(t.resumeFile, it) }
            }
        } else {
            task.cancel()
        }
    }

    // ── delegate 事件入口（串行 delegateQueue 上执行）──

    /** data task：响应门——分类→起跑 onStart 门控协程→交付 disposition */
    private fun onResponse(
        session: NSURLSession,
        task: NSURLSessionDataTask,
        response: NSURLResponse,
        handler: (Long) -> Unit,
    ) {
        val t = locked { transfersFor(session)[task.taskIdentifier] }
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
    private fun onData(session: NSURLSession, task: NSURLSessionDataTask, data: NSData) {
        // S4：查表 miss=孤儿 task（杀进程后回放入空表/旧 identifier 残留）
        // ——cancel 兜底不让 daemon 侧续传烧带宽（已完成 task cancel 为 no-op）
        val t = locked { transfersFor(session)[task.taskIdentifier] } ?: return cancelOrphan(task)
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
        session: NSURLSession,
        task: NSURLSessionDownloadTask,
        totalBytesWritten: Long,
    ) {
        val t = locked { transfersFor(session)[task.taskIdentifier] } ?: return cancelOrphan(task)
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
    private fun onFinishedToFile(session: NSURLSession, task: NSURLSessionDownloadTask, location: NSURL) {
        val t = locked { transfersFor(session)[task.taskIdentifier] } ?: return cancelOrphan(task)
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

    private fun onComplete(session: NSURLSession, task: NSURLSessionTask, error: NSError?) {
        val t = locked { transfersFor(session).remove(task.taskIdentifier) }
            ?: return cancelOrphan(task)
        // N1② downloadTask 失败/取消捕获：错误 userInfo 可携带
        // NSURLSessionDownloadTaskResumeData——持久化供 download() 下轮
        // downloadTaskWithResumeData 续传。外部 Cancelled（系统停任务）
        // 同样可带本键；我方取消的 cancelByProducingResumeData 回调径
        // 自产 data——双径幂等（同内容后写覆盖）
        if (t.isDownloadTask && error != null) {
            (error.userInfo[NSURLSessionDownloadTaskResumeData] as? NSData)
                ?.let { persistResumeData(t.resumeFile, it) }
        }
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

    /**
     * download task：续传事件——resumeData 续跑被接受后首个回调
     *（offset=已恢复偏移，expectedTotalBytes=资源全长）。偏移入
     * [Transfer.resumedOffset] 供 classify 在 206 Content-Range 缺失时兜底。
     * 到达序（D-F7）：didResume 通常先于首个 didWriteData；纵有反超，
     * 残余窗口亦自愈——resumeData 续传响应恒为 206 且恒带 Content-Range，
     * classify 以 Content-Range start 为准（resumedOffset 仅缺失兜底），
     * expectedTotal 在 Content-Length 就位时重算收口。
     */
    private fun onResumed(
        session: NSURLSession,
        task: NSURLSessionDownloadTask,
        offset: Long,
        expectedTotalBytes: Long,
    ) {
        val t = locked { transfersFor(session)[task.taskIdentifier] } ?: return cancelOrphan(task)
        locked {
            t.resumedOffset = offset
            if (expectedTotalBytes > 0) t.expectedTotal = expectedTotalBytes
        }
        iosNsLog(
            "DLTransport: resumeData 续传已起跑 offset=$offset " +
                "total=$expectedTotalBytes file=${t.partFile.getName()}",
        )
    }

    /**
     * S4 孤儿 task 收口：查表 miss（杀进程后回放入 `transfers` 空表、或旧
     * identifier 残留任务）——downloadTask 在 daemon 侧会继续烧带宽，统一
     * `cancel()` 兜底；dataTask/已完成 task cancel 为无害 no-op。
     */
    private fun cancelOrphan(task: NSURLSessionTask) {
        iosNsLog("DLTransport: 孤儿 task id=${task.taskIdentifier}（查表 miss）——cancel")
        task.cancel()
    }

    // ── N1 resumeData 持久化（downloadTask 路径 byte 级续传）──

    /**
     * resumeData → `.tmp/<safe>.resume` 原子写（`.wip`→atomicMove——半成品
     * 不充当有效续传凭据）。供两处捕获径共用：`cancelByProducingResumeData`
     * 回调（线程不定）与 `didCompleteWithError` userInfo。失败仅留痕
     * ——delegate/ObjC 回调内 Throwable 逸出=crash，按整下兜底。
     * S1b：落盘体加 [S1B_RESUME_MAGIC] 信封——净荷轨自证「本件产自零凭据
     * 请求」，消费侧无信封即死信（见 consumeResumeData）。
     */
    private fun persistResumeData(path: Path, data: NSData) {
        runCatching {
            val len = data.length.toInt()
            val bytes = data.bytes
            if (len <= 0 || bytes == null) {
                iosNsLog("DLTransport: resumeData 空件——不落盘（下轮整下）")
                return
            }
            val payload = wrapResumeDataEnvelope(bytes.reinterpret<ByteVar>().readBytes(len))
            path.parent?.let {
                if (!FileSystem.SYSTEM.exists(it)) FileSystem.SYSTEM.createDirectories(it)
            }
            // `.wip.resume` 后缀命中 reap 清扫面——写/移之间崩掉的残件
            // 按孤儿件超龄清；consume 只读 `.resume` 正名，wip 永不被误消费。
            // stateLock 串行化双径捕获（cancelByProducingResumeData 回调在
            // 非 delegateQueue 线程——并发写同名 wip 会撕裂内容）
            val wip = requireNotNull(path.parent) { "resumeFile 无父目录" } /
                (path.name.removeSuffix(".resume") + ".wip.resume")
            locked {
                FileSystem.SYSTEM.write(wip) { write(payload) }
                FileSystem.SYSTEM.atomicMove(wip, path)
            }
            iosNsLog("DLTransport: resumeData 持久化 ${payload.size}B → ${path.name}")
        }.onFailure {
            iosNsLog("DLTransport: resumeData 持久化失败（按整下兜底）：${it.message}")
        }
    }

    /**
     * `.resume` 读盘消费（消费即删——字节进 task 后由系统持有；续传失败
     * 下轮无件自然整下）。读盘失败/空件按无件处理。
     * S1b：信封门——只消费带 [S1B_RESUME_MAGIC] 前缀的件（本版净荷轨所产，
     * 内嵌原始请求保证零凭据）。旧版 `.resume` 无信封、且其内嵌请求可能
     * 曾注入会话凭据（凭据轨 URL 当时也走 daemon）：若之后凭据态翻空
     * （登出/cookie 过期），裸消费会把含凭据的旧请求重新喂给自动跟跳的
     * daemon——故无信封件按坏件死信删除，整下兜底；升级边界仅此一次性
     * 代价（在行续传退化为全量重下，方向安全）。
     */
    private fun consumeResumeData(path: Path): NSData? {
        if (!FileSystem.SYSTEM.exists(path)) return null
        val payload = runCatching {
            FileSystem.SYSTEM.read(path) { readByteArray() }
        }.onFailure {
            iosNsLog("DLTransport: .resume 读盘失败（按整下）：${it.message}")
        }.getOrNull()
        // 消费语义：读得出即清——陈旧件不二次复用；读不出也清（坏件死信）
        runCatching { FileSystem.SYSTEM.delete(path) }
        // S1b 信封门判定上提文件尾 internal 段（iosTest 钉面；死信留痕随判定内联）
        val blob = payload?.let { unwrapResumeDataEnvelope(it) } ?: return null
        return blob.usePinned { pinned ->
            NSData.dataWithBytes(bytes = pinned.addressOf(0), length = blob.size.toULong())
        }
    }

    /** 200 全量重写/陈旧凭据清理——缺件静默（classify 锁内可调，删档开销微） */
    private fun deleteResumeFile(path: Path) {
        if (FileSystem.SYSTEM.exists(path)) {
            runCatching { FileSystem.SYSTEM.delete(path) }
            iosNsLog("DLTransport: .resume 已清（${path.name}）")
        }
    }

    private fun NSError.toThrowable(): Throwable =
        if (code == NSURLErrorCancelled) {
            // 我方主动 Cancel 的归因先于本路径生效（abortError 优先），到达
            // 此处的 Cancelled 只剩外部/系统取消——先映射协程取消语义，
            // finish() 按 `!aborted` 再判定改映射 IOException（N2 归因）
            CancellationException("download task cancelled")
        } else if (isDiskFullError()) {
            // G5：daemon 写盘失败（downloadTask 体由 daemon 落 tmp、didFinish
            // 移件）——本地化文案不含 "ENOSPC"/"No space left"，显式注入
            // 归因串对齐引擎 `isStorageFull` 口径（→INSUFFICIENT_STORAGE
            // 而非通用 FAILED；InsufficientStorageException 引擎私有不可见）
            IOException("NSURLSession error $code ($domain): ENOSPC: $localizedDescription")
        } else {
            IOException("NSURLSession error $code ($domain): $localizedDescription")
        }

    // G5 磁盘满判定 `NSError.isDiskFullError` 上提文件尾 internal 段（iosTest 钉面，逐字同语义）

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
    private fun serverHostPort(url: String): Pair<String, Int>? =
        serverHostPortMatch(serverUrlProvider.currentHttpUrlString(), url)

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
        // D8：x-ms-auth 提取与 android `OkHttpDownloader.isAuthMarked` 同口径
        //（头名大小写不敏感，值 = required）——416/非 2xx 双分支同带，供引擎
        // `401 && authMarked → AUTH`（裸 401 → HTTP_401）
        val authMarked = resp.isAuthMarked()
        when {
            code == HTTP_RANGE_NOT_SATISFIABLE.toLong() -> {
                iosNsLog("DLTransport: 416 resumeFrom=${t.resumeFrom}（清档整下）")
                return DownloadHttpException(
                    HTTP_RANGE_NOT_SATISFIABLE,
                    "range not satisfiable",
                    authMarked,
                )
            }
            code < 200 || code > 299 -> {
                iosNsLog(
                    "DLTransport: HTTP $code resumeFrom=${t.resumeFrom}" +
                        if (authMarked) " x-ms-auth=required（会话失效标记）" else "",
                )
                return DownloadHttpException(
                    code.toInt(),
                    NSHTTPURLResponse.localizedStringForStatusCode(code),
                    authMarked,
                )
            }
        }
        val partial = code == HTTP_PARTIAL.toLong()
        if (partial && !t.usedResumeData) {
            // 续传校验：Content-Range 起始偏移必须 == resumeFrom，
            // 错位/缺失一律按不可信处理（RangeMismatch → 清档重下）。
            // G5：未发 Range（resumeFrom==0）却收 206 同样校验——该体若
            // 只是资源后缀段，当全量写即产出截断文件入库（N-d 同口径）
            val start = contentRangeStart(resp.valueForHTTPHeaderField("Content-Range"))
            if (start != t.resumeFrom) {
                iosNsLog(
                    "DLTransport: 206 Content-Range 错位 start=${start ?: -1} " +
                        "!= resumeFrom=${t.resumeFrom}（清档整下）",
                )
                return DownloadRangeMismatchException(start ?: -1L, t.resumeFrom)
            }
            // G5：校验后 start 必 == resumeFrom——>0 续写前缀；resumeFrom==0
            // 的 206（start==0 才过校验）体即全件，prefix 恒 0 全量写
            //（`OkHttpDownloader` `append = partial && resumeFrom > 0` 同口径）
            if (t.resumeFrom > 0) {
                iosNsLog("DLTransport: 206 续传命中 start=$start")
                t.prefix = t.resumeFrom
            } else {
                iosNsLog("DLTransport: 未发 Range 收 206 start=0——按全量写")
            }
        } else if (partial && t.usedResumeData) {
            // N1 resumeData 路径：staged tmp 即整件（daemon 已下前缀与新增
            // 字节并入同一落盘）——prefix 恒 0（atomicMove 语义）；206 的
            // Content-Length 仅余量，总长须加回续传偏移（Content-Range
            // start 为准，缺失退 didResumeAtOffset 的 fileOffset；
            // 仍无 → 不可信归因，下轮无 .resume 自然整下）
            val start = contentRangeStart(resp.valueForHTTPHeaderField("Content-Range"))
                ?: t.resumedOffset.takeIf { it > 0 }
            if (start == null) {
                return IOException("resumed 206 missing Content-Range offset")
            }
            t.resumedOffset = start
            iosNsLog("DLTransport: 206 resumeData 续传命中 offset=$start")
        } else {
            if (t.resumeFrom > 0) {
                iosNsLog("DLTransport: HTTP $code 全量重写（服务端未按 Range 回 206）")
            }
            // 200 全量重写——服务端未按 Range/resume 回 206，旧 .resume
            // 凭据失效（服务端整件供给能力已证），清档防陈旧件复活；
            // resumedOffset 同步归零，否则 expectedTotal 虚高
            if (t.isDownloadTask) {
                deleteResumeFile(t.resumeFile)
                t.resumedOffset = 0
            }
        }
        val contentLength = resp.expectedContentLength.takeIf { it >= 0 }
        // G5：remainingBytes = 本次响应 Content-Length 原值——206 续传为
        // 余量、200 为全长（D4，`OkHttpDownloader` `onStart` 第二参同口径）；
        // 缺失（chunked）为 null——引擎存储门回落 DB totalBytes 旧语义
        t.remainingBytes = contentLength
        // contentLength 缺失（chunked）不覆写——resume task 的
        // didResumeAtOffset 可能已先置 expectedTotal（resource 全长）
        if (contentLength != null) {
            t.expectedTotal = contentLength + t.prefix + t.resumedOffset
        }
        t.contentType = resp.valueForHTTPHeaderField("Content-Type") ?: resp.MIMEType
        t.contentDisposition = resp.valueForHTTPHeaderField("Content-Disposition")
        t.finalUrl = resp.URL?.absoluteString ?: t.requestUrl
        return null
    }

    // D8 会话失效标记 `NSHTTPURLResponse.isAuthMarked` 在文件尾 internal 段
    //（iosTest 钉面——薄委托 common `isSessionAuthMarked`，逐字同语义）

    // ── 单次传输态（可变字段全在 stateLock 内读写）──

    private inner class Transfer(
        val partFile: PlatformFile,
        val requestUrl: String,
        val resumeFrom: Long,
        val isDownloadTask: Boolean,
        val onStart: suspend (Long?, Long?) -> Unit,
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
        val resumeFile: Path = resumePathFor(partFile)   // N1 resumeData 暂存点
        var usedResumeData = false      // 本 task 由 downloadTaskWithResumeData 起跑
        var resumedOffset = 0L          // resumeData 已恢复偏移（didResumeAtOffset/Content-Range）
        var sink: BufferedSink? = null
        var prefix = 0L
        var written = 0L
        var expectedTotal: Long? = null
        var remainingBytes: Long? = null   // G5：本次响应 Content-Length（D4 余量口径）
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
                        // G5：D4 二参口径（对齐 `OkHttpDownloader`
                        // `onStart(total, contentLength)`）——206 续传总长
                        // 含盘上 prefix/resumedOffset，余量仅本次 Content-Length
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
            // N1 成功收口即清 .resume——续传凭据已完成使命（陈旧件防复活）
            runCatching { FileSystem.SYSTEM.delete(resumeFile) }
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

        override fun URLSession(
            session: NSURLSession,
            downloadTask: NSURLSessionDownloadTask,
            didResumeAtOffset: Long,
            expectedTotalBytes: Long,
        ) {
            onResumed(session, downloadTask, didResumeAtOffset, expectedTotalBytes)
        }

        /**
         * S1：跨域重定向凭据门（ObjC selector
         * `URLSession:task:willPerformHTTPRedirection:newRequest:completionHandler:`）。
         * 默认实现会把原请求头原样带到重定向目标——服务端 `/stream`、
         * `/audio-proxy/t/<token>` 302 到外部 CDN 时 Cookie/x-download-token
         * 即泄漏给第三方域。判据是 [sameOrigin] scheme+host+port 三元组
         *（S1 加强：原仅 host——同 host 异 scheme 的 https→http 降级与
         * 显式异 port 同属凭据不可携域）；同源重定向原样放行（服务端内部
         * 跳转保会话）。
         * 源侧取证：`willPerformHTTPRedirection.URL`（302 应答所属请求
         * URL，逐跳口径比 `originalRequest` 更准——多跳链上按当前跳源
         * 判定）优先，`task.originalRequest` 次之，`transfers` 表
         * requestUrl 兜底；皆不可知按跨域处理（安全优先）。摘除失败时
         * `completionHandler(null)` 取消跟随——302 原文返回由 [classify]
         * 归 HTTP 3xx 失败，不 crash 不泄漏。
         * S1b：本门只在 [sessionFg]（前台会话）上真实触发——background
         * 会话恒自动跟跳不回调；净荷轨请求构造期即零凭据（`buildRequest`
         * 出站摘帽），即使本门在 daemon 上缺席亦无凭据可泄。
         */
        override fun URLSession(
            session: NSURLSession,
            task: NSURLSessionTask,
            willPerformHTTPRedirection: NSHTTPURLResponse,
            newRequest: NSURLRequest,
            completionHandler: (NSURLRequest?) -> Unit,
        ) {
            val sourceUrl = willPerformHTTPRedirection.URL
                ?: task.originalRequest?.URL
                ?: locked { transfersFor(session)[task.taskIdentifier] }
                    ?.let { NSURL.URLWithString(it.requestUrl) }
            val targetUrl = newRequest.URL
            if (sameOrigin(sourceUrl, targetUrl)) {
                completionHandler(newRequest)
                return
            }
            val sanitized = runCatching { newRequest.withoutSessionCredentials() }
                .onFailure {
                    // delegate 回调内 Throwable 逸出 ObjC 边界=crash——改为取消跟随
                    iosNsLog("DLTransport: 重定向凭据摘除失败（取消跟随）：${it.message}")
                }
                .getOrNull()
            // 仅记 host+scheme，不落任何凭据值/路径
            iosNsLog(
                "DLTransport: 跨源重定向 " +
                    "${sourceUrl?.scheme ?: "?"}://${sourceUrl?.host ?: "?"} -> " +
                    "${targetUrl?.scheme ?: "?"}://${targetUrl?.host ?: "?"} " +
                    "——${if (sanitized != null) "摘会话凭据头后放行" else "取消跟随"}",
            )
            completionHandler(sanitized)
        }

        override fun URLSession(
            session: NSURLSession,
            task: NSURLSessionTask,
            didCompleteWithError: NSError?,
        ) {
            onComplete(session, task, didCompleteWithError)
        }

        override fun URLSessionDidFinishEventsForBackgroundURLSession(session: NSURLSession) {
            val handler = locked {
                val h = backgroundEventsHandler
                backgroundEventsHandler = null          // 一次性交付
                // S3：迟到登记竞序记位带时间戳——登记处界窗防运行期污染
                if (h == null) backgroundEventsFinishedAtMs = epochMillisNow()
                h
            }
            iosNsLog("BGSession: DidFinishEvents 回放收尾（handler=${if (handler != null) "交付" else "未登记"}）")
            // S2：completionHandler 须主线程调（Apple 明文——本回调跑在
            // delegateQueue 后台线程）——dispatch_async 主队列交付
            handler?.let { h ->
                dispatch_async(dispatch_get_main_queue()) { h() }
            }
        }
    }

    private companion object {
        // 判定面常量（HTTP_PARTIAL/HTTP_RANGE_NOT_SATISFIABLE/POSIX_ENOSPC/
        // S1B_RESUME_MAGIC）随判定函数上提文件尾 internal 段——文件私有
        // 顶层，裸名引用不变（AUTH_*/CONTENT_RANGE_RE 已收敛 common
        // `SessionAuthMarker`/`DownloadTransport`，同包/internal 裸名直用）

        /**
         * S3「DidFinish 先于登记」竞序界窗：合法 wake→登记亚秒级；
         * 运行期（非 wake）DidFinish 置位超龄视为污染——登记处不就地交付
         */
        const val BG_EVENTS_RACE_WINDOW_MS = 60_000L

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
         * P5a 后台会话启用后同样适用）。
         */
        fun stagedPathFor(partFile: PlatformFile): Path {
            val parent = requireNotNull(partFile.getParentFile()) {
                "partFile 无父目录: ${partFile.getAbsolutePath()}"
            }
            return parent.path / stagedSiblingFileName(partFile.getName())
        }

        /**
         * N1 resumeData 暂存点名：`<part 名去 .part>.resume`——与
         * `DownloadLayout.resumePartFile(trackId)` 同规范同目录
         *（`<safe>=<part 名去 .part>=safeName`）。`.resume` 已在
         * `reapOrphanParts` 清扫面内（孤儿超龄清），非终态行同名件受
         * `protectedNames` 保护；行删除经 `deleteArtifacts` 同清。
         */
        fun resumePathFor(partFile: PlatformFile): Path {
            val parent = requireNotNull(partFile.getParentFile()) {
                "partFile 无父目录: ${partFile.getAbsolutePath()}"
            }
            return parent.path / resumeSiblingFileName(partFile.getName())
        }
    }
}

// ── 纯判定面（internal——iosTest 直测钉面，判定面微切口第一刀）──
// 以下符号自本类 `private` 成员/companion **逐字提取**：唯一差异为可见性
// （private→internal/文件顶层 private）与 `serverUrlProvider` 读口入参化
//（serverHostPortMatch 的 base 参数）；判定逻辑、分支序、留痕一字未改。
// iosTest 为 iosMain friend 模块，internal 可直接钉测。

private const val HTTP_PARTIAL = 206
private const val HTTP_RANGE_NOT_SATISFIABLE = 416

/** G5：`NSPOSIXErrorDomain` 底层 errno——`ENOSPC`=28（Darwin 全平台同值） */
private const val POSIX_ENOSPC = 28L

// D8 §6.6 会话失效判定头收敛 common `SessionAuthMarker`
//（SESSION_AUTH_HEADER/isSessionAuthMarked——调用点经文件尾
// `isAuthMarked` 薄委托接入，与 SessionExpiryInterceptor/OkHttpDownloader/
// MeowSyncTransport 同单源）

// Content-Range 起始偏移正则收敛 common `DownloadTransport.kt` 顶层
// internal CONTENT_RANGE_RE（同包裸名直用，`contentRangeStart` 语义不变）

/**
 * S1b：`.resume` 信封魔数——净荷轨 resumeData 落盘体前缀。消费侧凭
 * 此前缀自证「产自零凭据请求」；旧版无信封件按死信整下（防凭据态
 * 翻空后把含凭据的内嵌旧请求喂回自动跟跳的 daemon）。
 */
private val S1B_RESUME_MAGIC = "S1b\u0001".encodeToByteArray()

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

/** S1b `.resume` 落盘信封编码：魔数前缀 + resumeData 裸载荷。 */
internal fun wrapResumeDataEnvelope(payload: ByteArray): ByteArray = S1B_RESUME_MAGIC + payload

/**
 * S1b `.resume` 信封门解码：只收带 [S1B_RESUME_MAGIC] 前缀的件（本版净荷轨
 * 所产，内嵌原始请求保证零凭据）。载荷不超魔数长（空壳）或无信封（旧版
 * 凭据态残留——内嵌请求可能曾注入会话凭据，凭据态翻空后裸消费会喂回
 * 自动跟跳的 daemon）一律 → null 死信，调用点按无件整下兜底。
 */
internal fun unwrapResumeDataEnvelope(payload: ByteArray): ByteArray? {
    if (payload.size <= S1B_RESUME_MAGIC.size) return null
    if (!payload.copyOfRange(0, S1B_RESUME_MAGIC.size).contentEquals(S1B_RESUME_MAGIC)) {
        // S1b：无信封=旧版凭据态残留——不喂 daemon，死信清除
        iosNsLog("DLTransport: .resume 无 S1b 信封（旧版凭据态残留）——死信清除整下")
        return null
    }
    return payload.copyOfRange(S1B_RESUME_MAGIC.size, payload.size)
}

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
 * base 由调用点实拍入参（`serverUrlProvider.currentHttpUrlString()`）——
 * 应答到手时 base 或已切换，重读会把旧应答记到新 host 名下=TOCTOU。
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
 * download task 暂存点名件：`<part 名去 .part>.staged.part`——`.part`
 * 后缀命中 `reapOrphanParts` 清扫口径；目录归 `stagedPathFor` 拼合。
 */
internal fun stagedSiblingFileName(partFileName: String): String =
    partFileName.removeSuffix(".part") + ".staged.part"

/**
 * N1 resumeData 暂存点名件：`<part 名去 .part>.resume`——与
 * `DownloadLayout.resumePartFile(trackId)` 同规范；目录归 `resumePathFor` 拼合。
 */
internal fun resumeSiblingFileName(partFileName: String): String =
    partFileName.removeSuffix(".part") + ".resume"
