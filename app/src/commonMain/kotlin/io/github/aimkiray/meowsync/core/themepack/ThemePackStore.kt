package io.github.aimkiray.meowsync.core.themepack

import androidx.compose.ui.graphics.Color
import io.github.aimkiray.meowsync.core.util.JsonUtil
import io.github.aimkiray.meowsync.core.util.platformIoDispatcher
import io.github.aimkiray.meowsync.ui.pixel.NinePatchSpec
import io.github.aimkiray.meowsync.ui.pixel.PixelColorScheme
import io.github.aimkiray.meowsync.ui.pixel.parseNinePatchChunk
import kotlin.concurrent.atomics.AtomicLong
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.concurrent.atomics.incrementAndFetch
import kotlin.random.Random
import kotlin.time.Clock
import kotlin.time.ExperimentalTime
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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
 * `PixelColorScheme`，不跑解析器全链；唯一例外 = §3（visual-v3）
 * `schemaVersion < 2` 快照迁移：读归档 `config_rule.txt` 走
 * [ThemePackParser.resolveColorSlots] 重算色板并 best-effort 回写，
 * 归档件缺/坏则保旧快照照常装载（不退包不崩）。
 */
@OptIn(ExperimentalAtomicApi::class)
class ThemePackStore(
    private val fs: FileSystem,                   // D5：FakeFileSystem 可测
    private val themesDir: Path,                  // 由 themePacksRoot(context) 供给
    private val scratchDir: Path,                 // <cache>/themepack-scratch
    private val json: Json = JsonUtil.json,
    private val maxPacks: Int = MAX_PACKS,        // 8
) {
    /**
     * 单元素内存缓存槽（§8.6：换肤后旋转屏幕等重组路径零 IO）——gen =
     * 写入时刻的 [cacheGen] 戳。评审 S2：旧实现 `var lastLoaded` 读/写与
     * import/delete 清缓存无同步，load「读盘 → 回填」窗口内插进覆盖导
     * （atomicMove+清缓存）会把旧快照回填进缓存，陈旧快照服务至进程重启。
     * 现制 = generation 戳 CAS（TrackRegistry 同族原子原语）：失效侧
     * [invalidateLoadedCache] 先戳后清；load 读盘前戳 genAtRead、回填走
     * [storeLoadedCache] 撞戳弃写；服务侧命中另复核槽戳仍 = 当前戳——
     * 「先戳后清」间隙与「戳检-CAS」间隙双双收口，撞戳即回源重读。
     */
    private class CacheSlot(val gen: Long, val packId: String, val pack: ThemePack)

    private val lastLoaded = AtomicReference<CacheSlot?>(null)
    private val cacheGen = AtomicLong(0L)
    private val writeMutex = Mutex()

    /**
     * 测试探针：load 缓存回填前的窗口注入点（S2 竞态钉测模拟「读盘后、
     * 回填前插覆盖导+清缓存」）；prod 恒 null——internal 测试装/卸，
     * 与 ThemePackParser.genericTemplateSha256Override 同例。
     */
    internal var beforeCacheStoreProbe: (suspend () -> Unit)? = null

    /**
     * 测试探针：v1→v2 迁移**写回磁盘前**的窗口注入点（F1 竞态钉测——模拟
     * 「load 读到 v1 快照后、迁移写回前插同包覆盖导」）。prod 恒 null，
     * 与 [beforeCacheStoreProbe] 同纪律（internal 测试装/卸、try-finally 复位）。
     */
    internal var beforeMigrationWriteProbe: (suspend () -> Unit)? = null

    /**
     * 测试探针：缓存失效器「先戳后清」的**戳后清前**注入点（F2 命中双检
     * 钉测——此刻槽仍持旧快照而 [cacheGen] 已撞新，load 必须判失回源）。
     * prod 恒 null。
     */
    internal var afterCacheGenBumpProbe: (suspend () -> Unit)? = null

    /**
     * 解析→暂存→原子落盘。packId 随 draft 到达（§4.1 规则在 Parser 内派生——
     * 文件名与 content hash 都是解析期已知量）。导入前顺手 [sweepWip] 清上次
     * 中断残留。
     */
    suspend fun import(outerZip: Path, fileNameHint: String? = null): ThemePackImportResult =
        withContext(platformIoDispatcher) {
            writeMutex.withLock {
            try {
                sweepWipInternal()
                val parse = ThemePackParser.parse(fs, outerZip, scratchDir, fileNameHint)
                if (parse is ThemePackParseResult.Err) {
                    return@withLock ThemePackImportResult.Err(parse.error, parse.detail)
                }
                val draft = (parse as ThemePackParseResult.Ok).draft

                // §4.3 已存包数 ≤8——同 packId 重导（幂等覆盖）不计新增
                val existing = existingPackIds()
                if (draft.packId !in existing && existing.size >= maxPacks) {
                    return@withLock ThemePackImportResult.Err(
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
                    // v7：npTc 元数据物化——draft.decor 中带 ninePatch 的键 → meta 图
                    //（LinkedHashMap 与 decorRel 同序；空图不落键、schemaVersion 恒 2）
                    val decorNinePatchMap = LinkedHashMap<String, NinePatchSpec>()
                    for ((key, asset) in draft.decor) {
                        fs.write(wip / "decor" / asset.fileName) { write(asset.bytes) }
                        noteBytes(asset.bytes.size.toLong())
                        decorRel[key] = "decor/${asset.fileName}"
                        asset.ninePatch?.let { decorNinePatchMap[key] = it }
                    }
                    // config_rule.txt 归档件（非权威——§4 排查/迁移钩子）
                    noteBytes(writeUtf8(wip / "config_rule.txt", draft.rawConfigText))

                    @OptIn(ExperimentalTime::class) // kotlin.time.Clock = 墙钟毫秒戳公共对等
                    val manifest = ThemePackManifest(
                        schemaVersion = 2,          // 显式传值：≠声明默认 1 才会真正落盘
                        packId = draft.packId,
                        displayName = draft.displayName,
                        qqPackId = draft.qqPackId,
                        sourceFileName = fileNameHint,
                        isDark = draft.isDark,
                        panelIsDark = draft.panelIsDark,
                        colors = draft.colorSlots,
                        decor = decorRel,
                        decorNinePatch = decorNinePatchMap,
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

                    // 原子发布：旧包先移入 .old-<packId>-<rand>，新包落位后再清理旧目录；
                    // 崩溃中断在两 move 之间时 sweepWipInternal 识别 .old-<packId>-* 且目标缺席自动回滚
                    val target = themesDir / draft.packId
                    val backup = if (fs.exists(target)) {
                        (themesDir / "$OLD_PREFIX${draft.packId}-${randomSuffix()}").also {
                            fs.atomicMove(target, it)
                        }
                    } else {
                        null
                    }
                    try {
                        fs.atomicMove(wip, target)
                    } catch (e: IOException) {
                        if (backup != null && !fs.exists(target)) {
                            runCatching { fs.atomicMove(backup, target) }
                        }
                        throw e
                    }
                    if (backup != null) runCatching { fs.deleteRecursively(backup) }
                    // 覆盖导失效单元素缓存——否则 load 回旧快照（陈旧 read-your-writes 违归）
                    invalidateLoadedCache()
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
        }

    /** 删包目录整棵（回收失败返 false 不抛——调用方据返回值决定是否提示） */
    suspend fun delete(packId: String): Boolean = withContext(platformIoDispatcher) {
        if (!PACK_ID_PATTERN.matches(packId)) return@withContext false
        writeMutex.withLock {
            val dir = themesDir / packId
            var hadDir = false
            try {
                if (!fs.exists(dir)) {
                    // 防幽灵快照（既有边界）：目录已被外部删除/半删时早退，也
                    // 须失效本包槽——否则槽内旧快照会服务至重启/下次失效
                    invalidateLoadedCache()
                    return@withLock true   // 幂等：不在即删毕
                }
                hadDir = true
                fs.deleteRecursively(dir)
                true
            } catch (e: IOException) {
                false
            } finally {
                // 部分删除失败也可能已破坏 decor/*，无条件失效缓存防陈旧快照悬垂
                if (hadDir) invalidateLoadedCache()
            }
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
        // S2：命中双检——槽 packId 相符且槽戳仍 = 当前 cacheGen（失效器
        // 「先戳后清」间隙里槽未摘但戳已撞 → 判失回源，不服务旧快照）
        lastLoaded.load()
            ?.takeIf { it.packId == packId && it.gen == cacheGen.load() }
            ?.pack?.let { return@withContext it }
        if (!PACK_ID_PATTERN.matches(packId)) return@withContext null
        val dir = themesDir / packId
        // S2：读盘前戳 gen——此后「读盘 → 回填」窗口内的落盘变更（覆盖导/
        // 删包把 cacheGen 撞新）由回填侧撞戳弃写收口
        val genAtRead = cacheGen.load()
        val text = try {
            fs.read(dir / THEME_JSON_NAME) { readUtf8() }
        } catch (e: IOException) {
            return@withContext null
        }
        var manifest = try {
            json.decodeFromString(ThemePackManifest.serializer(), text)
        } catch (e: Exception) {
            return@withContext null
        }
        // 防御本地半损坏：manifest.packId 与目录名错位（手工挪目录/恢复备份夹串件）
        // 不装载——返 null 走读口自愈，不把 A 包色板按 B 包名激活（评审 A7）
        if (manifest.packId != packId) return@withContext null
        // §3（visual-v3）v1→v2 快照迁移：v1 色板出自旧哨兵链（pxBg=back_color
        // 死黑）——归档 config_rule.txt 走视觉修正链重算 15 槽+双轴后替换；
        // 归档件不可读/无可映射键 → null 保旧快照照常装载
        if (manifest.schemaVersion < 2) {
            // F1：读盘前戳一并交给迁移——写回前复核同戳，撞新则只做内存
            // 迁移、不落盘（否则旧 v1 色板/decor 会把窗口内新导入的清单
            // 覆盖回旧内容，且代戳无法回滚磁盘）
            migrateSnapshotToV2(dir, manifest, genAtRead)?.let { manifest = it }
        }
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
        // decor 相对路径 → 绝对路径串；落盘缺件的键不暴露（渲染层零幻觉）。
        // 路径闸（评审 NIT-9）：manifest 可被手改——值须 `decor/` 前缀且不含
        // `..`，防路径穿越指到包外/非 decor 件；不符键剔除（防御纵深）
        val decorPaths = manifest.decor
            .filter {
                it.value.startsWith(DECOR_DIR_PREFIX) &&
                    !it.value.contains("..") &&
                    !it.value.contains('\\')
            }
            .filter { fs.metadataOrNull(dir / it.value)?.isRegularFile == true }
            // §0#8（v5 C-9）旧快照迁移闸：闸前导入的包 manifest.decor 可能仍持
            // QQ 公版模板键——受限键读落盘件比对指纹表（与 Parser 发射环同
            // 源判定），命中即剔除该键（文件留盘无害）；读失败视同缺件同口径
            // 剔除（坏件不外露）。非受限键不读盘零 IO 开销。
            .filter { (key, rel) ->
                if (key !in GENERIC_GATE_KEYS) return@filter true
                val fileSize = fs.metadataOrNull(dir / rel)?.size ?: return@filter false
                if (fileSize > ThemePackParser.MAX_DECOR_BYTES) return@filter false
                !runCatching {
                    ThemePackParser.isGenericTemplateAsset(
                        fs.read(dir / rel) { readByteString() },
                    )
                }.getOrDefault(true)
            }
            .mapValues { (dir / it.value).toString() }
        // v7：npTc 元数据 = manifest 物化 + 存量包内存补齐（派生数据不回写 theme.json）。
        // 只读补齐：字段缺席本身即触发器——手改 manifest/任意 vintage 快照均自愈；
        // 读败/解析 null → 键缺席（渲染回落），不阻断装载。补齐侧密度限定词已
        // 丢失，恒取 2.0f（审计语料 nav_bg/mini_player_bg 均为 xhdpi；偏离仅致
        // 冠高偏差，不破版）。decorPaths 三重过滤 + GENERIC_GATE 指纹闸先于
        // 补齐——补齐只读「实际会被暴露」的键
        val decorNinePatch = manifest.decorNinePatch
            .filterKeys { it in decorPaths }
            .toMutableMap()
        for ((key, rel) in manifest.decor) {
            if (key in decorNinePatch || key !in decorPaths) continue
            if (!rel.lowercase().endsWith(".9.png")) continue
            val size = fs.metadataOrNull(dir / rel)?.size ?: continue
            if (size > ThemePackParser.MAX_DECOR_BYTES) continue
            val spec = runCatching {
                parseNinePatchChunk(fs.read(dir / rel) { readByteString() }, 2.0f)
            }.getOrNull() ?: continue
            decorNinePatch[key] = spec
        }
        ThemePack(
            packId = manifest.packId,
            displayName = manifest.displayName,
            isDark = manifest.isDark,
            colors = scheme,
            decorPaths = decorPaths,
            decorNinePatch = decorNinePatch,
            source = manifest,
        ).also { storeLoadedCache(genAtRead, packId, it) }
    }

    /** `.wip-*` / `.old-*` 暂存目录清扫（import 前置调用） */
    suspend fun sweepWip() = withContext(platformIoDispatcher) { writeMutex.withLock { sweepWipInternal() } }

    // ── internals ──

    /**
     * S2 缓存失效唯一口：import 覆盖导/delete 落盘变更**之后**调用——先戳
     * 后清（序不可倒：先清会留给在途 load 一条「戳未撞、槽已空」的回填窗）。
     * 戳无条件++：在途 load 不可见，槽此刻空/持他包都不能证明无在途写。
     * 全局戳已使**任意**槽失效（缓存槽命中要求 `slot.gen == cacheGen`），
     * 故清槽直接 `store(null)`——不再按 packId 条件清 + CAS 环（条件清仅
     * 避免他包槽驻留，非正确性所需；他包槽命中本已因戳变而判失，代价仅
     * 一次回源，自愈）。
     */
    private suspend fun invalidateLoadedCache() {
        cacheGen.incrementAndFetch()
        // F2 钉测注入点：此刻「戳已撞、槽未清」——命中侧必须判失回源
        afterCacheGenBumpProbe?.invoke()
        lastLoaded.store(null)
    }

    /**
     * S2 回填口（CAS 语义）：读盘前戳 [genAtRead] 以来 [cacheGen] 被撞
     * → 窗口内有落盘变更、本快照可能陈旧 → 弃写（服务侧戳检同兜）；
     * CAS 环消化并发 load 同写竞逐。CAS 与戳检的间隙被失效器插入时
     * 槽已落死（戳旧不再被服务）——顺手摘除免得死槽驻留。
     */
    private suspend fun storeLoadedCache(genAtRead: Long, packId: String, pack: ThemePack) {
        beforeCacheStoreProbe?.invoke()
        val slot = CacheSlot(genAtRead, packId, pack)
        while (true) {
            val cur = lastLoaded.load()
            if (cacheGen.load() != genAtRead) return
            if (lastLoaded.compareAndSet(cur, slot)) {
                if (cacheGen.load() != genAtRead) lastLoaded.compareAndSet(slot, null)
                return
            }
        }
    }

    private fun sweepWipInternal() {
        runCatching {
            val top = fs.listOrNull(themesDir).orEmpty()
            // 崩溃恢复：若覆盖导入中断在 target→.old-<packId>-* 与 wip→target 之间，自动恢复旧包
            top.filter { it.name.startsWith(OLD_PREFIX) }.forEach { oldDir ->
                val rest = oldDir.name.removePrefix(OLD_PREFIX)
                val dash = rest.lastIndexOf('-')
                val packId = if (dash > 0) rest.substring(0, dash) else null
                if (packId != null && PACK_ID_PATTERN.matches(packId) && !fs.exists(themesDir / packId)) {
                    val restored = runCatching { fs.atomicMove(oldDir, themesDir / packId); true }
                        .getOrDefault(false)
                    if (restored) return@forEach
                }
                runCatching { fs.deleteRecursively(oldDir) }
            }
            top.filter { it.name.startsWith(WIP_PREFIX) }
                .forEach { runCatching { fs.deleteRecursively(it) } }
            // 清扫 scratchDir 崩溃遗留的内层 skin-*.zip（仅清 skin- 前缀，不碰调用方暂存的 pick-*.zip）
            fs.listOrNull(scratchDir).orEmpty()
                .filter { it.name.startsWith("skin-") && it.name.endsWith(".zip") }
                .forEach { runCatching { fs.delete(it) } }
            // F1：迁移回写暂存件 `theme.json.mig-<rand>` 残件清扫——落在各包
            // 目录内（与 theme.json 同级），按包名形态多扫一层（迁移失败路径
            // 已就地 delete，这里兜进程死亡的逃逸件）
            top.filter {
                PACK_ID_PATTERN.matches(it.name) &&
                    fs.metadataOrNull(it)?.isDirectory == true
            }.forEach { packDir ->
                fs.listOrNull(packDir).orEmpty()
                    .filter { it.name.startsWith(MIG_TMP_PREFIX) }
                    .forEach { runCatching { fs.deleteRecursively(it) } }
            }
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

    /**
     * §3（visual-v3）v1→v2 快照迁移：归档 `config_rule.txt` 重跑
     * [ThemePackParser.resolveColorSlots] 换色板+双轴，best-effort 回写
     * theme.json（写失败不影响本次内存返回——下次 load 重迁同路径自愈）。
     * **decor 不迁移**——旧包没抽的件无从恢复（§3 注：重导得全部装饰）；
     * 仅 schemaVersion/colors/isDark/panelIsDark 更新，其余字段原样保留。
     * 返回 null = 不迁（归档件缺失/读失败/无可映射键），调用方保旧快照。
     *
     * F1（中等，既有缺陷）：写回是**磁盘级**变更，不在代戳体系保护范围内。
     * [genAtRead] = load 读盘前戳；落盘前若 [cacheGen] 已被同包 import/delete
     * 撞新，说明盘上 `theme.json` 已是新清单——此时**只做内存迁移、不落盘**，
     * 否则旧 v1 色板/decor 会把窗口内新导入的清单覆盖回旧内容（且代戳不能
     * 回滚磁盘，下次 load 仍读旧内容）。
     */
    private suspend fun migrateSnapshotToV2(
        dir: Path,
        manifest: ThemePackManifest,
        genAtRead: Long,
    ): ThemePackManifest? {
        val configPath = dir / CONFIG_TXT_NAME
        // 归档件尺寸闸（评审 NIT-8）：与解析路径同口径（§4.3 config ≤64KiB
        // = ThemePackParser.MAX_CONFIG_BYTES）——超限视作不可迁移保旧，
        // 手改巨型归档件不拖 load 全量读
        val configSize = fs.metadataOrNull(configPath)?.size ?: return null
        if (configSize > ThemePackParser.MAX_CONFIG_BYTES) return null
        val configText = try {
            fs.read(configPath) { readUtf8() }
        } catch (e: Exception) {
            return null                                   // 归档件缺失/读失败 → 保旧
        }
        val resolution = ThemePackParser.resolveColorSlots(
            ThemePackParser.parseConfigLines(configText),
        ) ?: return null                                  // 无可映射键 → 保旧
        val migrated = ThemePackManifest(
            schemaVersion = 2,
            packId = manifest.packId,
            displayName = manifest.displayName,
            qqPackId = manifest.qqPackId,
            sourceFileName = manifest.sourceFileName,
            isDark = resolution.isDark,
            panelIsDark = resolution.panelIsDark,
            colors = resolution.slots,
            decor = manifest.decor,
            decorNinePatch = manifest.decorNinePatch,     // 原样保留（v7 新键同「其余字段原样保留」口径）
            matchedKeyCount = manifest.matchedKeyCount,   // 原样保留（旧解析口径）
            skippedAssets = manifest.skippedAssets,
            importedAtEpochMs = manifest.importedAtEpochMs,
            totalBytes = manifest.totalBytes,
        )
        // F1：写回前撞戳复核——探针在复核前一刻（测试在此注入「同包覆盖导」，
        // prod 恒 null）。戳变 → 盘上已是新清单，只做内存迁移、不落盘。
        beforeMigrationWriteProbe?.invoke()
        writeMutex.withLock {
            if (cacheGen.load() != genAtRead) return@withLock
            runCatching {
                val migTmp = dir / "$MIG_TMP_PREFIX${randomSuffix()}"
                try {
                    writeUtf8(
                        migTmp,
                        json.encodeToString(ThemePackManifest.serializer(), migrated),
                    )
                    if (cacheGen.load() == genAtRead) {
                        fs.atomicMove(migTmp, dir / THEME_JSON_NAME)
                    } else {
                        runCatching { fs.delete(migTmp) }
                    }
                } catch (e: Exception) {
                    runCatching { fs.delete(migTmp) }
                    throw e
                }
            }
        }
        return migrated
    }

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
        private const val OLD_PREFIX = ".old-"
        private const val THEME_JSON_NAME = "theme.json"
        private const val CONFIG_TXT_NAME = "config_rule.txt"   // §4 归档件（迁移钩子输入）
        private const val MIG_TMP_PREFIX = "$THEME_JSON_NAME.mig-" // F1 迁移回写暂存件前缀
        private const val DECOR_DIR_PREFIX = "decor/"           // manifest decor 值合法前缀（NIT-9）
        /**
         * §0#8（v5 C-9）载入侧指纹闸键域——旧快照这些键可能仍持闸前导入的
         * 公版模板件。`mini_cover` 链首 `minibar_album_default` 是定制件本不
         * 受影响，但键域含它更稳（防御未来链序/指纹表扩）。
         */
        private val GENERIC_GATE_KEYS = setOf(
            "player_play", "player_pause", "player_prev", "player_next",
            "player_cover_default", "mini_cover",
        )
        private const val MAX_PACK_BYTES = 24L * 1024 * 1024     // §4.3 单包落盘总字节
    }
}
