package app.meowsync.core.download

import java.io.File
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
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

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        downloader = OkHttpDownloader(OkHttpClient())
        part = File(tmp.newFolder("dl"), "t.part")
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun body(size: Int, fill: Byte = 1): Buffer =
        Buffer().write(ByteArray(size) { fill })

    private fun url(path: String) = server.url(path).toString()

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
        part.writeBytes(ByteArray(100) { 7 })
        server.enqueue(
            MockResponse()
                .setResponseCode(206)
                .setHeader("Content-Range", "bytes 100-149/150")
                .setBody(body(50, 2)),
        )
        val r = downloader.download(url("/a.mp3"), part)
        val recorded = server.takeRequest()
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
        part.writeBytes(ByteArray(100) { 7 })
        // 服务端回 206 但 Content-Range 从 50 起——错位续传不可信
        server.enqueue(
            MockResponse()
                .setResponseCode(206)
                .setHeader("Content-Range", "bytes 50-149/150")
                .setBody(body(50, 2)),
        )
        server.enqueue(MockResponse().setResponseCode(200).setBody(body(30, 3)))
        val r = downloader.download(url("/a.mp3"), part)
        assertEquals("bytes=100-", server.takeRequest().getHeader("Range"))
        assertNull(server.takeRequest().getHeader("Range"))   // 重试无 Range
        assertEquals(30L, r.bytes)
        assertEquals(30, part.length())
        assertArrayEquals(ByteArray(30) { 3 }, part.readBytes())
    }

    @Test
    fun `206 缺 Content-Range 头 → 按错位处理清档整下`() = runTest {
        part.writeBytes(ByteArray(100) { 7 })
        server.enqueue(MockResponse().setResponseCode(206).setBody(body(50, 2)))
        server.enqueue(MockResponse().setResponseCode(200).setBody(body(10, 4)))
        val r = downloader.download(url("/a.mp3"), part)
        assertEquals("bytes=100-", server.takeRequest().getHeader("Range"))
        assertNull(server.takeRequest().getHeader("Range"))   // 重试无 Range
        assertEquals(10L, r.bytes)
        assertArrayEquals(ByteArray(10) { 4 }, part.readBytes())
    }

    @Test
    fun `Range 请求回 200 → 截断重写`() = runTest {
        part.writeBytes(ByteArray(100) { 7 })
        server.enqueue(MockResponse().setResponseCode(200).setBody(body(30, 3)))
        val r = downloader.download(url("/a.mp3"), part)
        assertEquals("bytes=100-", server.takeRequest().getHeader("Range"))
        assertEquals(30L, r.bytes)
        assertEquals(30, part.length())
        assertArrayEquals(ByteArray(30) { 3 }, part.readBytes())
    }

    @Test
    fun `416 → 清档无 Range 重试一次`() = runTest {
        part.writeBytes(ByteArray(100) { 7 })
        server.enqueue(MockResponse().setResponseCode(416))
        server.enqueue(MockResponse().setResponseCode(200).setBody(body(10, 4)))
        val r = downloader.download(url("/a.mp3"), part)
        assertEquals("bytes=100-", server.takeRequest().getHeader("Range"))
        assertNull(server.takeRequest().getHeader("Range"))   // 重试无 Range
        assertEquals(10L, r.bytes)
        assertEquals(10, part.length())
    }

    @Test
    fun `404 → HttpFailure(code=404)`() = runTest {
        server.enqueue(MockResponse().setResponseCode(404))
        try {
            downloader.download(url("/a.mp3"), part)
            fail("expected HttpFailure")
        } catch (e: OkHttpDownloader.HttpFailure) {
            assertEquals(404, e.code)
        }
    }

    @Test
    fun `onStart 抛异常即中止（存储门挂点）`() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody(body(100)))
        try {
            downloader.download(url("/a.mp3"), part, onStart = { throw IllegalStateException("full") })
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
}
