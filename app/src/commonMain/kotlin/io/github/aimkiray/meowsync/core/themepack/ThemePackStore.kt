package io.github.aimkiray.meowsync.core.themepack

import androidx.compose.ui.graphics.Color
import io.github.aimkiray.meowsync.core.util.JsonUtil
import io.github.aimkiray.meowsync.core.util.platformIoDispatcher
import io.github.aimkiray.meowsync.ui.pixel.PixelColorScheme
import kotlin.random.Random
import kotlin.time.Clock
import kotlin.time.ExperimentalTime
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import okio.FileSystem
import okio.IOException
import okio.Path

/**
 * §5.2 主题包存取（import/delete/list/load，平台缝经构造注入）。
 *
 * 落盘布局（§4）：`<themesDir>/<packId>/{theme.json, config_rule.txt, decor/}`；
 * 导入走 `.wip-<rand>/` 暂存 → 全部写完校验 → `FileSystem.atomicMove` 更名
 * （iosMain `IosUrlSessionDownloadTransport` 已有同款调用）。同 packId 重导 =
 * 幂等覆盖（先删旧目录再换名——last-import-wins，目录即身份，§4.1 取舍）。
 *
 * 快照语义（D3）：[load] 只读 `theme.json`——15 槽键齐且值域合法即还原
 * `PixelColorScheme`，不触 `config_rule.txt` 重解析；归档件留给
 * `schemaVersion` 迁移钩子与人工排查。
 */
class ThemePackStore(
    private val fs: FileSystem,                   // D5：FakeFileSystem 可测
    private val themesDir: Path,                  // 由 themePacksRoot(context) 供给
    private val scratchDir: Path,                 // <cache>/themepack-scratch
    private val json: Json = JsonUtil.json,
    private val maxPacks: Int = MAX_PACKS,        // 8
) {
    /** 单元素内存缓存（§8.6：换肤后旋转屏幕等重组路径零 IO） */
    private var lastLoaded: Pair<String, ThemePack>? = null

    init {
        // `.wip-*` 暂存残件清扫（进程中断残留；okio FileSystem 为同步阻塞 API，
        // 构造点即可直接跑，init/import 前置同口径）
        sweepWipInternal()
    }

    /**
     * 解析→暂存→原子落盘。packId 随 draft 到达（§4.1 规则在 Parser 内派生——
     * 文件名与 content hash 都是解析期已知量）。导入前顺手 [sweepWip] 清上次
     * 中断残留。
     */
    suspend fun import(outerZip: Path, fileNameHint: String? = null): ThemePackImportResult =
        withContext(platformIoDispatcher) {
            try {
                sweepWipInternal()
                val parse = ThemePackParser.parse(fs, outerZip, scratchDir, fileNameHint)
                if (parse is ThemePackParseResult.Err) {
                    return@withContext ThemePackImportResult.Err(parse.error, parse.detail)
                }
                val draft = (parse as ThemePackParseResult.Ok).draft

                // §4.3 已存包数 ≤8——同 packId 重导（幂等覆盖）不计新增
                val existing = existingPackIds()
                if (draft.packId !in existing && existing.size >= maxPacks) {
                    return@withContext ThemePackImportResult.Err(
                        ThemePackError.PACK_LIMIT, "packs=${existing.size} >= $maxPacks",
                    )
                }

                fs.createDirectories(themesDir)
                val wip = themesDir / ".wip-${randomSuffix()}"
                fs.createDirectories(wip)

                var writtenBytes = 0L
                // §4.3 单包落盘总字节 ≤24MiB——逐件累计，超限整棵回收
                fun noteBytes(n: Long) {
                    writtenBytes += n
                    if (writtenBytes > MAX_PACK_BYTES) {
                        throw StoreFail(ThemePackError.OVERSIZE, "pack bytes > $MAX_PACK_BYTES")
                    }
                }

                try {
                    // decor/ 白名单抽件（v2：键=decor 键，落盘名=asset.fileName
                    // 规范化 <decor键>.<ext>——`.9.png` 双后缀件键名与文件名分离，
                    // 不能再从文件名剥键）
                    if (draft.decor.isNotEmpty()) fs.createDirectories(wip / "decor")
                    val decorRel = LinkedHashMap<String, String>()
                    for ((key, asset) in draft.decor) {
                        fs.write(wip / "decor" / asset.fileName) { write(asset.bytes) }
                        noteBytes(asset.bytes.size.toLong())
                        decorRel[key] = "decor/${asset.fileName}"
                    }
                    // config_rule.txt 归档件（非权威——§4 排查/迁移钩子）
                    noteBytes(writeUtf8(wip / "config_rule.txt", draft.rawConfigText))

                    @OptIn(ExperimentalTime::class) // kotlin.time.Clock = 墙钟毫秒戳公共对等
                    val manifest = ThemePackManifest(
                        packId = draft.packId,
                        displayName = draft.displayName,
                        qqPackId = draft.qqPackId,
                        sourceFileName = fileNameHint,
                        isDark = draft.isDark,
                        panelIsDark = draft.panelIsDark,
                        colors = draft.colorSlots,
                        decor = decorRel,
                        matchedKeyCount = draft.matchedKeyCount,
                        skippedAssets = draft.skippedAssets,
                        importedAtEpochMs = Clock.System.now().toEpochMilliseconds(),
                        totalBytes = draft.totalBytes,
                    )
                    val manifestJson =
                        json.encodeToString(ThemePackManifest.serializer(), manifest)
                    noteBytes(writeUtf8(wip / "theme.json", manifestJson))

                    // 落盘校验（写完回读解码，失败不更名）
                    val written = fs.read(wip / "theme.json") { readUtf8() }
                    try {
                        json.decodeFromString(ThemePackManifest.serializer(), written)
                    } catch (e: SerializationException) {
                        throw StoreFail(ThemePackError.IO, "theme.json 回读解码失败")
                    }

                    // 原子发布：同 packId 先删后换名（幂等覆盖）
                    val target = themesDir / draft.packId
                    if (fs.exists(target)) fs.deleteRecursively(target)
                    fs.atomicMove(wip, target)
                    // 覆盖导失效单元素缓存——否则 load 回旧快照（陈旧 read-your-writes 违归）
                    if (lastLoaded?.first == draft.packId) lastLoaded = null
                    ThemePackImportResult.Ok(manifest)
                } catch (e: StoreFail) {
                    runCatching { fs.deleteRecursively(wip) }
                    ThemePackImportResult.Err(e.error, e.detail)
                } catch (e: IOException) {
                    runCatching { fs.deleteRecursively(wip) }
                    ThemePackImportResult.Err(ThemePackError.IO, e.message ?: "import io")
                }
            } catch (e: IOException) {
                ThemePackImportResult.Err(ThemePackError.IO, e.message ?: "import io")
            }
        }

    /** 删包目录整棵（回收失败返 false 不抛——调用方据返回值决定是否提示） */
    suspend fun delete(packId: String): Boolean = withContext(platformIoDispatcher) {
        if (!PACK_ID_PATTERN.matches(packId)) return@withContext false
        val dir = themesDir / packId
        try {
            if (!fs.exists(dir)) return@withContext true   // 幂等：不在即删毕
            fs.deleteRecursively(dir)
            if (lastLoaded?.first == packId) lastLoaded = null
            true
        } catch (e: IOException) {
            false
        }
    }

    /** 清单式枚举（读各包 theme.json；坏目录/.wip-* 跳过） */
    suspend fun list(): List<ThemePackManifest> = withContext(platformIoDispatcher) {
        fs.listOrNull(themesDir).orEmpty()
            .filter { dir ->
                !dir.name.startsWith(WIP_PREFIX) &&
                    PACK_ID_PATTERN.matches(dir.name) &&
                    fs.metadataOrNull(dir)?.isDirectory == true
            }
            .mapNotNull { dir ->
                runCatching {
                    json.decodeFromString(
                        ThemePackManifest.serializer(),
                        fs.read(dir / THEME_JSON_NAME) { readUtf8() },
                    )
                }.getOrNull()
            }
            .sortedBy { it.importedAtEpochMs }
    }

    /**
     * 快照装载：theme.json → ThemePack（D3——纯 JSON 解码，不触解析器；
     * decor 以绝对路径串暴露，渲染层自取）。
     * 文件缺失/json 坏/色板键缺 → null（读口防御，配合 theme_id 回落）。
     */
    suspend fun load(packId: String): ThemePack? = withContext(platformIoDispatcher) {
        lastLoaded?.takeIf { it.first == packId }?.second?.let { return@withContext it }
        if (!PACK_ID_PATTERN.matches(packId)) return@withContext null
        val dir = themesDir / packId
        val text = try {
            fs.read(dir / THEME_JSON_NAME) { readUtf8() }
        } catch (e: IOException) {
            return@withContext null
        }
        val manifest = try {
            json.decodeFromString(ThemePackManifest.serializer(), text)
        } catch (e: Exception) {
            return@withContext null
        }
        // 防御本地半损坏：manifest.packId 与目录名错位（手工挪目录/恢复备份夹串件）
        // 不装载——返 null 走读口自愈，不把 A 包色板按 B 包名激活（评审 A7）
        if (manifest.packId != packId) return@withContext null
        // 色板快照校验：15 槽键齐 + ARGB 值域合法（§4.2 快照语义）
        if (!manifest.colors.keys.containsAll(THEME_PACK_SLOT_NAMES) ||
            manifest.colors.values.any { it < 0L || it > 0xFFFFFFFFL }
        ) {
            return@withContext null
        }
        val c = manifest.colors
        val scheme = PixelColorScheme(
            pxBg = Color(c.getValue("pxBg")),
            pxSurface = Color(c.getValue("pxSurface")),
            pxSurfaceHi = Color(c.getValue("pxSurfaceHi")),
            pxPrimary = Color(c.getValue("pxPrimary")),
            pxPrimaryDim = Color(c.getValue("pxPrimaryDim")),
            pxOnPrimary = Color(c.getValue("pxOnPrimary")),
            pxText = Color(c.getValue("pxText")),
            pxTextDim = Color(c.getValue("pxTextDim")),
            pxBorder = Color(c.getValue("pxBorder")),
            pxBorderHi = Color(c.getValue("pxBorderHi")),
            pxError = Color(c.getValue("pxError")),
            pxWarn = Color(c.getValue("pxWarn")),
            pxInfo = Color(c.getValue("pxInfo")),
            pxScrim = Color(c.getValue("pxScrim")),
            pxShadow = Color(c.getValue("pxShadow")),
        )
        // decor 相对路径 → 绝对路径串；落盘缺件的键不暴露（渲染层零幻觉）
        val decorPaths = manifest.decor
            .filter { fs.exists(dir / it.value) }
            .mapValues { (dir / it.value).toString() }
        ThemePack(
            packId = manifest.packId,
            displayName = manifest.displayName,
            isDark = manifest.isDark,
            colors = scheme,
            decorPaths = decorPaths,
            source = manifest,
        ).also { lastLoaded = packId to it }
    }

    /** `.wip-*` 暂存目录清扫（init 与 import 前置调用） */
    suspend fun sweepWip() = withContext(platformIoDispatcher) { sweepWipInternal() }

    // ── internals ──

    private fun sweepWipInternal() {
        runCatching {
            fs.listOrNull(themesDir).orEmpty()
                .filter { it.name.startsWith(WIP_PREFIX) }
                .forEach { runCatching { fs.deleteRecursively(it) } }
        }
    }

    private fun existingPackIds(): Set<String> =
        fs.listOrNull(themesDir).orEmpty()
            .filter {
                !it.name.startsWith(WIP_PREFIX) &&
                    PACK_ID_PATTERN.matches(it.name) &&
                    // 与 list() 同口径——stray 同形文件不占包位（评审 A5b）
                    fs.metadataOrNull(it)?.isDirectory == true
            }
            .map { it.name }
            .toSet()

    private class StoreFail(val error: ThemePackError, val detail: String) : Exception(detail)

    /** UTF-8 文本写盘 + 返回字节数（§4.3 单包落盘总量计数用） */
    private fun writeUtf8(path: Path, text: String): Long {
        val bytes = text.encodeToByteArray()
        fs.write(path) { write(bytes) }
        return bytes.size.toLong()
    }

    /** `.wip-<rand>`/scratch 随机后缀（hex16） */
    private fun randomSuffix(): String =
        okio.ByteString.of(*Random.nextBytes(8)).hex()

    companion object {
        /** §6 已存包数上限——第 9 个导入拒收 PACK_LIMIT（UI 提示先删旧包） */
        const val MAX_PACKS = 8

        private const val WIP_PREFIX = ".wip-"
        private const val THEME_JSON_NAME = "theme.json"
        private const val MAX_PACK_BYTES = 24L * 1024 * 1024     // §4.3 单包落盘总字节
    }
}
