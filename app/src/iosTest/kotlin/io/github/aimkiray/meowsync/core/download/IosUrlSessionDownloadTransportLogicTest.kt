@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package io.github.aimkiray.meowsync.core.download

import io.github.aimkiray.meowsync.core.network.CookieStore
import io.github.aimkiray.meowsync.core.network.ServerUrlProvider
import io.github.aimkiray.meowsync.core.network.SessionCookies
import kotlin.coroutines.resume
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertIs
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.suspendCancellableCoroutine
import okio.FileSystem
import okio.IOException
import platform.Foundation.NSLock
import platform.Foundation.NSMutableURLRequest
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSError
import platform.Foundation.NSHTTPURLResponse
import platform.Foundation.NSPOSIXErrorDomain
import platform.Foundation.NSURL
import platform.Foundation.NSURLRequest
import platform.Foundation.NSURLSession
import platform.Foundation.NSURLSessionConfiguration
import platform.Foundation.NSURLSessionResponseCancel
import platform.Foundation.NSURLSessionTask
import platform.Foundation.NSUnderlyingErrorKey
import platform.Foundation.NSURLErrorCannotCreateFile
import platform.Foundation.NSURLErrorCannotMoveFile
import platform.Foundation.NSURLErrorCannotWriteToFile
import platform.Foundation.NSURLErrorDomain
import platform.Foundation.NSURLErrorTimedOut

/** Local response classification and URLSession task ownership tests; no live transfers. */
class IosUrlSessionDownloadTransportLogicTest {

    @Test
    fun `206 requires a matching validator and the complete tail for either task type`() {
        for (background in listOf(false, true)) {
            val transfer = newTransfer(null, background, resumeFrom = 100, validator = ResumeValidator("\"v1\"", 150))
            fun response(range: String, size: String, etag: String = "\"v1\"") =
                NSHTTPURLResponse(
                    checkNotNull(NSURL.URLWithString(transfer.requestUrl)), 206,
                    "HTTP/1.1", mapOf<Any?, Any>(
                        "Content-Range" to range, "Content-Length" to size, "ETag" to etag,
                    ),
                )
            assertIs<DownloadRangeMismatchException>(classifyDownloadResponse(transfer, response("bytes 100-149/200", "50")))
            assertIs<DownloadRangeMismatchException>(classifyDownloadResponse(transfer, response("bytes 99-149/150", "51")))
            assertIs<DownloadRangeMismatchException>(classifyDownloadResponse(transfer, response("bytes 100-149/150", "49")))
            assertIs<DownloadRangeMismatchException>(classifyDownloadResponse(transfer, response("bytes 100-149/150", "50", "\"v2\"")))
            assertNull(classifyDownloadResponse(transfer, response("bytes 100-149/150", "50")))
            assertEquals(150L, transfer.expectedTotal)
            assertEquals(50L, transfer.remainingBytes)
        }
    }

    // ── download() 清档重试门矩阵 ──

    @Test
    fun `retry门 - 416 带残件放行一次`() {
        assertTrue(shouldRetryRangeNotSatisfiable(416, resumeFrom = 100, rangeRetried = false))
    }

    @Test
    fun `retry门 - 416 无残件或预算耗尽不放行`() {
        // resumeFrom==0：无残件可清——416 于全新请求为终败，重发无意义
        assertFalse(shouldRetryRangeNotSatisfiable(416, resumeFrom = 0, rangeRetried = false))
        // 一次性预算已耗——第二响即抛
        assertFalse(shouldRetryRangeNotSatisfiable(416, resumeFrom = 100, rangeRetried = true))
    }

    @Test
    fun `retry门 - 非416错误码不放行`() {
        assertFalse(shouldRetryRangeNotSatisfiable(404, resumeFrom = 100, rangeRetried = false))
        assertFalse(shouldRetryRangeNotSatisfiable(503, resumeFrom = 100, rangeRetried = false))
    }

    // ── NSError.isDiskFullError ──

    @Test
    fun `diskFull - file-op 错误码直判`() {
        assertTrue(NSError(NSURLErrorDomain, NSURLErrorCannotCreateFile, null).isDiskFullError())
        assertTrue(NSError(NSURLErrorDomain, NSURLErrorCannotWriteToFile, null).isDiskFullError())
        assertTrue(NSError(NSURLErrorDomain, NSURLErrorCannotMoveFile, null).isDiskFullError())
    }

    @Test
    fun `diskFull - underlying 链任一级 POSIX ENOSPC 判满`() {
        val posixEnospc = NSError(NSPOSIXErrorDomain, 28, null)   // ENOSPC=28 钉值
        // 二级链：NSURLError(非file-op码) → POSIX ENOSPC
        val chained = NSError(
            NSURLErrorDomain,
            NSURLErrorTimedOut,
            mapOf<Any?, Any>(NSUnderlyingErrorKey to posixEnospc),
        )
        assertTrue(chained.isDiskFullError())
        // 三级链：NSURLError → 自定义域 → POSIX ENOSPC（链上任一级）
        val mid = NSError(
            "com.example.mid",
            1,
            mapOf<Any?, Any>(NSUnderlyingErrorKey to posixEnospc),
        )
        val deep = NSError(
            NSURLErrorDomain,
            NSURLErrorTimedOut,
            mapOf<Any?, Any>(NSUnderlyingErrorKey to mid),
        )
        assertTrue(deep.isDiskFullError())
    }

    @Test
    fun `diskFull - 非file-op码与非ENOSPC链不判满`() {
        assertFalse(NSError(NSURLErrorDomain, NSURLErrorTimedOut, null).isDiskFullError())
        assertFalse(NSError(NSPOSIXErrorDomain, 5, null).isDiskFullError())   // EIO≠ENOSPC
        // 域约束钉死：code=28 但 domain 非 NSPOSIXErrorDomain → 不判满
        //（`POSIX_ENOSPC && NSPOSIXErrorDomain` 合取缺一不可）
        assertFalse(NSError(NSURLErrorDomain, 28, null).isDiskFullError())
        val nonEnospcChain = NSError(
            NSURLErrorDomain,
            NSURLErrorTimedOut,
            mapOf<Any?, Any>(NSUnderlyingErrorKey to NSError(NSPOSIXErrorDomain, 13, null)),
        )
        assertFalse(nonEnospcChain.isDiskFullError())                        // EACCES 链
    }

    // ── NSHTTPURLResponse.isAuthMarked ──

    /** `initWithURL:statusCode:HTTPVersion:headerFields:` 全位置参（K/N 形参名 uRL） */
    private fun httpResponse(statusCode: Long, headers: Map<Any?, Any>?): NSHTTPURLResponse =
        NSHTTPURLResponse(
            checkNotNull(NSURL.URLWithString("http://srv.local/x")),
            statusCode,
            "HTTP/1.1",
            headers,
        )

    @Test
    fun `authMarked - x-ms-auth required 命中且大小写不敏感`() {
        assertTrue(httpResponse(401, mapOf<Any?, Any>("x-ms-auth" to "required")).isAuthMarked())
        assertTrue(httpResponse(401, mapOf<Any?, Any>("x-ms-auth" to "REQUIRED")).isAuthMarked())
        assertTrue(httpResponse(401, mapOf<Any?, Any>("X-MS-AUTH" to "required")).isAuthMarked())
        // 头判独立于状态码——401 组合门归 classify/引擎侧（SPEC §6.6 口径分层）
        assertTrue(httpResponse(200, mapOf<Any?, Any>("x-ms-auth" to "required")).isAuthMarked())
    }

    @Test
    fun `authMarked - 裸401与其他值不命中`() {
        assertFalse(httpResponse(401, null).isAuthMarked())
        assertFalse(httpResponse(401, mapOf<Any?, Any>("x-ms-auth" to "yes")).isAuthMarked())
        assertFalse(httpResponse(401, mapOf<Any?, Any>("x-ms-auth" to "")).isAuthMarked())
    }

    // ── serverHostPortMatch（可达性记账门）──

    @Test
    fun `hostPort - 同 host port 命中返回对与生效端口口径`() {
        assertEquals(
            "srv.local" to 8080,
            serverHostPortMatch("http://srv.local:8080/", "http://srv.local:8080/stream"),
        )
        // ktor Url.port 为生效端口——未显式指定按协议默认（http=80）
        assertEquals(
            "srv.local" to 80,
            serverHostPortMatch("http://srv.local/", "http://srv.local/x"),
        )
    }

    @Test
    fun `hostPort - 异 host 或异 port 不命中`() {
        assertNull(serverHostPortMatch("http://srv.local:8080/", "http://other.local:8080/stream"))
        assertNull(serverHostPortMatch("http://srv.local:8080/", "http://srv.local:9999/stream"))
    }

    @Test
    fun `hostPort - ping 精确豁免与近形路径不豁免`() {
        assertNull(serverHostPortMatch("http://srv.local:8080/", "http://srv.local:8080/ping"))
        assertEquals(
            "srv.local" to 8080,
            serverHostPortMatch("http://srv.local:8080/", "http://srv.local:8080/api/ping"),
        )
        assertEquals(
            "srv.local" to 8080,
            serverHostPortMatch("http://srv.local:8080/", "http://srv.local:8080/pingx"),
        )
    }

    @Test
    fun `hostPort - base缺位或非法与req非法判 null`() {
        assertNull(serverHostPortMatch(null, "http://srv.local:8080/x"))
        assertNull(serverHostPortMatch(":::not a url", "http://srv.local:8080/x"))
        assertNull(serverHostPortMatch("http://srv.local:8080/", ":::not a url"))
    }

    @Test
    fun `staged path stays a sibling and remains eligible for part cleanup`() {
        assertEquals("song.staged.part", stagedSiblingFileName("song.part"))
        assertEquals("song.cover.staged.part", stagedSiblingFileName("song.cover.part"))
    }

    // ── S1b 分轨路由 transfersFor（session 判等值语义——异实例/异包装不误杀）──
    //
    // 烟测事故钉面：delegate 回调回灌的 `session` 与 transport 持有的
    // `sessionBg` 字段可为不同 ObjC 实例/不同 Kotlin 包装——`===` 判等
    // 把净荷轨回调误路由 transfersFg → 查表 miss 被孤儿收割（建后
    // ~60-100ms 即 cancelTaskWithIdentifier）。`configuration.identifier`
    // 值语义判等钉死：同 identifier 的**异实例**会话必须同表路由。

    private fun newTransport(bgId: String?): IosUrlSessionDownloadTransport =
        IosUrlSessionDownloadTransport(
            serverUrlProvider = object : ServerUrlProvider {
                override fun currentHttpUrlString(): String? = null
            },
            sessionCookies = SessionCookies(
                store = object : CookieStore {
                    override fun load(): String? = null
                    override fun save(serialized: String?) {}
                },
                nowMs = { 0L },
            ),
            downloadToken = { null },
            userAgent = "test-agent",
            backgroundSessionIdentifier = bgId,
        )

    private fun newBgSession(id: String): NSURLSession =
        NSURLSession.sessionWithConfiguration(
            NSURLSessionConfiguration.backgroundSessionConfigurationWithIdentifier(id),
        )

    private fun newFgSession(): NSURLSession =
        NSURLSession.sessionWithConfiguration(
            NSURLSessionConfiguration.defaultSessionConfiguration(),
        )

    @Test
    fun `分轨路由 - 同 identifier 异实例会话归同一净荷轨表`() {
        // 事故复现核心：bgA/bgB 是两个不同 ObjC 会话对象（包装引用必异），
        // identifier 值相同——旧 `===` 判等下二者均 ≠ sessionBg 会误落
        // 凭据轨表（本断言即失配复现）；值语义下须同归净荷轨表
        val transport = newTransport("test.bg.route.a")
        val bgA = newBgSession("test.bg.route.a")
        val bgB = newBgSession("test.bg.route.a")
        val fg = newFgSession()
        try {
            assertFalse(bgA === bgB)                                // 前置：确非同一引用
            val bgTable = transport.transfersFor(bgA)
            assertTrue(transport.transfersFor(bgB) === bgTable)     // 异实例同 id → 同表
            assertTrue(transport.transfersFor(fg) !== bgTable)      // 前台会话 → 凭据轨异表
        } finally {
            bgA.invalidateAndCancel()
            bgB.invalidateAndCancel()
            fg.invalidateAndCancel()
            // transport 自建双轨会话绑真 delegate——同 T-GEN 钉测卫生口径，
            // invalidate 回收防 daemon 侧绑定跨测试残留
            transport.sessionBg?.invalidateAndCancel()
            transport.sessionFg.invalidateAndCancel()
        }
    }

    @Test
    fun `分轨路由 - 自有 sessionBg 与异实例同 id 会话同表且与 sessionFg 异表`() {
        // transport init 所建真 sessionBg（delegate 回调侧交付对象的等价
        // 形态）——与同 id 异实例会话同表、与自有凭据轨会话异表
        val transport = newTransport("test.bg.route.b")
        val bgClone = newBgSession("test.bg.route.b")
        try {
            val bgTable = transport.transfersFor(checkNotNull(transport.sessionBg))
            assertTrue(transport.transfersFor(bgClone) === bgTable)
            assertTrue(transport.transfersFor(transport.sessionFg) !== bgTable)
        } finally {
            bgClone.invalidateAndCancel()
            transport.sessionBg?.invalidateAndCancel()
            transport.sessionFg.invalidateAndCancel()
        }
    }

    @Test
    fun `分轨路由 - 异 identifier 与无净荷轨部署不命中净荷表`() {
        // 异 identifier 后台会话=外来会话——凭据轨表兜底（其 task 查表
        // miss → 孤儿收割语义不变）；无净荷轨（identifier=null）部署下
        // bg 配置会话判等防 null==null 误命中——恒凭据轨表
        val transport = newTransport("test.bg.route.c")
        val foreign = newBgSession("test.bg.route.other")
        val fg = newFgSession()
        val noBg = newTransport(null)
        try {
            assertTrue(transport.transfersFor(foreign) === transport.transfersFor(fg))
            assertTrue(noBg.transfersFor(foreign) === noBg.transfersFor(fg))
        } finally {
            foreign.invalidateAndCancel()
            fg.invalidateAndCancel()
            // transport 自建双轨会话绑真 delegate——同 T-GEN 钉测卫生口径回收
            transport.sessionBg?.invalidateAndCancel()
            transport.sessionFg.invalidateAndCancel()
            noBg.sessionFg.invalidateAndCancel()
        }
    }

    // ── T-GEN 同轨跨代撞键（task 本体对拍——daemon 回放不误并不误摘新 transfer）──
    //
    // 遗留缺口钉面：taskIdentifier 仅在会话**单代**内唯一——杀进程重建
    // 同 identifier 会话后，daemon 以新材料化 ObjC 实例回放旧代 task
    // 积存事件（id 沿用旧值），可与本代新建 task 同号（同表同轨同型）。
    // 钉测建模：分表键位任意可造——「旧代 id 键位上登记本体=newTask
    // 的新 transfer」即真机 id 回卷等价形态；异 ObjC 实例的 oldTask
    // 模拟旧代回放事件的回调 task 实参。

    private fun newDownloadReq(url: String): NSURLRequest =
        NSMutableURLRequest.requestWithURL(checkNotNull(NSURL.URLWithString(url)))

    /**
     * 钉测用最小 transfer——构造要素里 cont 以泊停协程取得真
     * CancellableContinuation 后即刻收口（lookup/claim 判定面不回填
     * cont，完成态实例仅占位）；`task` 登记期一次性赋值（生产路径在
     * locked 内——钉测单线程面无并发）。
     */
    private fun newTransfer(
        task: NSURLSessionTask?,
        isDownloadTask: Boolean,
        resumeFrom: Long = 0L,
        validator: ResumeValidator? = null,
    ): IosDownloadTransfer {
        val gate = CompletableDeferred<CancellableContinuation<DownloadResult>>()
        CoroutineScope(Job() + Dispatchers.Default).launch {
            suspendCancellableCoroutine<DownloadResult> { gate.complete(it) }
        }
        val cont = runBlocking { gate.await() }
        cont.resume(DownloadResult(0L, null, null, null, ""))
        return contBoundTransfer(task, isDownloadTask, cont, resumeFrom, validator)
    }

    /** cont 入参化 transfer 工厂——钉测自供 cont（悬停/预终态/取消态三形态） */
    private fun contBoundTransfer(
        task: NSURLSessionTask?,
        isDownloadTask: Boolean,
        cont: CancellableContinuation<DownloadResult>,
        resumeFrom: Long = 0L,
        validator: ResumeValidator? = null,
        requestUrl: String = "http://srv.local/tgen",
        partFile: PlatformFile = PlatformFile(
            "${NSTemporaryDirectory()}tgen-${Random.nextInt(Int.MAX_VALUE)}.part",
        ),
        lineage: DownloadLineage? = null,
        serverBaseUrl: () -> String? = { null },
        startServerBase: String? = null,
        startGeneration: Long? = null,
        currentCredentialGeneration: () -> Long? = { startGeneration },
        onSessionExpired: () -> Unit = {},
    ): IosDownloadTransfer = IosDownloadTransfer(
        partFile = partFile,
        requestUrl = requestUrl,
        resumeFrom = resumeFrom,
        isDownloadTask = isDownloadTask,
        onStart = { _, _ -> },
        scope = CoroutineScope(Job() + Dispatchers.Default),
        progressChan = Channel(Channel.UNLIMITED),
        cont = cont,
        stateLock = NSLock(),
        noteServerContact = {},
        lineage = lineage,
        validator = validator,
        serverBaseUrl = serverBaseUrl,
        startServerBase = startServerBase,
        startGeneration = startGeneration,
        currentCredentialGeneration = currentCredentialGeneration,
        onSessionExpired = onSessionExpired,
    ).also { it.task = task }

    @Test
    fun `task本体对拍 - 同实例命中且异实例与null不命中`() {
        val session = newBgSession("test.bg.gen.id")
        val t1 = session.downloadTaskWithRequest(newDownloadReq("http://srv.local/a"))
        val t2 = session.downloadTaskWithRequest(newDownloadReq("http://srv.local/a"))
        try {
            assertTrue(sameTaskIdentity(t1, t1))      // 同底层 ObjC 对象（isEqual 指针语义）
            assertFalse(sameTaskIdentity(t1, t2))     // 异实例=旧代回放交付的等价形态
            assertFalse(sameTaskIdentity(null, t1))   // 登记 task 缺位防御面
        } finally {
            session.invalidateAndCancel()
        }
    }

    @Test
    fun `跨代撞键 - 同号旧代 task 事件不误并新 transfer`() {
        val transport = newTransport("test.bg.gen.a")
        val session = checkNotNull(transport.sessionBg)
        val oldTask = session.downloadTaskWithRequest(newDownloadReq("http://srv.local/old"))
        val newTask = session.downloadTaskWithRequest(newDownloadReq("http://srv.local/new"))
        val table = transport.transfersFor(session)
        try {
            // 撞键建模：旧代 id 键位上登记的是新代 transfer（本体=newTask）
            val tNew = newTransfer(newTask, isDownloadTask = true)
            table[oldTask.taskIdentifier] = tNew
            // 旧代 downloadTask 事件（didWriteData/didFinishToFile/didResume
            // 同径同判据）→ null → 调用点孤儿收口：不喂字节、不误触新登记
            assertNull(
                transport.lookupTransferForTask(session, oldTask, expectDownloadTask = true),
            )
            // 轨型谓词同不破（异轨查询亦拒）
            assertNull(
                transport.lookupTransferForTask(session, oldTask, expectDownloadTask = false),
            )
            // 读径无副作——在册新代登记原样保留
            assertSame(tNew, table[oldTask.taskIdentifier])
        } finally {
            // delegate 绑定的真会话：invalidate 会真发 didComplete 回放——
            // 先清钉测植入项使拆会事件的查表落 miss→孤儿路，不触 cont
            table.clear()
            session.invalidateAndCancel()
            transport.sessionFg.invalidateAndCancel()
        }
    }

    @Test
    fun `跨代撞键 - 旧代完成事件不误摘新代登记且新代完成正常摘出`() {
        val transport = newTransport("test.bg.gen.b")
        val session = checkNotNull(transport.sessionBg)
        val oldTask = session.downloadTaskWithRequest(newDownloadReq("http://srv.local/old2"))
        val newTask = session.downloadTaskWithRequest(newDownloadReq("http://srv.local/new2"))
        val table = transport.transfersFor(session)
        try {
            val tNew = newTransfer(newTask, isDownloadTask = true)
            table[oldTask.taskIdentifier] = tNew
            // 旧代 didCompleteWithError 回放 → 误摘拒收：claim 返 null
            //（调用点孤儿收口）且登记原位保留——新任务不被旧代完成收尾
            assertNull(transport.claimTransferForCompletion(session, oldTask))
            assertSame(tNew, table[oldTask.taskIdentifier])
            // 新代 task 自身完成（其本体登记在自有键位）→ 正常摘出移交收口
            table[newTask.taskIdentifier] = tNew
            assertSame(tNew, transport.claimTransferForCompletion(session, newTask))
            assertNull(table[newTask.taskIdentifier])
        } finally {
            table.clear()   // 拆会事件落 miss→孤儿路，不触 cont
            session.invalidateAndCancel()
            transport.sessionFg.invalidateAndCancel()
        }
    }

    @Test
    fun `跨代撞键 - 新代 task 事件正常命中不误杀`() {
        val transport = newTransport("test.bg.gen.c")
        val session = checkNotNull(transport.sessionBg)
        val newTask = session.downloadTaskWithRequest(newDownloadReq("http://srv.local/n3"))
        val table = transport.transfersFor(session)
        try {
            val tNew = newTransfer(newTask, isDownloadTask = true)
            table[newTask.taskIdentifier] = tNew
            assertSame(
                tNew,
                transport.lookupTransferForTask(session, newTask, expectDownloadTask = true),
            )
            // 轨型谓词不破：downloadTask transfer 对 dataTask 型查询仍拒
            assertNull(
                transport.lookupTransferForTask(session, newTask, expectDownloadTask = false),
            )
            // 凭据轨 dataTask 同口径——同代同型同本体命中、异轨仍拒
            val fgTask = transport.sessionFg.dataTaskWithRequest(
                newDownloadReq("http://srv.local/f"),
            )
            val tFg = newTransfer(fgTask, isDownloadTask = false)
            transport.transfersFor(transport.sessionFg)[fgTask.taskIdentifier] = tFg
            assertSame(
                tFg,
                transport.lookupTransferForTask(
                    transport.sessionFg, fgTask, expectDownloadTask = false,
                ),
            )
            assertNull(
                transport.lookupTransferForTask(
                    transport.sessionFg, fgTask, expectDownloadTask = true,
                ),
            )
        } finally {
            // 两轨植入项清表后拆会——didComplete 回放落 miss→孤儿路
            table.clear()
            transport.transfersFor(transport.sessionFg).clear()
            session.invalidateAndCancel()
            transport.sessionFg.invalidateAndCancel()
        }
    }

    // ── T-CONT cont 单次 resume 门闩（flake 钉面：双 resume 调用点尽数幂等）──
    //
    // iosTest 实证 signal 6 abort——`fail()`/`complete()` 是
    // CancellableContinuation 的非幂等 resume：cont 终态
    //（CompletedContinuation/CancelledContinuation 首发吸收额已耗）上第二发
    // resumeImpl 抛 alreadyResumedError，经 delegate 回调/
    // invokeOnCancellation 链逸出 ObjC 边界即 abort。`finishClaimed` 只保
    //「finish() 每 transfer 跑一次」——不保 cont 本身（cont 可在收口域外
    // 先行终态化）。钉测以「双 resume 调用点尽数幂等」结构收口：四枚用例
    // 各自在 pre-fix 码上确定性复现 alreadyResumedError（取消竞帧/域外
    // 预终态/正常重复/并发竞帧四形态），post-fix 全部静默吞不抛。

    /**
     * T-CONT 悬停 cont 探针：真 `CancellableContinuation` 挂起在后台协程，
     * 挂起侧终态（结果值/异常）经 [resultGate] 回读——三终态形态共用。
     */
    private class SuspendedContProbe {
        val contGate = CompletableDeferred<CancellableContinuation<DownloadResult>>()
        val resultGate = CompletableDeferred<Result<DownloadResult>>()
        val job = CoroutineScope(Job() + Dispatchers.Default).launch {
            resultGate.complete(
                runCatching {
                    suspendCancellableCoroutine<DownloadResult> { contGate.complete(it) }
                },
            )
        }
    }

    @Test
    fun `cont单resume - 取消竞帧后重复收口事件尽数幂等吞`() = runBlocking {
        // flake 形态①（生产 cancel×complete 同帧竞跑）：job 取消把 cont 直转
        // CancelledContinuation——发生于取消的首发 fail 被 kotlinx 吸收
        //（makeResumed）；其后再发（完成/取消路径同帧第二收口事件）
        // pre-fix 必抛 alreadyResumedError
        val probe = SuspendedContProbe()
        val t = contBoundTransfer(null, isDownloadTask = true, probe.contGate.await())
        probe.contGate.await().cancel()
        t.fail(IOException("post-cancel finish"))       // 取消后首发——kotlinx 吸收（post-fix 由 isCompleted 快照吞）
        t.complete(DownloadResult(1L, null, null, null, "http://srv.local/tcont"))
        t.fail(IOException("late duplicate finish"))    // 第二/三发——门闩静默吞
        assertTrue(probe.resultGate.await().exceptionOrNull() is CancellationException)
    }

    @Test
    fun `cont单resume - 域外预终态 cont 收口事件尽数吞`() = runBlocking {
        // flake 形态②（实证同型）：cont 已被域外边 resume（占位/域外完成），
        // transfer 收口径随后打到——pre-fix 首发 fail 即炸 alreadyResumedError
        val probe = SuspendedContProbe()
        val cont = probe.contGate.await()
        val t = contBoundTransfer(null, isDownloadTask = true, cont)
        cont.resume(DownloadResult(5L, null, null, null, "http://srv.local/pre"))
        t.fail(IOException("late didComplete"))         // isCompleted 快照吞
        t.complete(DownloadResult(9L, null, null, null, "http://srv.local/dup"))
        assertEquals(5L, probe.resultGate.await().getOrThrow().bytes)
    }

    @Test
    fun `cont单resume - 正常收口首发落地且重复事件尽数吞`() = runBlocking {
        // 门闩不误伤首发语义：complete 放行后挂起侧即得结果；其后的
        // 重复完成/晚到失败全吞——pre-fix 两发皆炸
        val probe = SuspendedContProbe()
        val t = contBoundTransfer(null, isDownloadTask = false, probe.contGate.await())
        val ok = DownloadResult(7L, null, null, null, "http://srv.local/tcont")
        t.complete(ok)
        t.complete(ok.copy(bytes = -1))                 // 重复完成——吞
        t.fail(IOException("late terminal event"))      // 晚到失败——吞
        assertEquals(ok, probe.resultGate.await().getOrThrow())
    }

    @Test
    fun `cont单resume - 并发收口竞帧下恰一发落地`() = runBlocking {
        // 结构钉测：双 resume 调用点尽数幂等——多线程同帧竞
        // complete/fail，门闩保恰一发落地、余者静默吞
        //（pre-fix 竞发第二发即 alreadyResumedError）
        val probe = SuspendedContProbe()
        val t = contBoundTransfer(null, isDownloadTask = false, probe.contGate.await())
        val j1 = launch(Dispatchers.Default) {
            repeat(64) { t.fail(IOException("r1-$it")) }
        }
        val j2 = launch(Dispatchers.Default) {
            repeat(64) {
                t.complete(DownloadResult(it.toLong(), null, null, null, "http://srv.local/r2"))
            }
        }
        j1.join()
        j2.join()
        // 恰一发落地——胜出者不定（竞帧本质），挂起侧必有终态且不炸
        val outcome = probe.resultGate.await()
        assertTrue(outcome.isSuccess || outcome.exceptionOrNull() is IOException)
    }

    // ── #7-1 + #7-9: downloadTask defers mergeStaged/fsync off delegateQueue & records lineage ──

    @Test
    fun `downloadTask maybeFinish does not touch partFile and finalizePart merges staged plus records lineage`() = runBlocking {
        val dir = PlatformFile("${NSTemporaryDirectory()}dl-ios-fix-${Random.nextInt(Int.MAX_VALUE)}")
        dir.mkdirs()
        val partFile = PlatformFile(dir, "track.part")
        val srcFile = PlatformFile(dir, "track.src")
        val lineage = DownloadLineage(srcFile, "net|https://cdn.example.com/track.flac")
        val probe = SuspendedContProbe()
        val payload = byteArrayOf(11, 22, 33, 44, 55)
        val t = contBoundTransfer(
            task = null,
            isDownloadTask = true,
            cont = probe.contGate.await(),
            requestUrl = "https://cdn.example.com/track.flac",
            partFile = partFile,
            lineage = lineage,
        )
        try {
            FileSystem.SYSTEM.write(t.staged) { write(payload) }
            t.withTransferLock {
                t.written = payload.size.toLong()
                t.expectedTotal = payload.size.toLong()
                t.remainingBytes = payload.size.toLong()
                t.responseEtag = "\"strong-etag-1\""
                t.acceptDone = true
                t.accepted = true
                t.completeSeen = true
            }

            // delegateQueue finish path must NOT merge into partFile or record lineage
            t.maybeFinish()
            val rawResult = probe.resultGate.await().getOrThrow()
            assertFalse(partFile.exists(), "delegateQueue finish() must not write partFile")
            assertTrue(FileSystem.SYSTEM.exists(t.staged), "staged file must await executeOnce")
            assertNull(lineage.read(), "lineage must not be recorded before worker finalizePart")

            // executeOnce worker path merges staged -> partFile, records strong-ETag lineage, fsyncs
            val finalized = t.finalizePart(rawResult)
            assertEquals(payload.size.toLong(), finalized.bytes)
            assertTrue(partFile.exists())
            assertEquals(payload.size.toLong(), partFile.diskLength())
            assertFalse(FileSystem.SYSTEM.exists(t.staged))

            // #7-9: strong-ETag lineage is recorded so DownloadTaskRunner.recordExt() succeeds
            assertEquals(ResumeValidator("\"strong-etag-1\"", payload.size.toLong()), lineage.read())
            lineage.recordExt("flac")
            assertEquals(ResumeValidator("\"strong-etag-1\"", payload.size.toLong(), "flac"), lineage.read())
        } finally {
            t.cleanupStaged()
            partFile.delete()
            srcFile.delete()
            dir.delete()
        }
    }

    @Test
    fun `downloadTask cancelled after maybeFinish never clobbers successor partFile and cleans staged`() = runBlocking {
        val dir = PlatformFile("${NSTemporaryDirectory()}dl-ios-cancel-${Random.nextInt(Int.MAX_VALUE)}")
        dir.mkdirs()
        val partFile = PlatformFile(dir, "track.part")
        val successorBytes = byteArrayOf(99, 98, 97)
        val probe = SuspendedContProbe()
        val t = contBoundTransfer(
            task = null,
            isDownloadTask = true,
            cont = probe.contGate.await(),
            partFile = partFile,
        )
        try {
            FileSystem.SYSTEM.write(t.staged) { write(byteArrayOf(1, 2, 3, 4)) }
            t.withTransferLock {
                t.written = 4L
                t.expectedTotal = 4L
                t.remainingBytes = 4L
                t.acceptDone = true
                t.accepted = true
                t.completeSeen = true
            }
            t.maybeFinish()
            val rawResult = probe.resultGate.await().getOrThrow()

            // Simulate cancel + successor worker already writing its own partFile
            t.setAbort(CancellationException("cancelled"))
            FileSystem.SYSTEM.write(partFile.path) { write(successorBytes) }

            val err = runCatching { t.finalizePart(rawResult) }.exceptionOrNull()
            assertIs<CancellationException>(err)
            assertEquals(successorBytes.size.toLong(), partFile.diskLength())
            t.cleanupStaged()
            assertFalse(FileSystem.SYSTEM.exists(t.staged))
        } finally {
            t.cleanupStaged()
            partFile.delete()
            dir.delete()
        }
    }

    // ── #7-7: authMarked same-origin & !crossedOrigin gate ──

    @Test
    fun `classifyDownloadResponse gates authMarked on configured server origin and not crossedOrigin`() = runBlocking {
        val serverBase = "https://srv.local:8443/base/"
        fun auth401(url: String): NSHTTPURLResponse =
            NSHTTPURLResponse(
                checkNotNull(NSURL.URLWithString(url)),
                401,
                "HTTP/1.1",
                mapOf<Any?, Any>("x-ms-auth" to "required"),
            )

        // 1. Legitimate same-origin request & response with matching serverBase + generation -> authMarked = true
        val tSame = contBoundTransfer(
            task = null,
            isDownloadTask = false,
            cont = SuspendedContProbe().contGate.await(),
            requestUrl = "https://srv.local:8443/base/downloads/songs/1/file",
            startServerBase = serverBase,
            startGeneration = 7L,
        )
        val sameErr = assertIs<DownloadHttpException>(
            classifyDownloadResponse(
                tSame,
                auth401("https://srv.local:8443/base/downloads/songs/1/file"),
                serverBase,
                currentCredentialGeneration = 7L,
            ),
        )
        assertEquals(401, sameErr.code)
        assertTrue(sameErr.authMarked)

        // 2. Cross-origin CDN response -> authMarked = false (cannot spoof AUTH or session expiry)
        val tCdn = contBoundTransfer(
            task = null,
            isDownloadTask = false,
            cont = SuspendedContProbe().contGate.await(),
            requestUrl = "https://srv.local:8443/base/downloads/songs/1/file",
            startServerBase = serverBase,
            startGeneration = 7L,
        )
        val cdnErr = assertIs<DownloadHttpException>(
            classifyDownloadResponse(
                tCdn,
                auth401("https://cdn.evil.test/track.mp3"),
                serverBase,
                currentCredentialGeneration = 7L,
            ),
        )
        assertEquals(401, cdnErr.code)
        assertFalse(cdnErr.authMarked)

        // 3. Same-origin response after crossing origin -> authMarked = false
        val tCrossed = contBoundTransfer(
            task = null,
            isDownloadTask = false,
            cont = SuspendedContProbe().contGate.await(),
            requestUrl = "https://srv.local:8443/base/downloads/songs/1/file",
            startServerBase = serverBase,
            startGeneration = 7L,
        ).apply { crossedOrigin = true }
        val crossedErr = assertIs<DownloadHttpException>(
            classifyDownloadResponse(
                tCrossed,
                auth401("https://srv.local:8443/base/downloads/songs/1/file"),
                serverBase,
                currentCredentialGeneration = 7L,
            ),
        )
        assertFalse(crossedErr.authMarked)

        // 4. Cross-origin initial request redirected back to server -> authMarked = false
        val tExtStart = contBoundTransfer(
            task = null,
            isDownloadTask = true,
            cont = SuspendedContProbe().contGate.await(),
            requestUrl = "https://cdn.evil.test/redirect",
            startServerBase = serverBase,
            startGeneration = 7L,
        )
        val extStartErr = assertIs<DownloadHttpException>(
            classifyDownloadResponse(
                tExtStart,
                auth401("https://srv.local:8443/base/downloads/songs/1/file"),
                serverBase,
                currentCredentialGeneration = 7L,
            ),
        )
        assertFalse(extStartErr.authMarked)

        // 5. No configured serverBaseUrl -> fail-closed authMarked = false
        val noServerErr = assertIs<DownloadHttpException>(
            classifyDownloadResponse(
                tSame,
                auth401("https://srv.local:8443/base/downloads/songs/1/file"),
                null,
                currentCredentialGeneration = 7L,
            ),
        )
        assertFalse(noServerErr.authMarked)

        // 6. Stale credential generation (logout/re-login mid-flight) -> authMarked = false
        val staleGenErr = assertIs<DownloadHttpException>(
            classifyDownloadResponse(
                tSame,
                auth401("https://srv.local:8443/base/downloads/songs/1/file"),
                serverBase,
                currentCredentialGeneration = 8L,
            ),
        )
        assertFalse(staleGenErr.authMarked)

        // 7. Same-origin base-path deployment switch (/base/ -> /other/) -> authMarked = false
        val switchedPathErr = assertIs<DownloadHttpException>(
            classifyDownloadResponse(
                tSame,
                auth401("https://srv.local:8443/base/downloads/songs/1/file"),
                "https://srv.local:8443/other/",
                currentCredentialGeneration = 7L,
            ),
        )
        assertFalse(switchedPathErr.authMarked)

        // 8. Missing startGeneration / startServerBase -> fail-closed authMarked = false
        val unfenced = contBoundTransfer(
            task = null,
            isDownloadTask = false,
            cont = SuspendedContProbe().contGate.await(),
            requestUrl = "https://srv.local:8443/base/downloads/songs/1/file",
        )
        val unfencedErr = assertIs<DownloadHttpException>(
            classifyDownloadResponse(
                unfenced,
                auth401("https://srv.local:8443/base/downloads/songs/1/file"),
                serverBase,
                currentCredentialGeneration = 7L,
            ),
        )
        assertFalse(unfencedErr.authMarked)
    }

    @Test
    fun `onResponse invokes onSessionExpired only for trusted same-origin 401 with x-ms-auth required`() = runBlocking {
        var expiredCount = 0
        var activeServerBase = "https://srv.local:8443/base/"
        val cookies = SessionCookies(
            store = object : CookieStore {
                override fun load(): String? = null
                override fun save(serialized: String?) {}
            },
            nowMs = { 0L },
        )
        val transport = IosUrlSessionDownloadTransport(
            serverUrlProvider = object : ServerUrlProvider {
                override fun currentHttpUrlString(): String = activeServerBase
            },
            sessionCookies = cookies,
            downloadToken = { null },
            userAgent = "test-agent",
            backgroundSessionIdentifier = null,
            onSessionExpired = { expiredCount++ },
        )
        val table = transport.transfersFor(transport.sessionFg)
        try {
            fun runCase(
                requestUrl: String,
                responseUrl: String,
                statusCode: Long,
                headers: Map<Any?, Any>?,
                crossed: Boolean = false,
                startServerBase: String? = activeServerBase,
                startGeneration: Long? = cookies.generation(),
            ): Long {
                val task = transport.sessionFg.dataTaskWithRequest(newDownloadReq(requestUrl))
                val probe = SuspendedContProbe()
                val transfer = contBoundTransfer(
                    task = task,
                    isDownloadTask = false,
                    cont = runBlocking { probe.contGate.await() },
                    requestUrl = requestUrl,
                    startServerBase = startServerBase,
                    startGeneration = startGeneration,
                    currentCredentialGeneration = cookies::generation,
                ).apply { crossedOrigin = crossed }
                table[task.taskIdentifier] = transfer
                var disposition = -1L
                val resp = NSHTTPURLResponse(
                    checkNotNull(NSURL.URLWithString(responseUrl)),
                    statusCode,
                    "HTTP/1.1",
                    headers,
                )
                transport.onResponse(transport.sessionFg, task, resp) { disposition = it }
                table.remove(task.taskIdentifier)
                return disposition
            }

            // Cross-origin 401 + x-ms-auth: required -> must NOT expire session
            assertEquals(
                NSURLSessionResponseCancel,
                runCase(
                    requestUrl = "https://srv.local:8443/base/downloads/songs/1/file",
                    responseUrl = "https://cdn.evil.test/track.mp3",
                    statusCode = 401,
                    headers = mapOf<Any?, Any>("x-ms-auth" to "required"),
                ),
            )
            assertEquals(0, expiredCount)

            // Same-origin 401 + x-ms-auth: required after crossing origin -> must NOT expire session
            assertEquals(
                NSURLSessionResponseCancel,
                runCase(
                    requestUrl = "https://srv.local:8443/base/downloads/songs/1/file",
                    responseUrl = "https://srv.local:8443/base/downloads/songs/1/file",
                    statusCode = 401,
                    headers = mapOf<Any?, Any>("x-ms-auth" to "required"),
                    crossed = true,
                ),
            )
            assertEquals(0, expiredCount)

            // Bare same-origin 401 (no x-ms-auth header) -> must NOT expire session
            assertEquals(
                NSURLSessionResponseCancel,
                runCase(
                    requestUrl = "https://srv.local:8443/base/downloads/songs/1/file",
                    responseUrl = "https://srv.local:8443/base/downloads/songs/1/file",
                    statusCode = 401,
                    headers = null,
                ),
            )
            assertEquals(0, expiredCount)

            // Stale credential generation after logout/re-login -> must NOT wipe fresh session
            val staleGen = cookies.generation()
            cookies.clear()
            assertEquals(
                NSURLSessionResponseCancel,
                runCase(
                    requestUrl = "https://srv.local:8443/base/downloads/songs/1/file",
                    responseUrl = "https://srv.local:8443/base/downloads/songs/1/file",
                    statusCode = 401,
                    headers = mapOf<Any?, Any>("x-ms-auth" to "required"),
                    startGeneration = staleGen,
                ),
            )
            assertEquals(0, expiredCount)

            // Same-origin deployment base-path switch -> must NOT expire new deployment session
            val oldBase = activeServerBase
            activeServerBase = "https://srv.local:8443/appB/"
            assertEquals(
                NSURLSessionResponseCancel,
                runCase(
                    requestUrl = "https://srv.local:8443/base/downloads/songs/1/file",
                    responseUrl = "https://srv.local:8443/base/downloads/songs/1/file",
                    statusCode = 401,
                    headers = mapOf<Any?, Any>("x-ms-auth" to "required"),
                    startServerBase = oldBase,
                ),
            )
            assertEquals(0, expiredCount)
            activeServerBase = oldBase

            // Legitimate same-origin 401 + x-ms-auth: required with current generation & serverBase -> MUST invoke once
            assertEquals(
                NSURLSessionResponseCancel,
                runCase(
                    requestUrl = "https://srv.local:8443/base/downloads/songs/1/file",
                    responseUrl = "https://srv.local:8443/base/downloads/songs/1/file",
                    statusCode = 401,
                    headers = mapOf<Any?, Any>("x-ms-auth" to "required"),
                ),
            )
            assertEquals(1, expiredCount)
        } finally {
            table.clear()
            transport.sessionFg.invalidateAndCancel()
        }
    }

    // ── #7-8: iOS lastUrlPathSegment handles malformed % escapes leniently ──

    @Test
    fun `lastUrlPathSegment tolerates malformed and trailing percent escapes without throwing`() {
        assertEquals("100%ZZ.flac", lastUrlPathSegment("https://cdn.example.com/100%ZZ.flac"))
        assertEquals("50%.mp3", lastUrlPathSegment("https://cdn.example.com/50%.mp3"))
        assertEquals("中%ZZ.wav", lastUrlPathSegment("https://cdn.example.com/%E4%B8%AD%ZZ.wav"))
        assertEquals("track%2", lastUrlPathSegment("https://cdn.example.com/track%2"))
        assertEquals("% .ogg", lastUrlPathSegment("https://cdn.example.com/%%20.ogg"))
        assertEquals("song title.m4a", lastUrlPathSegment("https://cdn.example.com/a/song%20title.m4a?x=1"))
    }

}
