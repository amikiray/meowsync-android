@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package io.github.aimkiray.meowsync.core.download

import io.github.aimkiray.meowsync.core.util.iosNsLog
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.readBytes
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.usePinned
import okio.BufferedSink
import okio.FileSystem
import okio.Path
import platform.Foundation.NSData
import platform.Foundation.NSLock
import platform.Foundation.dataWithBytes

// ── 工件命名与持久化（自 `IosUrlSessionDownloadTransport` companion/私有
//    成员逐字平移——唯一差异为可见性与 `persistResumeData` 的 stateLock
//    入参化；命名规范、信封格式、原子写序、消费即删语义一字未改）──

/** .part 落盘字节数（缺件=0——对齐 `File.length()` 缺件 0 语义） */
internal fun PlatformFile.size(): Long =
    FileSystem.SYSTEM.metadataOrNull(path)?.size ?: 0L

internal fun closeQuietly(s: BufferedSink?) {
    if (s != null) runCatching { s.close() }
}

/**
 * download task 暂存点名件：`<part 名去 .part>.staged.part`——`.part`
 * 后缀命中 `reapOrphanParts` 清扫口径；目录归 `stagedPathFor` 拼合。
 */
internal fun stagedSiblingFileName(partFileName: String): String =
    partFileName.removeSuffix(".part") + ".staged.part"

/**
 * N1 resumeData 暂存点名件：`<part 名去 .part>.resume`——与
 * `DownloadLayout.resumePartFile(trackId)` 同规范；目录归 `resumePathFor` 拼合。
 */
internal fun resumeSiblingFileName(partFileName: String): String =
    partFileName.removeSuffix(".part") + ".resume"

/**
 * download task 暂存点名：`<part 名去 .part>.staged.part`——同目录、
 * `.part` 后缀命中 `reapOrphanParts` 清扫口径（记档：它不在引擎
 * `protectedNames` 集合内——中止残留暂存件按孤儿 .part 超龄清，
 * P5a 后台会话启用后同样适用）。
 */
internal fun stagedPathFor(partFile: PlatformFile): Path {
    val parent = requireNotNull(partFile.getParentFile()) {
        "partFile 无父目录: ${partFile.getAbsolutePath()}"
    }
    return parent.path / stagedSiblingFileName(partFile.getName())
}

/**
 * N1 resumeData 暂存点名：`<part 名去 .part>.resume`——与
 * `DownloadLayout.resumePartFile(trackId)` 同规范同目录
 *（`<safe>=<part 名去 .part>=safeName`）。`.resume` 已在
 * `reapOrphanParts` 清扫面内（孤儿超龄清），非终态行同名件受
 * `protectedNames` 保护；行删除经 `deleteArtifacts` 同清。
 */
internal fun resumePathFor(partFile: PlatformFile): Path {
    val parent = requireNotNull(partFile.getParentFile()) {
        "partFile 无父目录: ${partFile.getAbsolutePath()}"
    }
    return parent.path / resumeSiblingFileName(partFile.getName())
}

/**
 * S1b：`.resume` 信封魔数——净荷轨 resumeData 落盘体前缀。消费侧凭
 * 此前缀自证「产自零凭据请求」；旧版无信封件按死信整下（防凭据态
 * 翻空后把含凭据的内嵌旧请求喂回自动跟跳的 daemon）。
 */
private val S1B_RESUME_MAGIC = "S1b\u0001".encodeToByteArray()

/** S1b `.resume` 落盘信封编码：魔数前缀 + resumeData 裸载荷。 */
internal fun wrapResumeDataEnvelope(payload: ByteArray): ByteArray = S1B_RESUME_MAGIC + payload

/**
 * S1b `.resume` 信封门解码：只收带 [S1B_RESUME_MAGIC] 前缀的件（本版净荷轨
 * 所产，内嵌原始请求保证零凭据）。载荷不超魔数长（空壳）或无信封（旧版
 * 凭据态残留——内嵌请求可能曾注入会话凭据，凭据态翻空后裸消费会喂回
 * 自动跟跳的 daemon）一律 → null 死信，调用点按无件整下兜底。
 */
internal fun unwrapResumeDataEnvelope(payload: ByteArray): ByteArray? {
    if (payload.size <= S1B_RESUME_MAGIC.size) return null
    if (!payload.copyOfRange(0, S1B_RESUME_MAGIC.size).contentEquals(S1B_RESUME_MAGIC)) {
        // S1b：无信封=旧版凭据态残留——不喂 daemon，死信清除
        iosNsLog("DLTransport: .resume 无 S1b 信封（旧版凭据态残留）——死信清除整下")
        return null
    }
    return payload.copyOfRange(S1B_RESUME_MAGIC.size, payload.size)
}

// ── N1 resumeData 持久化（downloadTask 路径 byte 级续传）──

/**
 * resumeData → `.tmp/<safe>.resume` 原子写（`.wip`→atomicMove——半成品
 * 不充当有效续传凭据）。供两处捕获径共用：`cancelByProducingResumeData`
 * 回调（线程不定）与 `didCompleteWithError` userInfo。失败仅留痕
 * ——delegate/ObjC 回调内 Throwable 逸出=crash，按整下兜底。
 * S1b：落盘体加 [S1B_RESUME_MAGIC] 信封——净荷轨自证「本件产自零凭据
 * 请求」，消费侧无信封即死信（见 consumeResumeData）。
 * [stateLock] 为传输态域锁（与主类同一实例）——wip 写/移段串行化口径不变。
 */
internal fun persistResumeData(path: Path, data: NSData, stateLock: NSLock) {
    runCatching {
        val len = data.length.toInt()
        val bytes = data.bytes
        if (len <= 0 || bytes == null) {
            iosNsLog("DLTransport: resumeData 空件——不落盘（下轮整下）")
            return
        }
        val payload = wrapResumeDataEnvelope(bytes.reinterpret<ByteVar>().readBytes(len))
        path.parent?.let {
            if (!FileSystem.SYSTEM.exists(it)) FileSystem.SYSTEM.createDirectories(it)
        }
        // `.wip.resume` 后缀命中 reap 清扫面——写/移之间崩掉的残件
        // 按孤儿件超龄清；consume 只读 `.resume` 正名，wip 永不被误消费。
        // stateLock 串行化双径捕获（cancelByProducingResumeData 回调在
        // 非 delegateQueue 线程——并发写同名 wip 会撕裂内容）
        val wip = requireNotNull(path.parent) { "resumeFile 无父目录" } /
            (path.name.removeSuffix(".resume") + ".wip.resume")
        stateLock.locked {
            FileSystem.SYSTEM.write(wip) { write(payload) }
            FileSystem.SYSTEM.atomicMove(wip, path)
        }
        iosNsLog("DLTransport: resumeData 持久化 ${payload.size}B → ${path.name}")
    }.onFailure {
        iosNsLog("DLTransport: resumeData 持久化失败（按整下兜底）：${it.message}")
    }
}

/**
 * `.resume` 读盘消费（消费即删——字节进 task 后由系统持有；续传失败
 * 下轮无件自然整下）。读盘失败/空件按无件处理。
 * S1b：信封门——只消费带 [S1B_RESUME_MAGIC] 前缀的件（本版净荷轨所产，
 * 内嵌原始请求保证零凭据）。旧版 `.resume` 无信封、且其内嵌请求可能
 * 曾注入会话凭据（凭据轨 URL 当时也走 daemon）：若之后凭据态翻空
 *（登出/cookie 过期），裸消费会把含凭据的旧请求重新喂给自动跟跳的
 * daemon——故无信封件按坏件死信删除，整下兜底；升级边界仅此一次性
 * 代价（在行续传退化为全量重下，方向安全）。
 */
internal fun consumeResumeData(path: Path): NSData? {
    if (!FileSystem.SYSTEM.exists(path)) return null
    val payload = runCatching {
        FileSystem.SYSTEM.read(path) { readByteArray() }
    }.onFailure {
        iosNsLog("DLTransport: .resume 读盘失败（按整下）：${it.message}")
    }.getOrNull()
    // 消费语义：读得出即清——陈旧件不二次复用；读不出也清（坏件死信）
    runCatching { FileSystem.SYSTEM.delete(path) }
    // S1b 信封门判定见同文件 `unwrapResumeDataEnvelope`（iosTest 钉面；
    // 死信留痕随判定内联）
    val blob = payload?.let { unwrapResumeDataEnvelope(it) } ?: return null
    return blob.usePinned { pinned ->
        NSData.dataWithBytes(bytes = pinned.addressOf(0), length = blob.size.toULong())
    }
}

/** 200 全量重写/陈旧凭据清理——缺件静默（classify 锁内可调，删档开销微） */
internal fun deleteResumeFile(path: Path) {
    if (FileSystem.SYSTEM.exists(path)) {
        runCatching { FileSystem.SYSTEM.delete(path) }
        iosNsLog("DLTransport: .resume 已清（${path.name}）")
    }
}
