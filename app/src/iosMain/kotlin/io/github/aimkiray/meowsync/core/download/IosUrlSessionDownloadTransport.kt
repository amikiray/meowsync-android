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
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import okio.FileSystem
import okio.IOException
import okio.Path.Companion.toPath
import platform.Foundation.NSData
import platform.Foundation.NSError
import platform.Foundation.NSHTTPURLResponse
import platform.Foundation.NSLock
import platform.Foundation.NSURL
import platform.Foundation.NSURLRequest
import platform.Foundation.NSURLResponse
import platform.Foundation.NSURLSession
import platform.Foundation.NSURLSessionDataDelegateProtocol
import platform.Foundation.NSURLSessionDataTask
import platform.Foundation.NSURLSessionDownloadDelegateProtocol
import platform.Foundation.NSURLSessionDownloadTask
import platform.Foundation.NSURLSessionDownloadTaskResumeData
import platform.Foundation.NSURLSessionResponseCancel
import platform.Foundation.NSURLSessionTask
import platform.Foundation.NSURLErrorCancelled
import platform.darwin.NSObject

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
 * `IosDownloadTransfer` 分表喂回挂起协程（S1b：taskIdentifier 仅会话内唯一，两会话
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
 * - 旧代 task 事件回放撞键（T-GEN）：`taskIdentifier` 仅在会话单代内
 *   唯一——重建同 identifier 会话后 daemon 回放旧代 task 积存事件，
 *   可与本代新建 task 同号（同表同轨同型），键命中≠本体相符；六条
 *   task 级数据回调（didReceiveResponse/didReceiveData/didWriteData/
 *   didFinishToFile/didResume/didCompleteWithError）经
 *   [lookupTransferForTask]/[claimTransferForCompletion] 做
 *   `sameTaskIdentity` 本体对拍（`isEqual` 同底层 ObjC 对象；跨代必
 *   异实例），不符即孤儿收口——旧代字节不进新 `.part`、旧代完成不摘
 *   新登记不收新任务尾。`willPerformHTTPRedirection` 例外：该门仅在
 *   [sessionFg] 真触发（bg 会话恒自动跟跳不回调），而 fg task 随进程
 *   同亡、daemon 不代管亦不回放其事件——无跨代撞键暴露面，同代内
 *   `taskIdentifier` 唯一，凭据门查表止步轨型判据即足（就地记档见
 *   `stripRedirectSessionCredentials` 回查点注释）。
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
     * 协作者 `IosBackgroundSessionEvents`（`IosUrlSessionDownloadEvents.kt`）
     * 持同一 stateLock 实例，登记/记位/交付口径逐字提取不变。
     */
    private val backgroundEvents = IosBackgroundSessionEvents(stateLock, sessionIdentifier)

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
                return executeOnce(url, partFile, resumeFrom, resumeGate, onStart, onProgress)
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
     * 挂起至 `IosDownloadTransfer` finalize。
     * `coroutineScope` 包住挂起段：onStart 门控协程与 progress 消费协程作
     * 为子协程，取消/失败全链传播，`download()` 返回前排干 progress。
     */
    private suspend fun executeOnce(
        url: String,
        partFile: PlatformFile,
        resumeFrom: Long,
        resumeGate: DownloadResumeGate?,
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
                val request = buildDownloadRequest(
                    url, resumeFrom, credentialHeaders, viaBackground, userAgent,
                )
                val transfer = IosDownloadTransfer(
                    partFile = partFile,
                    requestUrl = url,
                    resumeFrom = resumeFrom,
                    isDownloadTask = viaBackground,
                    onStart = onStart,
                    scope = scope,
                    progressChan = progressChan,
                    cont = cont,
                    stateLock = stateLock,
                    noteServerContact = transportReachability::noteServerContact,
                    resumeGate = resumeGate,
                )
                val task: NSURLSessionTask =
                    if (transfer.isDownloadTask) {
                        // N1 消费点：.part 恒 0 且有 .resume → resumeData
                        // 续传（daemon 已下字节不丢）；resumeFrom>0 走既有
                        // Range-append 路径（老 .part 兼容面保留）。
                        // S1b：.resume 工件由净荷轨自产自销——内嵌原始请求
                        // 零凭据，跟跳无泄；凭据轨 URL 恒不产/不消费 .resume
                        // N8：消费经血缘门——mtime/内嵌戳早于行代际戳
                        //（.epoch）的死信件清除走整下，不喂 daemon
                        val bg = requireNotNull(sessionBg) {
                            "净荷轨缺 sessionBg（viaBackground 判定不一致）"
                        }
                        val resumeData =
                            if (resumeFrom == 0L) {
                                consumeResumeData(
                                    transfer.resumeFile,
                                    transfer.resumeGate?.consumeBarrier ?: 0L,
                                )
                            } else {
                                null
                            }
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
                // 经 transfersFor 同径回查）。transfer.task 同锁赋值——IosDownloadTransfer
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
        if (t.isDownloadTask && task is NSURLSessionDownloadTask) {
            // N1① 引擎主动停（pause/cancel/断网自动停经同径）——产出
            // resumeData 持久化，daemon 已下字节不丢（= android .part+Range
            // 等效件）；data 可 null（未起传/服务端无 ETag/Last-Modified
            // 不可续）→ 不产 .resume，下轮整下。取消本身仍触发
            // didCompleteWithError(Cancelled)——收口径不变
            task.cancelByProducingResumeData { data ->
                // N8 行代际门：回调异步晚于行删除（deleteLocked→deleteFor
                // 已把 .epoch 连戳同清，新代际或已重立戳）——本 attempt
                // 属旧代际 → resumeData 不落盘（陈旧凭据防复活进新行）。
                data?.let {
                    if (t.shouldDropResumeData()) {
                        iosNsLog(
                            "DLTransport: 行代际已推进过本 claim（行已删重建）" +
                                "——resumeData 不落盘（陈旧 .resume 防复活）",
                        )
                    } else {
                        persistResumeData(
                            t.resumeFile, it, stateLock,
                            t.resumeGate?.claimStamp ?: 0L,
                        )
                    }
                }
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
        // T-ROUTE+T-GEN 不变式：miss/异轨命中/同号异代本体不符——不喂不摘，
        // 仅拒本响应（判据明细见 lookupTransferForTask；被保护的 transfer
        // 属异轨/新代，自有事件链仍收口）
        val t = lookupTransferForTask(session, task, expectDownloadTask = false)
        if (t == null) {
            handler(NSURLSessionResponseCancel)
            return
        }
        var sawHttp = false
        val abort = locked {
            t.responseHandler = handler
            classifyDownloadResponse(t, response).also { sawHttp = t.sawHttpResponse }
        }
        if (sawHttp) transportReachability.noteServerContact(t.requestUrl)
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
        // T-ROUTE+T-GEN：异轨命中/同号异代本体不符——孤儿收口
        //（防旧代 didWriteData 进度误记新代同号 transfer 账面）
        val t = lookupTransferForTask(session, task, expectDownloadTask = true)
            ?: return cancelOrphan(task)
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
        // T-ROUTE+T-GEN 同一误摘归位径（claim 口内摘→判→归位原子完成）：
        // 异轨撞键/同号异代本体不符——在册登记保留收口自有事件链，
        // 外来/旧代 task 按孤儿取消（防旧代完成误摘新登记把新任务收尾）
        val t = claimTransferForCompletion(session, task)
            ?: return cancelOrphan(task)
        // N1② downloadTask 失败/取消捕获：错误 userInfo 可携带
        // NSURLSessionDownloadTaskResumeData——持久化供 download() 下轮
        // downloadTaskWithResumeData 续传。外部 Cancelled（系统停任务）
        // 同样可带本键；我方取消的 cancelByProducingResumeData 回调径
        // 自产 data——双径幂等（同内容后写覆盖）
        if (t.isDownloadTask && error != null) {
            // N8：同门抑制——行已删重建的旧代际残件不落盘（与
            // cancelByProducingResumeData 回调径同口径；双径幂等不变）
            (error.userInfo[NSURLSessionDownloadTaskResumeData] as? NSData)
                ?.let {
                    if (t.shouldDropResumeData()) {
                        iosNsLog(
                            "DLTransport: 行代际已推进过本 claim（行已删重建）" +
                                "——error.userInfo resumeData 不落盘",
                        )
                    } else {
                        persistResumeData(
                            t.resumeFile, it, stateLock,
                            t.resumeGate?.claimStamp ?: 0L,
                        )
                    }
                }
        }
        // S1 失败记账：非取消的传输层错误（无 HTTP 应答到手的 IO 失败面）
        // → noteFailure；取消（我方 abort/外部 cancelled）非失联证据豁免
        //（`ServerContactInterceptor` 的 `!isCanceled` 同口径）。
        // code 单锚足够：didCompleteWithError 顶层 NSError 由 NSURLSession
        // 直产、恒属 NSURLErrorDomain；`NetworkPlatform.ios` 双锚
        //（domain+code）针对 ktor `DarwinHttpRequestException.origin`
        // 包装链上域未筛的 NSError——两径语境不同，判据不冲突。
        if (error != null && error.code != NSURLErrorCancelled) {
            transportReachability.noteServerFailure(t.requestUrl)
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
     * [IosDownloadTransfer.resumedOffset] 供 classify 在 206 Content-Range 缺失时兜底。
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
        // T-ROUTE+T-GEN：异轨命中/同号异代本体不符——孤儿收口
        //（防旧代 didResume 偏移戳污染新代同号 transfer 的续传口径）
        val t = lookupTransferForTask(session, task, expectDownloadTask = true)
            ?: return cancelOrphan(task)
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
