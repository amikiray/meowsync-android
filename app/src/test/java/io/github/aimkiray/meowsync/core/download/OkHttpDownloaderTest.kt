package io.github.aimkiray.meowsync.core.download

import java.io.File
import java.io.IOException
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** §11.3 OkHttp 执行体：Range 续传（206 续写 / 200 重写 / 416 重试）、进度回调、错误透传 */
class OkHttpDownloaderTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var server: MockWebServer
    private lateinit var downloader: OkHttpDownloader
    private lateinit var part: File
    private lateinit var lineage: DownloadLineage

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        downloader = OkHttpDownloader(OkHttpClient())
        part = File(tmp.newFolder("dl"), "t.part")
        lineage = DownloadLineage(File(part.parentFile, "t.src"), "fixture")
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun body(size: Int, fill: Byte = 1): Buffer =
        Buffer().write(ByteArray(size) { fill })

    private fun url(path: String) = server.url(path).toString()

    private fun seedPrefix() {
        part.writeBytes(ByteArray(100) { 7 })
        lineage.record("\"v1\"", 150L)
    }

    private suspend fun resume(onStart: suspend (Long?, Long?) -> Unit = { _, _ -> }) =
        downloader.downloadWithLineage(url("/a.mp3"), part, lineage, onStart, { _, _ -> })

    @Test
    fun `200 全量写盘 + 元数据带出`() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "audio/mpeg")
                .setHeader("Content-Disposition", "attachment; filename=\"s.flac\"")
                .setBody(body(5000)),
        )
        val progress = mutableListOf<Pair<Long, Long?>>()
        val r = downloader.download(url("/a.mp3"), part) { b, t -> progress += b to t }
        assertEquals(5000L, r.bytes)
        assertEquals(5000L, r.totalBytes)
        assertEquals("audio/mpeg", r.contentType)
        assertEquals("attachment; filename=\"s.flac\"", r.contentDisposition)
        assertEquals(5000, part.length())
        assertTrue(progress.isNotEmpty())
        assertEquals(5000L to 5000L, progress.last())
    }

    @Test
    fun `206 续传：发 Range 头 + 追加写 + total 含前缀`() = runTest {
        seedPrefix()
        server.enqueue(
            MockResponse()
                .setResponseCode(206).setHeader("ETag", "\"v1\"")
                .setHeader("Content-Range", "bytes 100-149/150")
                .setBody(body(50, 2)),
        )
        val r = resume()
        val recorded = server.takeRequest()
        assertEquals("\"v1\"", recorded.getHeader("If-Range"))
        assertEquals("bytes=100-", recorded.getHeader("Range"))
        assertEquals(150L, r.bytes)
        assertEquals(150L, r.totalBytes)
        assertEquals(150, part.length())
        // 前缀字节保留、追加字节在后
        val data = part.readBytes()
        assertEquals(7.toByte(), data[0])
        assertEquals(2.toByte(), data[149])
    }

    @Test
    fun `206 起始偏移与 resumeFrom 错位 → 清档整下`() = runTest {
        seedPrefix()
        // 服务端回 206 但 Content-Range 从 50 起——错位续传不可信
        server.enqueue(
            MockResponse()
                .setResponseCode(206).setHeader("ETag", "\"v1\"")
                .setHeader("Content-Range", "bytes 50-149/150")
                .setBody(body(50, 2)),
        )
        server.enqueue(MockResponse().setResponseCode(200).setBody(body(30, 3)))
        val r = resume()
        assertEquals("bytes=100-", server.takeRequest().getHeader("Range"))
        assertNull(server.takeRequest().getHeader("Range"))   // 重试无 Range
        assertEquals(30L, r.bytes)
        assertEquals(30, part.length())
        assertArrayEquals(ByteArray(30) { 3 }, part.readBytes())
    }

    @Test
    fun `206 缺 Content-Range 头 → 按错位处理清档整下`() = runTest {
        seedPrefix()
        server.enqueue(MockResponse().setResponseCode(206).setHeader("ETag", "\"v1\"").setBody(body(50, 2)))
        server.enqueue(MockResponse().setResponseCode(200).setBody(body(10, 4)))
        val r = resume()
        assertEquals("bytes=100-", server.takeRequest().getHeader("Range"))
        assertNull(server.takeRequest().getHeader("Range"))   // 重试无 Range
        assertEquals(10L, r.bytes)
        assertArrayEquals(ByteArray(10) { 4 }, part.readBytes())
    }

    @Test
    fun `206 无 Range 请求却收到（起点非 0）→ 清档整下`() = runTest {
        // N-d：无 .part（resumeFrom=0）不发 Range；服务端惯性回 206 且
        // Content-Range 起点非 0——该响应只是资源后缀段，错信即截断数据，
        // 按错位处理重发一次（重试仍无 Range）
        server.enqueue(
            MockResponse()
                .setResponseCode(206)
                .setHeader("Content-Range", "bytes 50-99/100")
                .setBody(body(50, 2)),
        )
        server.enqueue(MockResponse().setResponseCode(200).setBody(body(20, 5)))
        val r = downloader.download(url("/a.mp3"), part)
        assertNull(server.takeRequest().getHeader("Range"))   // 首发无 Range
        assertNull(server.takeRequest().getHeader("Range"))   // 重试亦无
        assertEquals(20L, r.bytes)
        assertArrayEquals(ByteArray(20) { 5 }, part.readBytes())
    }

    @Test
    fun `206 无 Range 请求但起点为 0 → 合法全量写`() = runTest {
        // N-d 对偶钉：resumeFrom==0 时 Content-Range 起点 0 即等价全量——
        // 不误判错位（append=false 截断写、total=Content-Length）
        server.enqueue(
            MockResponse()
                .setResponseCode(206)
                .setHeader("Content-Range", "bytes 0-99/100")
                .setBody(body(100, 6)),
        )
        val r = downloader.download(url("/a.mp3"), part)
        assertNull(server.takeRequest().getHeader("Range"))
        assertEquals(100L, r.bytes)
        assertEquals(100L, r.totalBytes)
        assertArrayEquals(ByteArray(100) { 6 }, part.readBytes())
    }

    @Test
    fun `Range 请求回 200 → 截断重写`() = runTest {
        seedPrefix()
        server.enqueue(MockResponse().setResponseCode(200).setBody(body(30, 3)))
        val r = resume()
        assertEquals("bytes=100-", server.takeRequest().getHeader("Range"))
        assertEquals(30L, r.bytes)
        assertEquals(30, part.length())
        assertArrayEquals(ByteArray(30) { 3 }, part.readBytes())
    }

    @Test
    fun `416 → 清档无 Range 重试一次`() = runTest {
        seedPrefix()
        server.enqueue(MockResponse().setResponseCode(416))
        server.enqueue(MockResponse().setResponseCode(200).setBody(body(10, 4)))
        val r = resume()
        assertEquals("bytes=100-", server.takeRequest().getHeader("Range"))
        assertNull(server.takeRequest().getHeader("Range"))   // 重试无 Range
        assertEquals(10L, r.bytes)
        assertEquals(10, part.length())
    }

    @Test
    fun `changed content at same URL or incomplete or contradictory range is never appended`() = runTest {
        for ((range, etag, size) in listOf(
            Triple("bytes 100-149/150", "\"v2\"", 50),
            Triple("bytes 100-149/200", "\"v1\"", 50),
            Triple("bytes 100-149/150", "\"v1\"", 49),
            Triple("bytes 100-149/151", "\"v1\"", 50),
        )) {
            seedPrefix()
            server.enqueue(MockResponse().setResponseCode(206).setHeader("Content-Range", range)
                .setHeader("ETag", etag).setBody(body(size)))
            server.enqueue(MockResponse().setBody(body(30, 3)))
            assertEquals(30L, resume().bytes)
            assertEquals("\"v1\"", server.takeRequest().getHeader("If-Range"))
            assertNull(server.takeRequest().getHeader("Range"))
            assertArrayEquals(ByteArray(30) { 3 }, part.readBytes())
        }
    }

    @Test
    fun `interrupted strong response keeps only its verified prefix and resumes it`() = runTest {
        val total = 256 * 1024
        server.enqueue(MockResponse().setHeader("ETag", "\"v1\"").setBody(body(total, 7))
            .setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY))
        try {
            resume()
            fail("truncated response accepted")
        } catch (_: IOException) { }
        assertNull(server.takeRequest().getHeader("Range"))
        val offset = part.length()
        assertTrue(offset in 1L until total.toLong())
        assertEquals(ResumeValidator("\"v1\"", total.toLong()), lineage.read())
        server.enqueue(MockResponse().setResponseCode(206).setHeader("ETag", "\"v1\"")
            .setHeader("Content-Range", "bytes $offset-${total - 1}/$total")
            .setBody(body(total - offset.toInt(), 7)))
        assertEquals(total.toLong(), resume().bytes)
        assertEquals("bytes=$offset-", server.takeRequest().getHeader("Range"))
        assertArrayEquals(ByteArray(total) { 7 }, part.readBytes())
    }

    @Test
    fun `404 preserves status code without the server reason phrase`() = runTest {
        server.enqueue(MockResponse().setStatus("HTTP/1.1 404 SERVER_REASON_MARK"))
        try {
            downloader.download(url("/a.mp3"), part)
            fail("expected HttpFailure")
        } catch (e: OkHttpDownloader.HttpFailure) {
            assertEquals(404, e.code)
            assertEquals("HTTP 404: unexpected response status", e.message)
        }
    }

    @Test
    fun `onStart 抛异常即中止（存储门挂点）`() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody(body(100)))
        try {
            downloader.download(
                url("/a.mp3"), part,
                onStart = { _, _ -> throw IllegalStateException("full") },
            )
            fail("expected abort")
        } catch (e: IllegalStateException) {
            assertEquals("full", e.message)
        }
        assertEquals(0, part.length())
    }

    @Test
    fun `chunked 响应 totalBytes=null`() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setChunkedBody("abcabcabc", 3))
        val r = downloader.download(url("/a.mp3"), part)
        assertEquals(9L, r.bytes)
        assertNull(r.totalBytes)
    }

    // ── D4：onStart 第二参 = 尚需写入字节（续传余量） ──────────────

    @Test
    fun `D4 206 续传 onStart 报（总长含前缀, 余量 Content-Length）`() = runTest {
        seedPrefix()
        server.enqueue(
            MockResponse()
                .setResponseCode(206).setHeader("ETag", "\"v1\"")
                .setHeader("Content-Range", "bytes 100-149/150")
                .setBody(body(50, 2)),
        )
        var sawTotal: Long? = null
        var sawRemaining: Long? = null
        resume { t, r -> sawTotal = t; sawRemaining = r }
        assertEquals(150L, sawTotal)        // 资源全长（含盘上 100 前缀）
        assertEquals(50L, sawRemaining)     // 尚需写入仅本次余量
    }

    @Test
    fun `D4 200 全量 onStart remaining=contentLength（无 prefix 扣减）`() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody(body(5000)))
        var sawTotal: Long? = null
        var sawRemaining: Long? = null
        downloader.download(
            url("/a.mp3"), part,
            onStart = { t, r -> sawTotal = t; sawRemaining = r },
        )
        assertEquals(5000L, sawTotal)
        assertEquals(5000L, sawRemaining)
    }

    // ── D8：x-ms-auth 标记提取 ──────────────────────────────────

    @Test
    fun `D8 401+x-ms-auth required → HttpFailure authMarked=true`() = runTest {
        server.enqueue(
            MockResponse().setResponseCode(401).addHeader("x-ms-auth", "required"),
        )
        try {
            downloader.download(url("/a.mp3"), part)
            fail("expected HttpFailure")
        } catch (e: OkHttpDownloader.HttpFailure) {
            assertEquals(401, e.code)
            assertTrue(e.authMarked)
        }
    }

    @Test
    fun `D8 裸 401（无 x-ms-auth 头）→ authMarked=false`() = runTest {
        server.enqueue(MockResponse().setResponseCode(401))
        try {
            downloader.download(url("/a.mp3"), part)
            fail("expected HttpFailure")
        } catch (e: OkHttpDownloader.HttpFailure) {
            assertEquals(401, e.code)
            assertFalse(e.authMarked)
        }
    }
}
