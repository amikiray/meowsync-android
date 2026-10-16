package io.github.aimkiray.meowsync.core.themepack

import kotlin.random.Random
import okio.Buffer
import okio.ByteString
import okio.ByteString.Companion.encodeUtf8
import okio.ByteString.Companion.toByteString
import okio.FileSystem
import okio.Path

/**
 * §9.1 zip 夹具构造器——手写 STORED（不压缩）合法 zip 字节
 *（local header + central directory + EOCD），确定性输出。
 *
 * **版权红线**：不复制任何样本 zip/png 进仓——config_rule 键名是事实数据，
 * 色值用合成/规格走查常量，图片字节全是程序生成占位（parser 不验魔数）。
 *
 * FS 选型说明（规格 §9 偏离记录）：`okio-fakefilesystem` 不在依赖面且任务约束
 * 「不新增依赖」——FakeFileSystem 3.10+ 虽实现了 `openReadOnly`（openZip 的
 * 随机读底座），但夹具统一改用 `FileSystem.SYSTEM` + `SYSTEM_TEMPORARY_DIRECTORY`
 * 真临时文件，Android/iOS 双侧同路径可跑。
 */
object TestZipBuilder {

    /** name → 文件字节；目录条用 `name/` 尾斜杠 + 空 ByteString 表达 */
    fun zip(vararg entries: Pair<String, ByteString>): ByteString {
        val out = Buffer()
        val central = Buffer()
        for ((name, data) in entries) {
            val nameBytes = name.encodeToByteArray()
            val crc = crc32(data)
            val localOffset = out.size
            // ── local file header（STORED：compressed==size） ──
            out.le32(0x04034B50)
            out.le16(20)                    // version needed
            out.le16(0)                     // flags
            out.le16(0)                     // method = STORED
            out.le16(0x7C00); out.le16(0x0021)  // dos time/date（固定合法值）
            out.le32(crc)
            out.le32(data.size.toLong()); out.le32(data.size.toLong())
            out.le16(nameBytes.size); out.le16(0)
            out.write(nameBytes)
            out.write(data)
            // ── central directory header ──
            central.le32(0x02014B50)
            central.le16(20); central.le16(20)  // made by / needed
            central.le16(0); central.le16(0)    // flags / method
            central.le16(0x7C00); central.le16(0x0021)
            central.le32(crc)
            central.le32(data.size.toLong()); central.le32(data.size.toLong())
            central.le16(nameBytes.size); central.le16(0); central.le16(0)
            central.le16(0); central.le16(0); central.le32(0)  // disk/intAttr/extAttr
            central.le32(localOffset)
            central.write(nameBytes)
        }
        val cdOffset = out.size
        val cdSize = central.size
        out.write(central, cdSize)
        // ── EOCD ──
        out.le32(0x06054B50)
        out.le16(0); out.le16(0)
        out.le16(entries.size); out.le16(entries.size)
        out.le32(cdSize); out.le32(cdOffset)
        out.le16(0)
        return out.readByteString()
    }

    /** `"k=v\n"` join（§9.1 签名） */
    fun configTxt(vararg kv: Pair<String, String>): ByteString =
        kv.joinToString("\n") { "${it.first}=${it.second}" }.encodeUtf8()

    /** 嵌套包便捷件：外层 zip 仅含 `skin.zip`（内层 = config + 指定 entry 集） */
    fun qqPack(
        config: ByteString,
        innerEntries: Map<String, ByteString> = emptyMap(),
    ): ByteString {
        val inner = zip(
            *arrayOf("config_rule.txt" to config) +
                innerEntries.entries.map { it.key to it.value },
        )
        return zip("skin.zip" to inner)
    }

    // ── 内部 ──

    private fun Buffer.le16(v: Int) {
        writeByte(v and 0xFF); writeByte((v ushr 8) and 0xFF)
    }

    private fun Buffer.le32(v: Long) {
        le16((v and 0xFFFF).toInt()); le16(((v ushr 16) and 0xFFFF).toInt())
    }

    /** 表驱动 CRC32（poly 0xEDB88320）——大件夹具也用得起 */
    private val CRC_TABLE by lazy {
        IntArray(256) { i ->
            var c = i
            repeat(8) { c = if (c and 1 != 0) (c ushr 1) xor 0xEDB88320.toInt() else c ushr 1 }
            c
        }
    }

    private fun crc32(data: ByteString): Long {
        var crc = -1 // 0xFFFFFFFF
        val bytes = data.toByteArray()
        for (b in bytes) {
            crc = CRC_TABLE[(crc xor b.toInt()) and 0xFF] xor (crc ushr 8)
        }
        return (crc xor -1).toLong() and 0xFFFFFFFFL
    }
}

/** 测试工作根：`$TMP/meowsync-themepack-test/<tag>-<rand>`（用例自理 deleteRecursively） */
internal fun newTempDir(tag: String): Path {
    val dir = FileSystem.SYSTEM_TEMPORARY_DIRECTORY /
        "meowsync-themepack-test" / "$tag-${Random.nextBytes(4).toByteString().hex()}"
    FileSystem.SYSTEM.createDirectories(dir)
    return dir
}

internal fun Path.writeBytes(fs: FileSystem, bytes: ByteString): Path {
    fs.write(this) { write(bytes) }
    return this
}
