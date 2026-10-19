@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package io.github.aimkiray.meowsync.core.download

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.readBytes
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.usePinned
import platform.Foundation.NSData
import platform.Foundation.NSError
import platform.Foundation.NSHTTPURLResponse
import platform.Foundation.NSPOSIXErrorDomain
import platform.Foundation.NSURL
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
 *   派生命名——`.part` 尾段精确剥除，非 `.part` 名原样加缀。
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

    // ── S1b .resume 信封：round-trip + 死信门 ──

    /** "S1b\u0001" 逐字节钉值——魔数漂移即红（私有常量不入测试断言依赖） */
    private val envelopeMagic = byteArrayOf(0x53, 0x31, 0x62, 0x01)

    @Test
    fun `envelope - wrap unwrap round-trip 逐字还原`() {
        val raw = byteArrayOf(1, 2, 3, 0, -1, 42)
        assertContentEquals(raw, unwrapResumeDataEnvelope(wrapResumeDataEnvelope(raw)))
        // 载荷仅 1 字节同样成立（size > magic.size 的边界）
        assertContentEquals(byteArrayOf(9), unwrapResumeDataEnvelope(wrapResumeDataEnvelope(byteArrayOf(9))))
    }

    @Test
    fun `envelope - 魔数前缀逐字钉值且剥壳口径正确`() {
        val wrapped = wrapResumeDataEnvelope(byteArrayOf(7, 8))
        assertContentEquals(envelopeMagic, wrapped.copyOf(envelopeMagic.size))
        // magic + 载荷 → 剥壳回载荷（消费侧 NSData 桥前判定）
        assertContentEquals(byteArrayOf(7, 8), unwrapResumeDataEnvelope(envelopeMagic + byteArrayOf(7, 8)))
    }

    @Test
    fun `envelope - 无信封与空壳件死信拒收`() {
        assertNull(unwrapResumeDataEnvelope(byteArrayOf(1, 2, 3)))          // 裸字节无信封
        assertNull(unwrapResumeDataEnvelope(ByteArray(0)))                  // 空件
        assertNull(unwrapResumeDataEnvelope(envelopeMagic.copyOf()))        // 仅魔数无载荷（size<=magic.size）
        val nearMiss = envelopeMagic.copyOf().also { it[0] = 0x00 }         // 魔数近形≠信封
        assertNull(unwrapResumeDataEnvelope(nearMiss + byteArrayOf(7)))
    }

    @Test
    fun `envelope - NSData 桥字节级无损`() {
        val raw = "resumeData-blob-01".encodeToByteArray()
        // persist 径：NSData → ByteArray → wrap；consume 径：unwrap → NSData → ByteArray
        val nsRaw = raw.toNSData()
        assertContentEquals(raw, nsRaw.toByteArray())
        val revived = unwrapResumeDataEnvelope(wrapResumeDataEnvelope(nsRaw.toByteArray()))
        assertContentEquals(raw, revived)
        assertContentEquals(raw, checkNotNull(revived).toNSData().toByteArray())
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
