package io.github.aimkiray.meowsync.core.download

import okio.ByteString.Companion.encodeUtf8
import okio.IOException
import okio.FileSystem
import okio.Path.Companion.toPath

/**
 * §11.3 下载工件布局与命名（纯文件逻辑，JVM 可测；commonMain 化后
 * 平台文件语义经 [PlatformFile] expect/actual 收口，Android 行为不变）：
 *
 * ```text
 * <filesDir>/downloads/<trackId>.<ext>          # 音频
 * <filesDir>/downloads/<trackId>.<ext>.cover    # 封面副件
 * <filesDir>/downloads/<trackId>.<ext>.lrc      # 歌词副件（LRC 或纯文本）
 * <filesDir>/downloads/.tmp/<trackId>.part      # 音频下载中
 * ```
 *
 * `trackId` 形态多样（`file_…`/`bv_…` 等，可能含非文件名字符）——
 * 文件名一律经 [safeName] 归一。DB `filePath` 存相对 `filesDir` 的路径。
 *
 * 构造收 `filesDir` 而非 `Context`：DI 侧 `DownloadLayout(context.filesDir)`，
 * 单测传临时目录；可用空间经 [availableBytes] lambda 注入（默认走
 * `platformAvailableBytes`，Android=StatFs），测试可替换。
 */
class DownloadLayout(
    private val filesDir: PlatformFile,
    private val availableBytes: () -> Long = { platformAvailableBytes(filesDir) },
) {
    /** `<filesDir>/downloads` */
    val rootDir: PlatformFile = PlatformFile(filesDir, DIR_NAME)

    /** `<filesDir>/downloads/.tmp` */
    val tmpDir: PlatformFile = PlatformFile(rootDir, TMP_DIR_NAME)

    /**
     * 文件名安全化：路径分隔/控制/空白等非常规字符→`_`，并追加
     * `-` + sha1(trackId) 前 8 位——归一后不同 trackId 仍可撞名
     * （`a/b` 与 `a:b` 都成 `a_b`，共用工件会播错内容/互删），hash
     * 后缀保唯一；sha1 跨 JVM/进程稳定。`.`/`..` 经后缀自然脱敏。
     */
    fun safeName(trackId: String): String =
        "${trackId.replace(UNSAFE_NAME_CHARS, "_")}-${nameHash(trackId)}"

    private fun nameHash(trackId: String): String =
        trackId.encodeUtf8().sha1().hex().take(NAME_HASH_LEN)

    fun audioFile(trackId: String, ext: String): PlatformFile =
        generated("${safeName(trackId)}.$ext")

    fun coverFile(trackId: String, ext: String): PlatformFile =
        generated("${safeName(trackId)}.$ext.cover")

    fun lyricsFile(trackId: String, ext: String): PlatformFile =
        generated("${safeName(trackId)}.$ext.lrc")

    fun partFile(trackId: String): PlatformFile =
        generated("$TMP_DIR_NAME/${safeName(trackId)}.part")

    fun coverPartFile(trackId: String): PlatformFile =
        generated("$TMP_DIR_NAME/${safeName(trackId)}.cover.part")

    fun lyricsPartFile(trackId: String): PlatformFile =
        generated("$TMP_DIR_NAME/${safeName(trackId)}.lrc.part")

    /**
     * 旧版 iOS `downloadTask` resumeData 暂存件（`.tmp/<safe>.resume`——
     * `IosUrlSessionDownloadTransport` 写盘/消费的本件命名规范同位源；
     * android 无此件——delete/清扫路径对缺件 no-op）。cover/lrc 副件
     * 经同一 transport 下载同样可产 `<kind>.resume` 件，命名规范
     *（`<part 名去 .part>.resume`）与三件套对称。
     */
    fun resumePartFile(trackId: String): PlatformFile =
        generated("$TMP_DIR_NAME/${safeName(trackId)}.resume")

    fun coverResumePartFile(trackId: String): PlatformFile =
        generated("$TMP_DIR_NAME/${safeName(trackId)}.cover.resume")

    fun lyricsResumePartFile(trackId: String): PlatformFile =
        generated("$TMP_DIR_NAME/${safeName(trackId)}.lrc.resume")

    /** Strong response validator for the audio part; legacy bucket markers are untrusted. */
    fun srcFile(trackId: String): PlatformFile =
        generated("$TMP_DIR_NAME/${safeName(trackId)}.src")

    /**
     * rootDir 下该曲全部已落位工件（`<safeName>.<ext>[.cover|.lrc]` 前缀匹配）——
     * cancel 清扫兜底：cover/lyrics 落位后 DB 行尚未写路径的窗口也能扫到；
     * safeName 含 per-id hash，跨曲不撞前缀。
     */
    fun artifactFiles(trackId: String): List<PlatformFile> {
        val prefix = "${safeName(trackId)}."
        if (!isContained(rootDir, directory = true)) return emptyList()
        val fs = FileSystem.SYSTEM
        if (fs.metadataOrNull(rootDir.diskPath) == null) return emptyList()
        return fs.list(rootDir.diskPath).map { PlatformFile(rootDir, it.name) }
            .filter { it.getName().startsWith(prefix) && isContained(it, directory = false) }
    }

    /** Database paths are relative to filesDir, including legacy names under downloads/. */
    fun resolve(relPath: String): PlatformFile? = runCatching { resolveForDelete(relPath) }.getOrNull()

    // Policy denials are missing references; an I/O error must reach users and migration.
    internal fun resolveForDelete(relPath: String): PlatformFile? {
        val segments = relPath.split('/', '\\')
        if (segments.size < 2 || segments.first() != DIR_NAME ||
            segments.any { it.isBlank() || it == "." || it == ".." || ':' in it || '\u0000' in it }
        ) return null
        return PlatformFile(filesDir, segments.joinToString("/")).takeIf { isContained(it, directory = false) }
    }

    fun relative(file: PlatformFile): String {
        if (!isContained(file, directory = false)) throw IOException("invalid download path")
        return platformRelativePath(file, filesDir)
    }

    private fun generated(name: String): PlatformFile =
        resolveForDelete("$DIR_NAME/$name") ?: throw IOException("invalid download path")

    private fun checkedDirectory(file: PlatformFile): PlatformFile? =
        runCatching { file.takeIf { isContained(it, directory = true) } }.getOrNull()

    private fun isContained(file: PlatformFile, directory: Boolean): Boolean {
        val base = filesDir.getAbsolutePath().toPath()
        val segments = file.getAbsolutePath().toPath().relativeTo(base).segments
        if (segments.firstOrNull() != DIR_NAME || (!directory && segments.size < 2) ||
            segments.any { it == ".." || it == "." }
        ) return false
        val fs = FileSystem.SYSTEM
        // filesDir is trusted (and can itself be under an OS alias, e.g. /var on iOS).
        val canonicalBase = fs.canonicalize(base)
        var child = base
        var expected = canonicalBase
        return segments.withIndex().all { (index, segment) ->
            child /= segment
            expected /= segment
            val metadata = fs.metadataOrNull(child) ?: return@all true
            metadata.symlinkTarget == null && fs.canonicalize(child) == expected &&
                if (directory || index < segments.lastIndex) metadata.isDirectory else metadata.isRegularFile
        }
    }

    internal fun tempNames(trackId: String): List<String> =
        TEMP_SUFFIXES.map { safeName(trackId) + it }

    internal fun tempArtifacts(trackId: String): List<PlatformFile> {
        val prefix = safeName(trackId) + "."
        val known = tempNames(trackId).map { generated("$TMP_DIR_NAME/$it") }
        val knownNames = known.mapTo(HashSet()) { it.getName() }
        // 兼顾 iOS `<safeName>.<uuid>.staged.part` 等带随机段的暂存件，取消/删歌即刻清扫
        val dynamic = checkedDirectory(tmpDir)?.listFiles().orEmpty()
            .filter { it.getName().startsWith(prefix) && it.getName() !in knownNames }
        return known + dynamic
    }

    fun ensureDirs() {
        // rootDir 先建：iOS 侧 mkdirs 附带 iCloud 备份排除标记
        //（PlatformFile.mkdirs actual）——仅调 tmpDir.mkdirs() 时
        // downloads/ 由 createDirectories 隐建、本体漏标排除；
        // 先标 rootDir 消该窗口。Android 双调幂等无害。
        // N3：mkdirs 返回 false 可能只是「目录已在」（mkdirs 语义=本次
        // 新建与否）——exists() 复核后才算真失败；真失败抛 IOException
        // 上抛 bootstrap runCatching → logWarn 留痕（不静默吞）。
        if (checkedDirectory(rootDir) == null) {
            throw IOException("ensureDirs failed: downloads is not a safe directory")
        }
        if (checkedDirectory(tmpDir) == null) {
            throw IOException("ensureDirs failed: downloads/.tmp is not a safe directory")
        }
        if (!rootDir.mkdirs() && !rootDir.exists()) {
            throw IOException("ensureDirs failed: ${rootDir.getAbsolutePath()}")
        }
        if (!tmpDir.mkdirs() && !tmpDir.exists()) {
            throw IOException("ensureDirs failed: ${tmpDir.getAbsolutePath()}")
        }
    }

    /**
     * §11.4 孤儿 .part 清理：`.tmp` 下 `lastModified` 超龄的残件删除（默认 >24h）。
     * [protectedNames] 内的文件名跳过——调用方传入仍被非终态/可重试行引用的
     * `.part` 名（QUEUED/RUNNING/PAUSED 在飞续传 + FAILED 续传凭据——D7：
     * FAILED 行重试依赖 .part 残件，收割掉会从 0 重下）。返回删除数。
     *
     * 清扫面扩至 `.resume` 件（iOS downloadTask resumeData 暂存）——
     * 取消回调异步落盘晚于行删除的场景按孤儿件超龄清，防无界泄漏；
     * 非终态行的 `.resume` 名同样由 [protectedNames] 保护。
     * `.epoch` / `.resume` 旧版残件和 `.src` 校验器也纳入清扫。
     */
    fun reapOrphanParts(
        nowMs: Long,
        protectedNames: Set<String> = emptySet(),
        maxAgeMs: Long = ORPHAN_MAX_AGE_MS,
    ): Int =
        checkedDirectory(tmpDir)?.listFiles()
            ?.filter {
                (it.getName().endsWith(PART_SUFFIX) ||
                    it.getName().endsWith(RESUME_SUFFIX) ||
                    it.getName().endsWith(EPOCH_SUFFIX) ||
                    it.getName().endsWith(SRC_SUFFIX)) &&
                    it.getName() !in protectedNames &&
                    resolve("$DIR_NAME/$TMP_DIR_NAME/${it.getName()}") != null && nowMs - it.lastModified() > maxAgeMs
            }
            ?.count { it.delete() }
            ?: 0

    /** §11.4 存储门：可用空间 < 预期大小 + 64MB 余量 → 不足；预期未知(null) 放行 */
    fun hasSpaceFor(expectedBytes: Long?): Boolean =
        hasEnoughSpace(runCatching { availableBytes() }.getOrDefault(Long.MAX_VALUE), expectedBytes)

    /**
     * §11.3 音频扩展名推导（响应 Content-Disposition → Content-Type → URL 尾缀 → mp3）。
     * `Content-Disposition` 先取：服务端显式 filename 比泛化 MIME（如
     * `application/octet-stream`）信息量更大；`kind=audio` 工件端点靠它带真实扩展名。
     */
    fun audioExt(contentType: String?, contentDisposition: String?, url: String?): String =
        extFromDisposition(contentDisposition)
            ?: extFromMime(contentType)
            ?: extFromUrl(url)
            ?: DEFAULT_EXT

    private fun extFromDisposition(header: String?): String? {
        header ?: return null
        // filename*（RFC 5987，percent-encoded）优先于 filename——信息量更大；
        // token 边界 `(?:^|[;,\s])` 防 `xfilename=` 误匹配
        FILENAME_STAR_RE.find(header)?.groupValues?.get(1)?.let { raw ->
            val trimmed = raw.trim().trim('"')
            val decoded = runCatching {
                formUrlDecode(trimmed)
            }.getOrDefault(trimmed)
            extOfName(decoded)?.let { return it }
        }
        val m = FILENAME_RE.find(header) ?: return null
        // filename="x.mp3" / filename=x.mp3 两形
        return extOfName(m.groupValues[1].trim().trim('"'))
    }

    private fun extOfName(rawName: String): String? =
        rawName.substringAfterLast('/').substringAfterLast('\\')
            .substringAfterLast('.', "")
            .lowercase()
            .takeIf { it.matches(EXT_RE) }

    private fun extFromMime(contentType: String?): String? =
        contentType?.substringBefore(';')?.trim()?.lowercase()?.let(MIME_EXT::get)

    internal fun extFromUrl(url: String?): String? {
        val last = url?.let { runCatching { lastUrlPathSegment(it) }.getOrNull() } ?: return null
        if ('.' !in last) return null
        return last.substringAfterLast('.').lowercase().takeIf { it.matches(EXT_RE) }
    }

    companion object {
        const val DIR_NAME = "downloads"
        const val TMP_DIR_NAME = ".tmp"
        const val PART_SUFFIX = ".part"
        const val RESUME_SUFFIX = ".resume"
        const val EPOCH_SUFFIX = ".epoch"
        const val SRC_SUFFIX = ".src"
        const val DEFAULT_EXT = "mp3"
        const val MIN_FREE_MARGIN = 64L * 1024 * 1024         // §11.4 存储余量
        const val ORPHAN_MAX_AGE_MS = 24L * 60 * 60 * 1000    // §11.4 残件超龄阈值

        private val TEMP_SUFFIXES = listOf(
            ".part", ".cover.part", ".lrc.part", ".resume", ".cover.resume", ".lrc.resume", ".epoch", ".src",
        )
        private val UNSAFE_NAME_CHARS = Regex("[^A-Za-z0-9._-]")
        private val EXT_RE = Regex("[a-z0-9]{1,5}")
        private const val NAME_HASH_LEN = 8
        // filename*（RFC 5987 percent-encoded）/ filename——token 边界 `(?:^|[;,\s])`
        private val FILENAME_STAR_RE =
            Regex("""(?:^|[;,\s])filename\*\s*=\s*(?:UTF-8''|utf-8'')?([^;]+)""")
        private val FILENAME_RE =
            Regex("""(?:^|[;,\s])filename\s*=\s*("[^"]*"|[^;,\s]+)""")

        /** expectedBytes 未知(null) → true；available 为负/零恒不足 */
        fun hasEnoughSpace(available: Long, expectedBytes: Long?): Boolean =
            expectedBytes == null || (available >= MIN_FREE_MARGIN && expectedBytes <= available - MIN_FREE_MARGIN)

        private val MIME_EXT = mapOf(
            "audio/mpeg" to "mp3", "audio/mp3" to "mp3", "audio/mpeg3" to "mp3",
            "audio/flac" to "flac", "audio/x-flac" to "flac", "application/flac" to "flac",
            "audio/mp4" to "m4a", "audio/x-m4a" to "m4a", "audio/m4a" to "m4a",
            "audio/aac" to "aac", "audio/x-aac" to "aac", "audio/mp4a-latm" to "m4a",
            "audio/ogg" to "ogg", "audio/vorbis" to "ogg", "application/ogg" to "ogg",
            "audio/wav" to "wav", "audio/x-wav" to "wav", "audio/wave" to "wav",
            "audio/vnd.wave" to "wav",
            "audio/webm" to "webm", "video/webm" to "webm",
            "audio/opus" to "opus",
            "audio/x-ms-wma" to "wma",
        )
    }
}
