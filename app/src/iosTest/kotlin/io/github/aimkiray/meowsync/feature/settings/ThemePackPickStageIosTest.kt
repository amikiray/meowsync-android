@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package io.github.aimkiray.meowsync.feature.settings

import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import okio.FileSystem
import okio.Path
import okio.Path.Companion.toPath
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSURL

/**
 * `stagePickedFile`（iOS picker 暂存拷贝件）行为面钉测——与 android
 * `SettingsPlatform.android.kt` 同名件契约逐条对拍：
 *
 * - 整拷：小文件字节级往返无损（`NSFileHandle` 分块读 + okio 写）；
 * - 截断保留残件：超 `maxBytes` 按块粒度截——写满触发块即停（残件
 *   ≤ maxBytes+chunk，喂给 parser 判 `OVERSIZE`，不建第二套错误通道）；
 * - 源打不开（句柄 null）：不建文件直接返回——回调缺席件归 store `IO`；
 * - dest 父目录未建：`createDirectories` 兜底建链。
 *
 * 本机文件 URL 无 security-scope 需求（start/stop 由调用方 ThemePackPickSession
 * 在回调沿管理），故直测拷贝件本身。`NSTemporaryDirectory` 工件每测即焚。
 */
class ThemePackPickStageIosTest {

    private val fs = FileSystem.SYSTEM
    private val workDir =
        "${NSTemporaryDirectory()}themepack-pick-${Random.nextInt(Int.MAX_VALUE)}".toPath()

    @AfterTest
    fun tearDown() = runCatching { fs.deleteRecursively(workDir) }.let { }

    @Test
    fun `整拷 - 小文件字节级往返无损`() {
        val src = writeSrc("src.bin", Random.nextBytes(4097))
        val dest = workDir / "pick-a1b2.zip"
        stagePickedFile(src.fileUrl(), dest)
        assertTrue(fs.exists(dest))
        assertContentEquals(readAll(src), readAll(dest))
    }

    @Test
    fun `截断 - 超帽按块粒度截停保留残件`() {
        // src=100B、chunk=16、max=40：写 3 块(48B)后 total=48>40 → 停；
        // 残件恰为前 48B——截断语义 = 写满触发块即停（android 同口径）
        val src = writeSrc("big.bin", Random.nextBytes(100))
        val dest = workDir / "pick-c3d4.zip"
        stagePickedFile(src.fileUrl(), dest, maxBytes = 40, chunkBytes = 16)
        assertTrue(fs.exists(dest))
        assertEquals(48L, fs.metadata(dest).size)
        assertContentEquals(readAll(src).copyOfRange(0, 48), readAll(dest))
    }

    @Test
    fun `界内不截 - 恰好不超帽写全量`() {
        val src = writeSrc("fit.bin", Random.nextBytes(32))
        val dest = workDir / "pick-e5f6.zip"
        stagePickedFile(src.fileUrl(), dest, maxBytes = 40, chunkBytes = 16)
        assertEquals(32L, fs.metadata(dest).size)
        assertContentEquals(readAll(src), readAll(dest))
    }

    @Test
    fun `源缺席 - 句柄 null 不建文件归 IO`() {
        val missing = NSURL.fileURLWithPath((workDir / "nope.bin").toString())
        val dest = workDir / "pick-g7h8.zip"
        stagePickedFile(missing, dest)
        assertFalse(fs.exists(dest))
    }

    @Test
    fun `父目录 - 未建父链自动建`() {
        val src = writeSrc("d.bin", Random.nextBytes(8))
        val dest = workDir / "deep" / "nested" / "pick-i9j0.zip"
        stagePickedFile(src.fileUrl(), dest)
        assertTrue(fs.exists(dest))
        assertContentEquals(readAll(src), readAll(dest))
    }

    @Test
    fun `取消拷贝 - 立即删除暂存残件并重抛 CancellationException`() {
        val src = writeSrc("cancel.bin", Random.nextBytes(128))
        val dest = workDir / "pick-cancel.zip"
        var checks = 0
        assertFailsWith<CancellationException> {
            stagePickedFile(
                src.fileUrl(),
                dest,
                maxBytes = 1024,
                chunkBytes = 16,
                isCancelled = { ++checks >= 3 },
            )
        }
        assertFalse(fs.exists(dest))
    }

    private fun writeSrc(name: String, bytes: ByteArray): Path {
        val path = workDir / name
        fs.createDirectories(workDir)
        fs.write(path) { write(bytes) }
        return path
    }

    private fun Path.fileUrl(): NSURL = NSURL.fileURLWithPath(toString())

    private fun readAll(path: Path): ByteArray = fs.read(path) { readByteArray() }
}
