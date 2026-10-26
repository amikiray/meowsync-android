@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package io.github.aimkiray.meowsync.core.download

import io.github.aimkiray.meowsync.core.network.CookieStore
import io.github.aimkiray.meowsync.core.network.ServerUrlProvider
import io.github.aimkiray.meowsync.core.network.SessionCookies
import kotlin.coroutines.resume
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.readBytes
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.usePinned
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
import okio.Path
import okio.Path.Companion.toPath
import platform.Foundation.NSData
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
import platform.Foundation.NSURLSessionTask
import platform.Foundation.NSUnderlyingErrorKey
import platform.Foundation.NSURLErrorCannotCreateFile
import platform.Foundation.NSURLErrorCannotMoveFile
import platform.Foundation.NSURLErrorCannotWriteToFile
import platform.Foundation.NSURLErrorDomain
import platform.Foundation.NSURLErrorTimedOut
import platform.Foundation.data
import platform.Foundation.dataWithBytes

/**
 * `IosUrlSessionDownloadTransport` 判定面微切口钉测（private→internal 逐字
 * 提取的第一刀安全网——判定逻辑未改，只移可见性/位置）：
 *
 * - [contentRangeStart]：classify 的 206 校验输入件——`Content-Range` 起始
 *   偏移解析，缺失/畸形 → null（调用点按不可信 RangeMismatch 清档整下）；
 * - [shouldRetryRangeNotSatisfiable]/[shouldRetryRangeMismatch]：`download()`
 *   的 416/错位 206 清档重试门矩阵（一次性预算、resumeFrom>0 前置）；
 * - [wrapResumeDataEnvelope]/[unwrapResumeDataEnvelope]：S1b `.resume` 信封
 *   编解码——round-trip 无损、无信封/空壳旧版凭据态残件死信拒收；
 * - [NSError.isDiskFullError]：file-op 错误码 + `NSUnderlyingErrorKey` 链
 *   任一级 POSIX `ENOSPC`(28) 判满；
 * - [NSHTTPURLResponse.isAuthMarked]：`x-ms-auth: required` 值大小写不敏感
 *   （头判独立于状态码——401 门归 classify/引擎侧组合）；
 * - [serverHostPortMatch]：server host:port 精确匹配 + `/ping` 豁免 +
 *   base/req 非法或缺位 → null（`noteContact`/`noteFailure` 记账门）；
 * - [stagedSiblingFileName]/[resumeSiblingFileName]：`.staged.part`/`.resume`
 *   派生命名——`.part` 尾段精确剥除，非 `.part` 名原样加缀；
 * - [sameTaskIdentity]/`IosUrlSessionDownloadTransport.lookupTransferForTask`/
 *   `claimTransferForCompletion`：T-GEN 同轨跨代撞键守卫——task 本体
 *   `isEqual:` 对拍；同号异代 task 事件不误并不误摘在册新代 transfer
 *   （daemon 回放判据钉测，见下方 T-GEN 段）。
 *
 * NSError/NSHTTPURLResponse/NSData 均为可公开构造的 ObjC 类型，本件不依赖
 * 真会话/真网络。
 */
class IosUrlSessionDownloadTransportLogicTest {

    // ── classify 206 校验：Content-Range 起始偏移解析 ──

    @Test
    fun `contentRangeStart - 合法头解析起始偏移`() {
        assertEquals(0L, contentRangeStart("bytes 0-99/200"))
        assertEquals(100L, contentRangeStart("bytes 100-199/200"))
        assertEquals(5L, contentRangeStart("BYTES 5-9/10"))        // (?i) 大小写不敏感
        assertEquals(3L, contentRangeStart("bytes 3-9/*"))         // 未知总长
        assertEquals(7L, contentRangeStart("  bytes  7-8/100"))    // find 非锚定+多空格
    }

    @Test
    fun `contentRangeStart - 缺失与畸形头判不可信`() {
        assertNull(contentRangeStart(null))                        // 头缺位=不可信
        assertNull(contentRangeStart(""))
        assertNull(contentRangeStart("items 0-9/10"))              // 非 bytes 单位
        assertNull(contentRangeStart("bytes 3-9"))                 // 缺 /total
        assertNull(contentRangeStart("bytes 3-/10"))               // 缺 end
        assertNull(contentRangeStart("bytes -1-9/10"))             // 负号不入 \d+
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

    @Test
    fun `retry门 - RangeMismatch 一次性预算`() {
        assertTrue(shouldRetryRangeMismatch(rangeRetried = false))
        assertFalse(shouldRetryRangeMismatch(rangeRetried = true))
    }

    // ── S1b/N8 .resume 信封：round-trip + 死信门 ──

    /** "N8\u0002" v2 魔数逐字钉值——magic(3B) + claimStamp(8B) + 载荷 */
    private val envelopeMagic = byteArrayOf(0x4E, 0x38, 0x02)

    /** "S1b\u0001" v1 魔数逐字钉值——旧版件解码兼容面（无内嵌戳→claimStamp=0） */
    private val envelopeMagicV1 = byteArrayOf(0x53, 0x31, 0x62, 0x01)

    @Test
    fun `envelope - wrap unwrap round-trip 逐字还原`() {
        val raw = byteArrayOf(1, 2, 3, 0, -1, 42)
        val env = unwrapResumeDataEnvelope(wrapResumeDataEnvelope(raw))
        assertContentEquals(raw, env?.payload)
        assertEquals(0L, env?.claimStamp)   // 缺省 claimStamp=0
        // 载荷仅 1 字节同样成立
        assertContentEquals(
            byteArrayOf(9),
            unwrapResumeDataEnvelope(wrapResumeDataEnvelope(byteArrayOf(9)))?.payload,
        )
        // N8 内嵌产出代际 claim 戳随包往返（大端 8B 定长位）
        val stamped = unwrapResumeDataEnvelope(
            wrapResumeDataEnvelope(raw, claimStamp = 1_700_000_000_000L),
        )
        assertEquals(1_700_000_000_000L, stamped?.claimStamp)
        assertContentEquals(raw, stamped?.payload)
    }

    @Test
    fun `envelope - 魔数前缀逐字钉值且剥壳口径正确`() {
        val wrapped = wrapResumeDataEnvelope(byteArrayOf(7, 8), claimStamp = 42L)
        assertContentEquals(envelopeMagic, wrapped.copyOf(envelopeMagic.size))
        // magic + 戳 + 载荷 → 剥壳回载荷、戳位还原
        val env = unwrapResumeDataEnvelope(wrapped)
        assertEquals(42L, env?.claimStamp)
        assertContentEquals(byteArrayOf(7, 8), env?.payload)
        // v1 旧版件（S1b magic + 裸载荷）仍解——无内嵌戳按 claimStamp=0
        //（行代际门检下自然判死信整下）
        val legacy = unwrapResumeDataEnvelope(envelopeMagicV1 + byteArrayOf(7, 8))
        assertEquals(0L, legacy?.claimStamp)
        assertContentEquals(byteArrayOf(7, 8), legacy?.payload)
    }

    @Test
    fun `envelope - 无信封与空壳件死信拒收`() {
        assertNull(unwrapResumeDataEnvelope(byteArrayOf(1, 2, 3)))          // 裸字节无信封
        assertNull(unwrapResumeDataEnvelope(ByteArray(0)))                  // 空件
        assertNull(unwrapResumeDataEnvelope(envelopeMagic.copyOf()))        // 仅 v2 魔数（缺戳缺载荷）
        assertNull(unwrapResumeDataEnvelope(envelopeMagic + ByteArray(8)))  // v2 魔数+戳、零载荷
        assertNull(unwrapResumeDataEnvelope(envelopeMagicV1.copyOf()))      // 仅 v1 魔数无载荷
        val nearMiss = envelopeMagic.copyOf().also { it[0] = 0x00 }         // 魔数近形≠信封
        assertNull(unwrapResumeDataEnvelope(nearMiss + ByteArray(8) + byteArrayOf(7)))
    }

    @Test
    fun `envelope - NSData 桥字节级无损`() {
        val raw = "resumeData-blob-01".encodeToByteArray()
        // persist 径：NSData → ByteArray → wrap；consume 径：unwrap → NSData → ByteArray
        val nsRaw = raw.toNSData()
        assertContentEquals(raw, nsRaw.toByteArray())
        val revived = unwrapResumeDataEnvelope(wrapResumeDataEnvelope(nsRaw.toByteArray()))?.payload
        assertContentEquals(raw, revived)
        assertContentEquals(raw, checkNotNull(revived).toNSData().toByteArray())
    }

    // ── N8 .resume 血缘门：行代际戳界标两向钉测（真件落盘） ──

    /** NSTemporaryDirectory 一次性目录——FileSystem.SYSTEM 真件落盘 */
    private fun tempResumePath(name: String): Path {
        val dir = "${NSTemporaryDirectory()}resume-gate-${Random.nextInt(Int.MAX_VALUE)}".toPath()
        FileSystem.SYSTEM.createDirectories(dir)
        return dir / name
    }

    /** 信封包裹写盘，返回落盘 mtime（epoch ms） */
    private fun writeResumeFile(path: Path, rawPayload: ByteArray, claimStamp: Long): Long {
        FileSystem.SYSTEM.write(path) { write(wrapResumeDataEnvelope(rawPayload, claimStamp)) }
        return checkNotNull(FileSystem.SYSTEM.metadataOrNull(path)?.lastModifiedAtMillis)
    }

    @Test
    fun `resume门 - 陈旧 resume（mtime 早于行代际戳）死信清除走整下`() {
        val path = tempResumePath("stale.resume")
        val raw = "zombie-blob".encodeToByteArray()
        // 内嵌戳给足（>界标）——门①（fs mtime）独立生效：mtime<界标即死
        val mtime = writeResumeFile(path, raw, claimStamp = Long.MAX_VALUE)
        // 删后重建方向：新代际戳恒晚于旧代际残件落盘 → barrier=mtime+1
        assertNull(consumeResumeData(path, consumeBarrier = mtime + 1))
        assertFalse(FileSystem.SYSTEM.exists(path))   // 死信清除
    }

    @Test
    fun `resume门 - 陈旧 resume（内嵌戳早于行代际戳）死信清除走整下`() {
        val path = tempResumePath("stale-stamp.resume")
        val raw = "zombie-blob".encodeToByteArray()
        // 门②独立钉测：落盘 mtime（≈now）恒 ≥ 界标，唯内嵌代际戳旧
        //（mtime 竞窗漏放向——迟到回调在行重立戳后才落盘的残件同型）
        writeResumeFile(path, raw, claimStamp = 500L)
        assertNull(consumeResumeData(path, consumeBarrier = 1_000L))
        assertFalse(FileSystem.SYSTEM.exists(path))
    }

    @Test
    fun `resume门 - 合法 resume（mtime 等于行代际戳边界）消费放行`() {
        val path = tempResumePath("ok-boundary.resume")
        val raw = "legit-blob".encodeToByteArray()
        // ≥ 边界钉测：界标=落盘 mtime（同戳=同代际即时窗产物——放行）
        val mtime = writeResumeFile(path, raw, claimStamp = Long.MAX_VALUE)
        val data = consumeResumeData(path, consumeBarrier = mtime)
        assertNotNull(data)
        assertContentEquals(raw, data.toByteArray())
        assertFalse(FileSystem.SYSTEM.exists(path))   // 消费即删不变
    }

    @Test
    fun `resume门 - 合法 resume（mtime与内嵌戳均晚于行代际戳）消费放行`() {
        val path = tempResumePath("ok.resume")
        val raw = "legit-blob-02".encodeToByteArray()
        // 现实形态：产件 claim=界标、落盘在其后（mtime>界标）——双门同放
        val mtime = writeResumeFile(path, raw, claimStamp = 1_000L)
        assertTrue(mtime > 1_000L)
        val data = consumeResumeData(path, consumeBarrier = 1_000L)
        assertNotNull(data)
        assertContentEquals(raw, data.toByteArray())
        assertFalse(FileSystem.SYSTEM.exists(path))
    }

    @Test
    fun `resume门 - 无门（barrier=0）按旧口消费回归`() {
        val path = tempResumePath("nogate.resume")
        val raw = "nogate-blob".encodeToByteArray()
        writeResumeFile(path, raw, claimStamp = 0L)
        val data = consumeResumeData(path)   // 缺省 barrier=0——门不介入
        assertNotNull(data)
        assertContentEquals(raw, data.toByteArray())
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

    // ── .staged.part / .resume 命名件 ──

    @Test
    fun `命名 - staged 与 resume 同根派生名`() {
        assertEquals("file_ab.staged.part", stagedSiblingFileName("file_ab.part"))
        assertEquals("file_ab.resume", resumeSiblingFileName("file_ab.part"))
        assertEquals("a.b.staged.part", stagedSiblingFileName("a.b.part"))
        assertEquals("a.b.resume", resumeSiblingFileName("a.b.part"))
    }

    @Test
    fun `命名 - 非 part 后缀名原样加缀`() {
        assertEquals("raw.staged.part", stagedSiblingFileName("raw"))
        assertEquals("file.partx.resume", resumeSiblingFileName("file.partx"))
        // 边界：名即 ".part" → 剥空后加缀（removeSuffix 精确尾段语义）
        assertEquals(".staged.part", stagedSiblingFileName(".part"))
        assertEquals(".resume", resumeSiblingFileName(".part"))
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
    ): IosDownloadTransfer {
        val gate = CompletableDeferred<CancellableContinuation<DownloadResult>>()
        CoroutineScope(Job() + Dispatchers.Default).launch {
            suspendCancellableCoroutine<DownloadResult> { gate.complete(it) }
        }
        val cont = runBlocking { gate.await() }
        cont.resume(DownloadResult(0L, null, null, null, ""))
        return contBoundTransfer(task, isDownloadTask, cont)
    }

    /** cont 入参化 transfer 工厂——钉测自供 cont（悬停/预终态/取消态三形态） */
    private fun contBoundTransfer(
        task: NSURLSessionTask?,
        isDownloadTask: Boolean,
        cont: CancellableContinuation<DownloadResult>,
    ): IosDownloadTransfer = IosDownloadTransfer(
        partFile = PlatformFile(
            "${NSTemporaryDirectory()}tgen-${Random.nextInt(Int.MAX_VALUE)}.part",
        ),
        requestUrl = "http://srv.local/tgen",
        resumeFrom = 0L,
        isDownloadTask = isDownloadTask,
        onStart = { _, _ -> },
        scope = CoroutineScope(Job() + Dispatchers.Default),
        progressChan = Channel(Channel.UNLIMITED),
        cont = cont,
        stateLock = NSLock(),
        noteServerContact = {},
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

    // ── NSData ⇄ ByteArray 桥（与 transport persist/consume 同手法）──

    private fun ByteArray.toNSData(): NSData =
        if (isEmpty()) {
            NSData.data()
        } else {
            usePinned { pinned ->
                NSData.dataWithBytes(bytes = pinned.addressOf(0), length = size.toULong())
            }
        }

    private fun NSData.toByteArray(): ByteArray =
        bytes!!.reinterpret<ByteVar>().readBytes(length.toInt())
}
