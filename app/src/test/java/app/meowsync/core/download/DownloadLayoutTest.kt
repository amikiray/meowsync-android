package app.meowsync.core.download

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** §11.3 文件命名/ext 推导 + §11.4 StatFs 门与孤儿 .part 清理 */
class DownloadLayoutTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var filesDir: File
    private lateinit var layout: DownloadLayout

    @Before
    fun setUp() {
        filesDir = tmp.newFolder("files")
        layout = DownloadLayout(filesDir) { Long.MAX_VALUE }
    }

    // ── 命名（§11.3 布局） ──────────────────────────────────────

    @Test
    fun `三件式命名与 part 路径`() {
        assertEquals(File(filesDir, "downloads/33894312.mp3"), layout.audioFile("33894312", "mp3"))
        assertEquals(File(filesDir, "downloads/33894312.flac.cover"), layout.coverFile("33894312", "flac"))
        assertEquals(File(filesDir, "downloads/33894312.m4a.lrc"), layout.lyricsFile("33894312", "m4a"))
        assertEquals(File(filesDir, "downloads/.tmp/33894312.part"), layout.partFile("33894312"))
    }

    @Test
    fun `safeName 归一非文件名字符`() {
        assertEquals("file_a_b_c_d", layout.safeName("file_a/b:c d"))
        assertEquals("bv_BV1xx_p2", layout.safeName("bv_BV1xx_p2"))
        // `..`/`.` 独占名防相对路径穿越
        assertEquals("_..", layout.safeName(".."))
    }

    @Test
    fun `relative 与 resolve 往返`() {
        val f = layout.audioFile("x", "mp3")
        f.parentFile?.mkdirs()
        f.writeBytes(byteArrayOf(1))
        val rel = layout.relative(f)
        assertEquals("downloads${File.separator}x.mp3", rel)
        assertEquals(f, layout.resolve(rel))
    }

    // ── ext 推导（§11.3：header → url → mp3 兜底） ─────────────

    @Test
    fun `Content-Disposition filename 优先`() {
        assertEquals(
            "flac",
            layout.audioExt("application/octet-stream", "attachment; filename=\"a.flac\"", "http://x/y.mp3"),
        )
        assertEquals(
            "m4a",
            layout.audioExt(null, "attachment; filename*=UTF-8''b.m4a", null),
        )
    }

    @Test
    fun `Content-Type 映射`() {
        assertEquals("mp3", layout.audioExt("audio/mpeg", null, null))
        assertEquals("mp3", layout.audioExt("audio/mpeg; charset=binary", null, null))
        assertEquals("flac", layout.audioExt("audio/x-flac", null, null))
        assertEquals("m4a", layout.audioExt("audio/mp4", null, null))
        assertEquals("webm", layout.audioExt("audio/webm", null, null))
    }

    @Test
    fun `URL 尾缀与兜底`() {
        assertEquals("m4s", layout.audioExt(null, null, "http://cdn/x/a.m4s?sig=1"))
        // vault/proxy 无扩展名 → mp3
        assertEquals("mp3", layout.audioExt(null, null, "http://h/audio-proxy/t/abcDEF"))
        assertEquals("mp3", layout.audioExt("application/octet-stream", null, null))
        assertEquals("mp3", layout.audioExt(null, null, null))
        // 非法尾缀字符（>5 位/符号）不吃
        assertEquals("mp3", layout.audioExt(null, null, "http://h/a.toolongext"))
    }

    // ── §11.4 存储门 ───────────────────────────────────────────

    @Test
    fun `hasEnoughSpace 判定`() {
        // 预期未知 → 放行
        assertTrue(DownloadLayout.hasEnoughSpace(0, null))
        // 恰好 expected + 64MB → 够
        assertTrue(
            DownloadLayout.hasEnoughSpace(
                100L + DownloadLayout.MIN_FREE_MARGIN,
                100L,
            ),
        )
        // 少 1 字节 → 不足
        assertFalse(
            DownloadLayout.hasEnoughSpace(
                100L + DownloadLayout.MIN_FREE_MARGIN - 1,
                100L,
            ),
        )
    }

    @Test
    fun `hasSpaceFor 走注入的空间读口`() {
        val tight = DownloadLayout(filesDir) { DownloadLayout.MIN_FREE_MARGIN - 1 }
        assertFalse(tight.hasSpaceFor(1))
        assertTrue(tight.hasSpaceFor(null))   // 未知仍放行
    }

    // ── §11.4 孤儿 .part 清理（>24h） ──────────────────────────

    @Test
    fun `reapOrphanParts 只删超龄 part`() {
        layout.ensureDirs()
        val now = 1_000_000_000_000L
        val old = File(layout.tmpDir, "a.part").apply {
            writeBytes(byteArrayOf(1))
            setLastModified(now - DownloadLayout.ORPHAN_MAX_AGE_MS - 1)
        }
        val fresh = File(layout.tmpDir, "b.part").apply {
            writeBytes(byteArrayOf(1))
            setLastModified(now - 1000)
        }
        val other = File(layout.tmpDir, "c.keep").apply { writeBytes(byteArrayOf(1)) }
        val removed = layout.reapOrphanParts(now)
        assertEquals(1, removed)
        assertFalse(old.exists())
        assertTrue(fresh.exists())
        assertTrue(other.exists())
    }
}
