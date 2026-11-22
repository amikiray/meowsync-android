package io.github.aimkiray.meowsync.core.download

import io.github.aimkiray.meowsync.core.data.FakeDownloadDao
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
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

    @Test
    fun `database paths must be strict descendants while legacy names still round trip`() {
        layout.ensureDirs()
        val legacy = File(layout.rootDir, "song.mp3").apply { writeText("legacy") }
        assertEquals(legacy, layout.resolve("downloads/song.mp3"))
        assertEquals(legacy, layout.resolve(layout.relative(legacy)))
        val outside = File(filesDir, "outside.mp3").apply { writeText("keep") }
        val invalid = listOf("", "downloads", "downloads/../outside.mp3", "downloads-other/song.mp3", outside.absolutePath)
        invalid.forEach { assertNull(layout.resolve(it)) }
        assertEquals("keep", outside.readText())
    }

    @Test
    fun `symlink and missing target under symlink may not leave download root`() {
        layout.ensureDirs()
        val outside = tmp.newFolder("external")
        val sentinel = File(outside, "sentinel").apply { writeText("keep") }
        val link = File(layout.rootDir, "linked").toPath()
        try {
            java.nio.file.Files.createSymbolicLink(link, outside.toPath())
        } catch (e: java.io.IOException) {
            org.junit.Assume.assumeNoException(e)
        }
        try {
            assertNull(layout.resolve("downloads/linked/sentinel"))
            assertNull(layout.resolve("downloads/linked/missing"))
            assertTrue(runCatching { layout.relative(File(link.toFile(), "sentinel")) }.isFailure)
            assertEquals("keep", sentinel.readText())
        } finally {
            java.nio.file.Files.deleteIfExists(link)
        }
    }

    // ── 命名（§11.3 布局） ──────────────────────────────────────

    @Test
    fun `三件式命名与 part 路径`() {
        // safeName = 归一名 + '-' + sha1(trackId) 前 8 位（sha1("33894312")=934229e3…）
        assertEquals(
            File(filesDir, "downloads/33894312-934229e3.mp3"),
            layout.audioFile("33894312", "mp3"),
        )
        assertEquals(
            File(filesDir, "downloads/33894312-934229e3.flac.cover"),
            layout.coverFile("33894312", "flac"),
        )
        assertEquals(
            File(filesDir, "downloads/33894312-934229e3.m4a.lrc"),
            layout.lyricsFile("33894312", "m4a"),
        )
        assertEquals(
            File(filesDir, "downloads/.tmp/33894312-934229e3.part"),
            layout.partFile("33894312"),
        )
    }

    @Test
    fun `safeName 归一非文件名字符 + hash 后缀`() {
        // 归一 + '-' + sha1 前 8 位；不同 trackId 归一撞名也不再共享文件
        assertEquals("file_a_b_c_d-1161ec1f", layout.safeName("file_a/b:c d"))
        assertEquals("bv_BV1xx_p2-180e2a9d", layout.safeName("bv_BV1xx_p2"))
        // `.`/`..` 独占名经 hash 后缀自然脱敏（不再是裸 ".."）
        assertTrue(layout.safeName("..").startsWith("..-"))
        assertTrue(layout.safeName("..") != "..")
    }

    @Test
    fun `safeName 归一撞名的不同 trackId 产物不共享`() {
        // `file_a/b` 与 `file_a:b` 归一后同为 file_a_b——hash 后缀防共件互删
        val a = layout.safeName("file_a/b")
        val b = layout.safeName("file_a:b")
        assertTrue(a != b)
        assertTrue(a.startsWith("file_a_b-"))
        assertTrue(b.startsWith("file_a_b-"))
        assertTrue(layout.audioFile("file_a/b", "mp3") != layout.audioFile("file_a:b", "mp3"))
        assertTrue(layout.partFile("file_a/b") != layout.partFile("file_a:b"))
    }

    @Test
    fun `relative 与 resolve 往返`() {
        val f = layout.audioFile("x", "mp3")
        f.parentFile?.mkdirs()
        f.writeBytes(byteArrayOf(1))
        val rel = layout.relative(f)
        assertEquals("downloads${File.separator}${layout.safeName("x")}.mp3", rel)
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
    fun `Content-Disposition filename_x002a_ percent-decode 且优先于 filename`() {
        // percent-encoded 名——解码后取扩展名
        assertEquals(
            "flac",
            layout.audioExt(null, "attachment; filename*=UTF-8''%E4%B8%AD%E6%96%87.flac", null),
        )
        // filename* 与 filename 并存时 filename* 优先
        assertEquals(
            "ogg",
            layout.audioExt(
                null,
                "attachment; filename=\"a.mp3\"; filename*=UTF-8''b.ogg",
                null,
            ),
        )
        // token 边界：xfilename= 不算 filename——落到 URL/兜底
        assertEquals(
            "mp3",
            layout.audioExt(null, "attachment; xfilename=z.flac", null),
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

    // ── N3：ensureDirs 显式判返 ────────────────────────────────

    @Test
    fun `ensureDirs 目录已在幂等不抛（mkdirs false+exists 复核放行）`() {
        layout.ensureDirs()
        layout.ensureDirs()          // 二次调用 mkdirs 返 false 但 exists——不算失败
        assertTrue(layout.rootDir.exists())
        assertTrue(layout.tmpDir.exists())
    }

    @Test
    fun `ensureDirs 撞同名普通文件 → 抛 IOException 上抛（N3 不静默吞）`() {
        // files/downloads 路径被普通文件占坑——mkdirs 必败且 exists 复核仍不成立
        File(filesDir, "downloads").writeBytes(byteArrayOf(1))
        try {
            layout.ensureDirs()
            fail("expected IOException")
        } catch (e: java.io.IOException) {
            assertTrue(e.message!!.contains("ensureDirs failed"))
        }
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

    @Test
    fun `reapOrphanParts 跳过 protectedNames（非终态行引用的残件不清）`() {
        layout.ensureDirs()
        val now = 1_000_000_000_000L
        val stale = now - DownloadLayout.ORPHAN_MAX_AGE_MS - 1
        val live = File(layout.tmpDir, "live.part").apply {
            writeBytes(byteArrayOf(1))
            setLastModified(stale)
        }
        val liveCover = File(layout.tmpDir, "live.cover.part").apply {
            writeBytes(byteArrayOf(1))
            setLastModified(stale)
        }
        val dead = File(layout.tmpDir, "dead.part").apply {
            writeBytes(byteArrayOf(1))
            setLastModified(stale)
        }
        val removed = layout.reapOrphanParts(now, setOf("live.part", "live.cover.part"))
        assertEquals(1, removed)
        assertTrue(live.exists())
        assertTrue(liveCover.exists())
        assertFalse(dead.exists())
    }

    @Test
    fun `reapOrphanParts 清扫超龄 resume 件（iOS resumeData 孤儿件超龄清，protected 豁免）`() {
        layout.ensureDirs()
        val now = 1_000_000_000_000L
        val stale = now - DownloadLayout.ORPHAN_MAX_AGE_MS - 1
        val orphan = File(layout.tmpDir, "a.resume").apply {
            writeBytes(byteArrayOf(1))
            setLastModified(stale)
        }
        val live = File(layout.tmpDir, "b.resume").apply {
            writeBytes(byteArrayOf(1))
            setLastModified(stale)
        }
        val fresh = File(layout.tmpDir, "c.resume").apply {
            writeBytes(byteArrayOf(1))
            setLastModified(now - 1000)
        }
        val removed = layout.reapOrphanParts(now, setOf("b.resume"))
        assertEquals(1, removed)
        assertFalse(orphan.exists())
        assertTrue(live.exists())
        assertTrue(fresh.exists())
    }

    // ── N8 `.epoch` 行代际戳生命周期 ──────────────────────────

    @Test
    fun `deleteFor 删行连 epoch 戳同清（part resume 一并删）`() {
        layout.ensureDirs()
        val sweeper = DownloadArtifactSweeper(FakeDownloadDao(), layout) { 0L }
        val epoch = File(layout.tmpDir, "${layout.safeName("d1")}.epoch").apply { writeText("100") }
        layout.partFile("d1").writeBytes(byteArrayOf(1))
        layout.resumePartFile("d1").writeBytes(byteArrayOf(1))
        sweeper.deleteFor("d1", null)
        assertFalse(epoch.exists())
        assertFalse(layout.partFile("d1").exists())
        assertFalse(layout.resumePartFile("d1").exists())
    }

    @Test
    fun `reapOrphanParts 清扫超龄 epoch 件（适龄保留 protected 豁免）`() {
        layout.ensureDirs()
        val now = 1_000_000_000_000L
        val stale = now - DownloadLayout.ORPHAN_MAX_AGE_MS - 1
        val orphan = File(layout.tmpDir, "a.epoch").apply {
            writeBytes(byteArrayOf(1))
            setLastModified(stale)
        }
        val live = File(layout.tmpDir, "b.epoch").apply {
            writeBytes(byteArrayOf(1))
            setLastModified(stale)
        }
        val fresh = File(layout.tmpDir, "c.epoch").apply {
            writeBytes(byteArrayOf(1))
            setLastModified(now - 1000)
        }
        val removed = layout.reapOrphanParts(now, setOf("b.epoch"))
        assertEquals(1, removed)
        assertFalse(orphan.exists())
        assertTrue(live.exists())
        assertTrue(fresh.exists())
    }

    // ── U4 `.src` 血缘标签件生命周期（对照 .epoch 用例）──────────────

    @Test
    fun `deleteFor 删行连 src 血缘标签同清（part 一并删）`() {
        layout.ensureDirs()
        val sweeper = DownloadArtifactSweeper(FakeDownloadDao(), layout) { 0L }
        layout.srcFile("s1").writeBytes("art:AAA".toByteArray())
        layout.partFile("s1").writeBytes(byteArrayOf(1))
        sweeper.deleteFor("s1", null)
        assertFalse(layout.srcFile("s1").exists())
        assertFalse(layout.partFile("s1").exists())
    }

    @Test
    fun `reapOrphanParts 清扫超龄 src 件（适龄保留 protected 豁免）`() {
        layout.ensureDirs()
        val now = 1_000_000_000_000L
        val stale = now - DownloadLayout.ORPHAN_MAX_AGE_MS - 1
        val orphan = File(layout.tmpDir, "a.src").apply {
            writeBytes(byteArrayOf(1))
            setLastModified(stale)
        }
        val live = File(layout.tmpDir, "b.src").apply {
            writeBytes(byteArrayOf(1))
            setLastModified(stale)
        }
        val fresh = File(layout.tmpDir, "c.src").apply {
            writeBytes(byteArrayOf(1))
            setLastModified(now - 1000)
        }
        val removed = layout.reapOrphanParts(now, setOf("b.src"))
        assertEquals(1, removed)
        assertFalse(orphan.exists())
        assertTrue(live.exists())
        assertTrue(fresh.exists())
    }

    @Test
    fun `artifactFiles 按 safeName 前缀扫到已落位三件`() {
        layout.ensureDirs()
        layout.rootDir.mkdirs()
        val audio = layout.audioFile("art", "mp3").apply { writeBytes(byteArrayOf(1)) }
        val cover = layout.coverFile("art", "mp3").apply { writeBytes(byteArrayOf(1)) }
        val lrc = layout.lyricsFile("art", "mp3").apply { writeBytes(byteArrayOf(1)) }
        File(layout.rootDir, "other-00000000.mp3").apply { writeBytes(byteArrayOf(1)) }
        val found = layout.artifactFiles("art")
        assertEquals(3, found.size)
        assertTrue(audio in found && cover in found && lrc in found)
        // 他曲工件不被本曲前缀扫到
        assertTrue(found.none { it.name == "other-00000000.mp3" })
        assertTrue("other-00000000.mp3" !in layout.artifactFiles("other").map { it.name })
    }
}
