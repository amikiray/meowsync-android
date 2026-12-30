package io.github.aimkiray.meowsync.core.themepack

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import io.github.aimkiray.meowsync.ui.pixel.PixelColorScheme
import io.github.aimkiray.meowsync.ui.pixel.PixelDarkColors
import io.github.aimkiray.meowsync.ui.pixel.PixelLightColors
import io.github.aimkiray.meowsync.ui.pixel.drawableDensityScale
import io.github.aimkiray.meowsync.ui.pixel.parseNinePatchChunk
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.random.Random
import okio.Buffer
import okio.ByteString
import okio.FileSystem
import okio.HashingSource
import okio.IOException
import okio.Path
import okio.Path.Companion.toPath
import okio.blackholeSink
import okio.buffer

/**
 * §5.1 外层包文件 → 解析产物（不落盘）。
 *
 * 读法：okio `FileSystem.openZip`（经 [openZipFileSystem] 缝——okio 将其声明在
 * 自身 zlibMain 中间源集，不进 commonMain 元数据）拿到只读 zip 视图；entry
 * 名录制不依赖该视图——openZip 会按 `"/" / name` 归一 canonicalPath（`..`、
 * 前导 `/`、反斜杠等原始形态被吃掉），§4.3 的 zip-slip 防护需要**原始 entry
 * 名**，故各层先过一遍自写 central-directory 头扫（只读 EOCD+CD 头，
 * 不 inflate），再用 zip 视图取字节。
 *
 * 嵌套路径：外层根 `skin.zip` → 流式拷到 scratchDir（≤32MiB 计数中断）再
 * openZip；外层根直含 `config_rule.txt` → 平铺容忍路径（§6.9）。
 * 更深嵌套不展开（§4.3 深度护栏：自然忽略）。
 *
 * 内存驻留上界 = config 64KiB + 单件 decor 8MiB（§5.1 契约注）。
 */
object ThemePackParser {

    // ── §4.3 容量护栏阈值 ──
    private const val MAX_OUTER_BYTES = 32L * 1024 * 1024       // 外层 zip 字节
    private const val MAX_INNER_BYTES = 32L * 1024 * 1024       // skin.zip 解压后字节
    private const val MAX_EXTRACTED_TOTAL = 64L * 1024 * 1024   // 解压抽取总字节（config+decor 候选）
    private const val MAX_ENTRIES = 2048                        // 每层 zip entry 数
    private const val MAX_ENTRY_NAME = 240                      // entry 名长
    // internal：§4.3 64KiB 口径与 Store 迁移归档件尺寸闸共用（单一事实源）
    internal const val MAX_CONFIG_BYTES = 64L * 1024            // config_rule.txt
    // internal：§4.3 单件 8MiB 口径与 Store v7 npTc 补齐尺寸闸共用（单一事实源）
    internal const val MAX_DECOR_BYTES = 8L * 1024 * 1024        // 装饰图单件
    private const val MAX_DECOR_FILES = 24                      // 装饰图总数（v4 §1：单件 13+成对 4=满配 17 键仍留余量）
    private const val COPY_CHUNK = 32 * 1024

    /**
     * 测试缝（commonTest 专用）：非 null 时顶替 [MAX_DECOR_FILES] 作发射件数帽——
     * 满配 17 键天然够不到 24（§9 余量设计，生产路径帽恒不可及），成对原子帽
     * 边界用例借此下调复现；用例须 try/finally 复位。生产路径恒 null。
     */
    internal var decorEmitCapOverride: Int? = null

    /**
     * §0#8（v5 C-9）QQ 公版模板件 SHA-256 指纹终表——审计附录对 6048/6190
     * 两包逐字节比对的实锤值（跨包字节相同 = 公版模板件）；发射环胜出候选
     * 命中即整槽不发并落 skippedAssets 记账。
     *
     * 链式语义取舍：闸按**胜出件**判定——胜出件命中指纹即整槽不发、不续探
     * 链尾（链尾同为公版件概率 ≫ 定制件，accepted trade-off）。
     *
     * 不入闸（裁决确认）：`player_theme_bg`/`player_theme_lyric_bg`（1135…/
     * 1022… 指纹不收入本表）——中性深灰模糊底是 QQ 未定制时的通用兜底，
     * 闸掉会退回封面马赛克；`seek_thumb` 链各包定制必须保留。
     *
     * 实施期补录条款核毕：6048/6190 解包确认均无无后缀 `player_btn_*.png`
     * ——链首裸名不存在，链命中 `_normal` 形态已在本表，补录义务为零。
     */
    private val GENERIC_TEMPLATE_SHA256 = setOf(
        "af44a94c6fc6cd366c9880735080e04ead99a2618fa4e4afd0274ad6fc70b6fa", // player_btn_play_normal
        "ea07465324639b3ee0afd0b4d47222d543f7251ad409249f7d42ec10d3a8f867", // player_btn_pause_normal
        "235dc2d6ffe3cee3572ec00c144ed97af9ae9b1672cc8d74c98f29cc420d60cc", // player_btn_pre_normal
        "62f20c212f116f19d0065a03f0eb051bbd342c633a26d54b9a8fa9649b59ae5f", // player_btn_pre_pressed
        "b3e1a29cafd13217c5663d5b264b50ab0eb868be9e8073d1ac800312651d8955", // player_btn_next_normal
        "c9efbe6d7cd361ab0ffead8b9926fd97c91abb5956ed61f30e97012b47934a3b", // player_btn_next_pressed
        "a2c7804f0fcf73a289cc4e3561bb9adb73f1d1bd7c6c811ddd2c7abdb8003c52", // player_progress_thumb
        "da3490f40f69f850765bf3cb49aca86d365591e4b99ebae3f135c73af848cf59", // player_albumcover_default
        "358604390fe0ab694a4e017b877848b1833305f1d8d4321145998d7f0d469d4b", // player_albumcover_bg
    )

    /**
     * 测试缝（commonTest 专用，与 [decorEmitCapOverride] 同纪律）：非 null 时
     * 顶替 [GENERIC_TEMPLATE_SHA256] 作指纹表——版权红线下公版件字节不进仓，
     * 用例注入夹具字节 sha256 复现命中；须 try/finally 复位。生产路径恒 null。
     */
    internal var genericTemplateSha256Override: Set<String>? = null

    /**
     * §0#8（v5 C-9）公版件判定——bytes 指纹命中 [GENERIC_TEMPLATE_SHA256]；
     * Parser 发射环与 Store 载入侧旧快照迁移同源调用（单一事实源）。
     */
    internal fun isGenericTemplateAsset(bytes: ByteString): Boolean =
        bytes.sha256().hex() in (genericTemplateSha256Override ?: GENERIC_TEMPLATE_SHA256)

    // zip 头签名（中央目录扫用）
    private const val EOCD_SIG = 0x06054b50
    private const val ZIP64_EOCD_LOCATOR_SIG = 0x07064b50
    private const val CENTRAL_SIG = 0x02014b50
    private const val EOCD_FIXED_LEN = 22L
    private const val ZIP64_LOCATOR_LEN = 20L
    private const val CENTRAL_FIXED_LEN = 46L
    private const val EOCD_MAX_SCAN = 22L + 64 * 1024           // EOCD + 最大 comment

    /**
     * 外层包文件 → 解析产物。Path 输入（D4）：调用方先把来源字节有界拷到
     * 暂存文件（SAF/测试夹具统一走 Path），解析全程流式。
     */
    fun parse(
        fs: FileSystem,
        outerZip: Path,
        scratchDir: Path,
        fileNameHint: String? = null,
    ): ThemePackParseResult {
        return try {
            parseChecked(fs, outerZip, scratchDir, fileNameHint)
        } catch (e: ParseFail) {
            ThemePackParseResult.Err(e.error, e.detail)
        } catch (e: IOException) {
            ThemePackParseResult.Err(ThemePackError.IO, e.message ?: "io")
        } catch (e: Exception) {
            // 未分类异常（结构怪包触发的路径/解码边角）一律归 IO 兜底（D9）
            ThemePackParseResult.Err(ThemePackError.IO, e.message ?: e.toString())
        }
    }

    private fun parseChecked(
        fs: FileSystem,
        outerZip: Path,
        scratchDir: Path,
        fileNameHint: String?,
    ): ThemePackParseResult {
        // ── 外层存在性与体积（§4.3 外层 ≤32MiB；拷贝期在调用方，这里按落盘尺寸判） ──
        val meta = fs.metadataOrNull(outerZip)
            ?: fail(ThemePackError.IO, "outer zip missing: $outerZip")
        if (meta.isRegularFile != true) fail(ThemePackError.NOT_ZIP, "not a file: $outerZip")
        val totalBytes = meta.size ?: 0L
        if (totalBytes > MAX_OUTER_BYTES) {
            fail(ThemePackError.OVERSIZE, "outer zip $totalBytes > ${MAX_OUTER_BYTES}B")
        }

        // sha1 流式累计（§4.1 hash 型 packId 派生输入）
        val contentHashHex = sha1Hex(fs, outerZip)

        // ── 外层原始 entry 名录 + 护栏 ──
        val outerEntries = scanZipEntries(fs, outerZip, ThemePackError.NOT_ZIP)
        checkEntryGuards(outerEntries)

        val outerIsSkin = outerEntries.any { !it.isDirectory && it.normalized == "skin.zip" }
        val outerIsFlat = outerEntries.any { !it.isDirectory && it.normalized == "config_rule.txt" }

        val extracted = ExtractCounter()
        return if (outerIsSkin) {
            // ── 主路径：外层 → skin.zip → scratch → openZip ──
            fs.createDirectories(scratchDir)
            val scratch = scratchDir / "skin-${ByteString.of(*Random.nextBytes(8)).hex()}.zip"
            try {
                copyBounded(
                    fs, srcFs = openZipOrFail(fs, outerZip, ThemePackError.NOT_ZIP),
                    srcPath = "/".toPath() / rawNameOf(outerEntries, "skin.zip"),
                    dst = scratch, cap = MAX_INNER_BYTES, counter = null,
                    capError = ThemePackError.OVERSIZE,
                    capDetail = "skin.zip inflated > ${MAX_INNER_BYTES}B",
                )
                val innerEntries = scanZipEntries(fs, scratch, ThemePackError.NOT_ZIP)
                checkEntryGuards(innerEntries)
                val innerFs = openZipOrFail(fs, scratch, ThemePackError.NOT_ZIP)
                parseConfigLayer(fs, innerFs, innerEntries, extracted, outerZip,
                    fileNameHint, contentHashHex, totalBytes, innerLayer = true)
            } finally {
                runCatching { fs.delete(scratch) }
            }
        } else if (outerIsFlat) {
            // ── 容忍路径：外层直含 config_rule.txt ──
            val outerFs = openZipOrFail(fs, outerZip, ThemePackError.NOT_ZIP)
            parseConfigLayer(fs, outerFs, outerEntries, extracted, outerZip,
                fileNameHint, contentHashHex, totalBytes, innerLayer = false)
        } else {
            fail(ThemePackError.MISSING_INNER_SKIN, "no skin.zip nor root config_rule.txt")
        }
    }

    /**
     * config 所在层（内层 skin.zip 或平铺外层）→ config 解析 + 15 槽解算 +
     * 装饰白名单抽取 → [ThemePackDraft]。
     */
    private fun parseConfigLayer(
        fs: FileSystem,
        layerFs: FileSystem,
        entries: List<RawEntry>,
        extracted: ExtractCounter,
        outerZip: Path,
        fileNameHint: String?,
        contentHashHex: String,
        totalBytes: Long,
        innerLayer: Boolean,
    ): ThemePackParseResult {
        val configRaw = entries.firstOrNull { !it.isDirectory && it.normalized == "config_rule.txt" }
            ?: fail(
                ThemePackError.MISSING_CONFIG,
                if (innerLayer) "skin.zip 内无 config_rule.txt" else "外层无 config_rule.txt",
            )
        val configBytes = readEntry(layerFs, configRaw, MAX_CONFIG_BYTES, extracted,
            capFatal = true, capDetail = "config_rule.txt > ${MAX_CONFIG_BYTES}B")
        val configText = configBytes.utf8()

        // ── config 行解析（§3.1：trim；空行/无 = 跳；重复键 last-wins） ──
        val rawConfig = parseConfigLines(configText)
        if (rawConfig.isEmpty()) {
            fail(ThemePackError.CONFIG_UNREADABLE, "无可解析行")
        }

        // ── §3.5 逐槽候选链（visual-v3 §1 终表修正版）——Store 快照迁移共用
        //    [resolveColorSlots]；matchedKeyCount==0 在此翻译为 NO_MAPPABLE_KEYS ──
        val resolution = resolveColorSlots(rawConfig)
            ?: fail(ThemePackError.NO_MAPPABLE_KEYS, "config 无可映射键")
        val slots = resolution.slots

        // ── 装饰资产白名单 v2（decor-v2 §3 终表：单件槽直取链首命中；
        //    成对槽要求 {stem}_normal+{stem}_selected 双态齐备才发出，孤件不
        //    入成品照常记 skipped，槽位续探下一 stem——§3.4 成对门控） ──
        val skippedAssets = mutableListOf<String>()
        val decor = LinkedHashMap<String, ThemePackDecorAsset>()
        run {
            // stem 索引：res/drawable{,-hdpi,-xhdpi,-xxhdpi}/<stem>.<白名单 ext>
            //（`.9.png` 视作一个扩展名单元参与 stem 匹配——§3 注）；`.9.png`
            // 槽位准入（评审 L1 收口）：仅裁边槽（nav_bg/mini_player_bg）链内
            // stem 收 `.9.png`——直出槽（AsyncImage/paint）渲染无裁边，raw .9
            // 引导环会上屏；非准入 stem 的 `.9.png` 不索引 → 按未抽件落 skipped
            val stemIndex = HashMap<String, MutableList<RawEntry>>()
            for (e in entries) {
                if (e.isDirectory) continue
                val stem = decorStem(e.normalized) ?: continue
                if (isNinePatchName(e.normalized) && stem !in NINE_PATCH_STEMS) continue
                stemIndex.getOrPut(stem) { mutableListOf() } += e
            }
            // 槽位解算 → 发射单元（单件槽 1 键、成对槽 2 键——emit 序 = 槽表
            // 序，确定性）；成对槽双态齐备才胜出（§3.4 成对门控）
            val units = mutableListOf<List<Pair<String, RawEntry>>>()
            for ((key, row) in DECOR_SLOT_SINGLE) {
                for (stem in row.chain) {
                    val hit = stemIndex[stem]
                    if (!hit.isNullOrEmpty()) {
                        units += listOf(
                            key to hit.maxByOrNull { densityRank(it.normalized) }!!,
                        )
                        break                                   // 链首命中即取
                    }
                }
            }
            for ((slot, chain) in DECOR_SLOT_PAIRED) {
                for (stem in chain) {
                    val normal = stemIndex["${stem}_normal"]
                    val selected = stemIndex["${stem}_selected"]
                    if (!normal.isNullOrEmpty() && !selected.isNullOrEmpty()) {
                        units += listOf(
                            "${slot}_normal" to
                                normal.maxByOrNull { densityRank(it.normalized) }!!,
                            "${slot}_selected" to
                                selected.maxByOrNull { densityRank(it.normalized) }!!,
                        )
                        break                                   // 双态齐备才胜出
                    }
                }
            }
            // 抽取：单元内读齐再提交——成对原子发射（评审 M1：件数帽按整单
            // 元判，任一员被帽/超件拦下整单元不发，杜绝 normal 发而 selected
            // 被截的半对落盘）；skipped = res/drawable* 下一切未抽件（未命中
            // 件/密度落选件/链落选件/成对孤件/成对弃件/超帽件/指纹闸件同口径
            // 记账——§9）
            val emitCap = decorEmitCapOverride ?: MAX_DECOR_FILES
            val emitted = HashSet<RawEntry>()
            // 同一 zip entry 被多槽复用（如 lyrics_bg 回落 player_theme_bg）时只解压一次，避免双倍驻留与双倍计额
            val entryCache = HashMap<RawEntry, ByteString>()
            unitLoop@ for (unit in units) {
                if (decor.size + unit.size > emitCap) continue  // 成对槽 2 键共进退
                // §0#8（v5 C-9）：loaded 三元组化 (key, entry, asset)——指纹闸
                // 剔除后仅幸存 entry 计 emitted，闸件自动落 skippedAssets
                val loaded = mutableListOf<Triple<String, RawEntry, ThemePackDecorAsset>>()
                for ((key, entry) in unit) {
                    val cached = entryCache[entry]
                    val bytes = if (cached != null) {
                        cached
                    } else {
                        val path = "/".toPath() / entry.rawName
                        val size = runCatching { layerFs.metadataOrNull(path)?.size }.getOrNull()
                        if (size != null && size > MAX_DECOR_BYTES) {
                            continue@unitLoop                       // 单件 >8MiB → 整单元弃（非致命）
                        }
                        try {
                            readEntry(layerFs, entry, MAX_DECOR_BYTES, extracted,
                                capFatal = false, capDetail = "")
                        } catch (e: PerCapExceeded) {
                            continue@unitLoop                       // 流式超限同口径整单元弃
                        }.also { entryCache[entry] = it }
                    }
                    loaded += Triple(
                        key, entry,
                        ThemePackDecorAsset(
                            decorFileName(key, entry.normalized),
                            bytes,
                            // v7 P-0：仅 .9.png 名件参与 npTc 解析（零 IO——字节已在
                            // 内存；entry 路径密度限定词在此唯一存续 → densityScale）。
                            // npTc 缺席/校验失败 → ninePatch=null 资产照常发射
                            //（「伪 .9.png」回落策略在发射侧闭环）
                            ninePatch = if (isNinePatchName(entry.normalized)) {
                                parseNinePatchChunk(bytes, drawableDensityScale(entry.normalized))
                            } else {
                                null
                            },
                        ),
                    )
                }
                // 公版指纹闸（C-9）：单元内任一胜出件 sha256 命中模板表即
                // 整槽不发、不续探链尾（取舍见 [GENERIC_TEMPLATE_SHA256] 表注）
                // ——any-hit 全清口径：成对槽（tab_*）任一员命中两员同弃，
                // 不发半对；被闸 entry 不进 emitted → 自动落 skippedAssets 记账
                if (loaded.any { isGenericTemplateAsset(it.third.bytes) }) loaded.clear()
                for ((key, _, asset) in loaded) decor[key] = asset
                emitted += loaded.map { it.second }
            }
            for (e in entries) {
                if (!e.isDirectory && e.normalized.startsWith("res/drawable") &&
                    e !in emitted
                ) {
                    skippedAssets += e.normalized
                }
            }
        }

        // ── §4.1 packId / displayName / qqPackId ──
        val baseName = fileNameHint?.substringAfterLast('/')?.substringAfterLast('\\')
        val stem = baseName?.substringBeforeLast('.', missingDelimiterValue = baseName)
            ?.takeIf { it.isNotEmpty() }
        val qqStem = stem?.takeIf { it.matches(Regex("\\d{5,10}")) }
        val packId = qqStem?.let { "qq$it" } ?: "p${contentHashHex.take(12)}"
        val qqPackId = qqStem
        val displayName = stem
            // char-wise 白名单（\p{L}∪\p{N}∪"._-" → 其余 '_'）——不走 regex：
            // K/N regex 引擎对 `\p{...}` 一般类目后接 `._-` 尾的类解析有平台
            // 分歧（`.`/`-` 被静默剔除，iOS 实测钉测对拍；ASCII 类后正常）；
            // `isLetter`=\p{L}（JVM Character / K/N ICU 同判据），
            // category∈{Nd,Nl,No}=\p{N}——双端逐字同语义
            ?.map { ch -> if (ch.isDisplayNameChar()) ch else '_' }
            ?.joinToString("")
            ?.takeIf { it.isNotEmpty() && it.any(Char::isLetterOrDigit) }
            ?.takeIf { !it.matches(Regex("\\d+")) }
            ?.takeIf {
                !it.equals("skin", true) && !it.equals("download", true) &&
                    !it.equals("theme", true)
            }
            ?.take(24)
            ?: qqPackId?.let { "QQ 皮肤 #$it" }
            ?: "主题包 ${packId.takeLast(6)}"

        val scheme = PixelColorScheme(
            pxBg = Color(slots.getValue("pxBg")),
            pxSurface = Color(slots.getValue("pxSurface")),
            pxSurfaceHi = Color(slots.getValue("pxSurfaceHi")),
            pxPrimary = Color(slots.getValue("pxPrimary")),
            pxPrimaryDim = Color(slots.getValue("pxPrimaryDim")),
            pxOnPrimary = Color(slots.getValue("pxOnPrimary")),
            pxText = Color(slots.getValue("pxText")),
            pxTextDim = Color(slots.getValue("pxTextDim")),
            pxBorder = Color(slots.getValue("pxBorder")),
            pxBorderHi = Color(slots.getValue("pxBorderHi")),
            pxError = Color(slots.getValue("pxError")),
            pxWarn = Color(slots.getValue("pxWarn")),
            pxInfo = Color(slots.getValue("pxInfo")),
            pxScrim = Color(slots.getValue("pxScrim")),
            pxShadow = Color(slots.getValue("pxShadow")),
        )
        val draft = ThemePackDraft(
            packId = packId,
            displayName = displayName,
            qqPackId = qqPackId,
            isDark = resolution.isDark,
            panelIsDark = resolution.panelIsDark,
            colors = scheme,
            colorSlots = slots,
            decor = decor,
            rawConfig = rawConfig,
            contentHashHex = contentHashHex,
            matchedKeyCount = resolution.matchedKeyCount,
            skippedAssets = skippedAssets,
            totalBytes = totalBytes,
        )
        draft.rawConfigText = configText
        return ThemePackParseResult.Ok(draft)
    }

    /**
     * §3.1 config 行解析共用件——trim；空行/无 `=`/空键跳；重复键 last-wins。
     * 抽出供 parse 主路径与 §3（visual-v3）快照迁移的归档件复读共用；
     * 无可解析行 → 空 Map（语义判定留给调用方）。
     */
    internal fun parseConfigLines(configText: String): Map<String, String> {
        val rawConfig = LinkedHashMap<String, String>()
        for (line in configText.removePrefix("\uFEFF").split('\n')) {
            val t = line.trim()
            if (t.isEmpty()) continue
            val eq = t.indexOf('=')
            if (eq < 0) continue
            val key = t.substring(0, eq).trim()
            if (key.isEmpty()) continue
            rawConfig[key] = t.substring(eq + 1).trim()
        }
        return rawConfig
    }

    /**
     * §3.5/§1 终表（visual-v3）15 槽解算产物——parse 主路径与 Store
     * `schemaVersion<2` 快照迁移共用（§3：归档 `config_rule.txt` 重跑本函数
     * 换新色板）。`slots` 键域 = [THEME_PACK_SLOT_NAMES] 全 15 槽。
     */
    internal class ColorResolution(
        val slots: Map<String, Long>,           // 15 槽名 → ARGB Long
        val isDark: Boolean,                    // §3.3 底景轴：luma(pxBg) < 128
        val panelIsDark: Boolean,               // §3.3 面板轴：luma(pxSurface) < 128
        val matchedKeyCount: Int,               // §3.6：消费 config 键（或派生自消费键槽）的槽数
    )

    /**
     * §1 终表（visual-v3）15 槽候选链解算——`rawConfig` 键值原文 → 色板+双轴+
     * 命中计数。`matchedKeyCount == 0` → null（parse 路径翻译为
     * NO_MAPPABLE_KEYS；迁移路径翻译为保旧快照）。
     *
     * v3 修正项（§0 对照表）：pxBg 改 skin_floor_color 优先（壁纸包
     * `back_color=#000000` 恒哨兵，直取会令 isDark 连环误判）；pxSurfaceHi
     * 链序改 search_content 优先（#26000000 叠色曾把面板压成脏灰紫）；
     * pxInfo 加 WCAG 对比度闸（白进度条在浅地板上隐形）。
     *
     * §1 评审增补（F2）：floor 半透明防御——pxBg 槽 floor 候选须 α≥0xC0
     * （近不透明才配作基板），否则跳 back_color；pxSurface 槽 floor 无门槛，
     * 半透明按 over(pxBg) 合成（叠染即面板色）。
     */
    internal fun resolveColorSlots(rawConfig: Map<String, String>): ColorResolution? {
        // 颜色候选视图：仅收集语法合法且 α≥0x08 的值（§3.1/§3.5 候选门槛）
        val colors = HashMap<String, Long>()
        for ((k, v) in rawConfig) {
            parseColorValue(v)?.takeIf { alphaOf(it) >= 0x08 }?.let { colors[k] = it }
        }
        fun cand(key: String): Long? = colors[key]
        // F2（§1 评审增补）：近不透明门槛候选——作基板的候选必须 α≥门槛，
        // 半透明值判缺走链尾（防 opaque() 丢 α 把好包轴翻错）
        fun candOpaque(key: String, minAlpha: Int = 0xC0): Long? =
            colors[key]?.takeIf { alphaOf(it) >= minAlpha }

        // ── §3.5 逐槽候选链（带 keyHit 标记——matchedKeyCount 语义见 §3.6 注） ──
        // §1 终表：floor 即内容地板色优先——壁纸包 back_color 恒哨兵黑（v3 #1）。
        // F2：floor 作基板必须近不透明（α≥0xC0）——`#08FFFFFF` 类半透明
        // floor 直取会丢 α 把 isDark 翻成 false 改坏好包；判缺走
        // back_color → lightskin → #FF000000，其叠染语义由 pxSurface 槽还原
        val pxBg = candOpaque("skin_floor_color")?.let { Slot(opaque(it), true) }
            ?: cand("back_color")?.let { Slot(opaque(it), true) }
            ?: cand("lightskin")?.let { Slot(opaque(it), true) }
            ?: Slot(0xFF000000L, false)
        val isDark = luma(pxBg.value) < 128                 // §3.3 公式不动

        // F2：pxSurface 槽 floor 无 α 门槛——半透明 floor 语义=「面板色=叠染」，
        // 按映射哲学 composite：α=0xFF 直取（6048/6190 回归路径不变），否则
        // over(pxBg)（pxBg 已按上门槛解算完毕，链序不变）
        val pxSurface = cand("skin_floor_color")
            ?.let { Slot(if (alphaOf(it) >= 0xFF) opaque(it) else over(it, pxBg.value), true) }
            ?: cand("skin_common_listitem_bg_color")?.let { Slot(over(it, pxBg.value), true) }
            ?: cand("skin_mutil_minibg_color")?.let { Slot(over(it, pxBg.value), true) }
            ?: Slot(shade(pxBg.value, 0.06f), pxBg.keyHit)
        val panelIsDark = luma(pxSurface.value) < 128
        val builtin = if (panelIsDark) PixelDarkColors else PixelLightColors

        // §1 终表（v3 #4）：search_content 叠 floor 得浅紫面板——
        // list_header（#26000000 半透明黑）降为次选
        val pxSurfaceHi =
            cand("skin_search_content_color")?.let { Slot(over(it, pxSurface.value), true) }
                ?: cand("skin_list_header_bg_color")?.let { Slot(over(it, pxSurface.value), true) }
                ?: Slot(shade(pxSurface.value, 0.08f), pxSurface.keyHit)

        val pxPrimary = cand("skin_highlight_color")?.let { Slot(opaque(it), true) }
            ?: cand("skin_highlight_selected_color")?.let { Slot(opaque(it), true) }
            ?: cand("skin_banner_tips_color")?.let { Slot(opaque(it), true) }
            ?: Slot(argbOf(builtin.pxPrimary), false)

        val pxPrimaryDim = cand("skin_highlight_disabled_color")?.let { Slot(minA(it, 0x30), true) }
            ?: cand("skin_button_border_color")?.let { Slot(minA(it, 0x30), true) }
            ?: Slot(withAlpha(pxPrimary.value, 0.45f), pxPrimary.keyHit)

        val pxOnPrimary = cand("skin_button_text_color")?.let { Slot(textMainRule(it), true) }
            ?: Slot(contrastOn(pxPrimary.value), pxPrimary.keyHit)

        val pxText = cand("skin_text_main_color")?.let { Slot(textMainRule(it), true) }
            ?: cand("skin_text_songlistheader_color")?.let { Slot(textMainRule(it), true) }
            ?: Slot(contrastOn(pxSurface.value), pxSurface.keyHit)

        val pxTextDim = cand("skin_text_sub_color")?.let { Slot(minA(it, 0x60), true) }
            ?: cand("skin_text_guide_color")?.let { Slot(minA(it, 0x60), true) }
            ?: cand("skin_text_gray_color")?.let { Slot(minA(it, 0x60), true) }
            ?: Slot(
                mix(pxText.value, pxSurface.value, 0.45f),
                pxText.keyHit || pxSurface.keyHit,
            )

        // §1 终表（v4 #12）：pxBorder 链末端对比度地板——`skin_divider_color`
        // 5%α 档（#0D…）over pxSurface 后 ≈面板本色（6048 实测对比 ~1.06），
        // 未选 Radio/关态 Switch/卡边全隐形；败闸改取 mix(pxText, pxSurface,
        // 0.35) 提对比。keyHit 取两源或——闸后重取不沿用链标记（同 pxInfo 闸
        // 口径）。地板就地结算于 pxBorder 声明后，pxBorderHi 链不读它不涉。
        // 地板产出须 opaque：mix 逐通道含 α，pxText 经 textMainRule 可保
        // α≥0x40 半透明值，不 `or 0xFF000000` 会把泄漏 α 带进描边槽。
        var pxBorder = cand("skin_divider_color")?.let { Slot(over(it, pxSurface.value), true) }
            ?: cand("skin_button_border_color")?.let { Slot(over(it, pxSurface.value), true) }
            ?: Slot(shade(pxSurface.value, 0.18f), pxSurface.keyHit)
        if (contrastRatio(pxBorder.value, pxSurface.value) < 1.15) {
            pxBorder = Slot(
                mix(pxText.value, pxSurface.value, 0.35f) or 0xFF000000L,
                pxText.keyHit || pxSurface.keyHit,
            )
        }

        val pxBorderHi = cand("skin_highlight_selected_color")?.let { Slot(opaque(it), true) }
            ?: cand("skin_button_border_color")?.let { Slot(opaque(it), true) }
            ?: Slot(pxPrimary.value, pxPrimary.keyHit)

        // pxError：无 QQ 源键——直接取 builtin；panelIsDark 轴保证亮面板上拿到 #B3261E
        val pxError = Slot(argbOf(builtin.pxError), false)

        val pxWarn = cand("skin_banner_tips_color")?.let { Slot(opaque(it), true) }
            ?: Slot(argbOf(builtin.pxWarn), false)

        // §1 终表（v3 #6）：原链命中后过对比度闸——浅面板上白进度条隐形；
        // 败闸先试 skin_highlight_color，仍不达标则 mix(pxPrimary, pxText, 0.5)。
        // keyHit = 真正产出值那一步的命中标记（闸后重取不沿用链标记）。
        var pxInfo = cand("skin_progress_left_color")?.let { Slot(opaque(it), true) }
            ?: cand("skin_progress_load_color")?.let { Slot(opaque(it), true) }
            ?: cand("skin_highlight_selected_color")?.let { Slot(opaque(it), true) }
            ?: Slot(argbOf(builtin.pxInfo), false)
        if (contrastRatio(pxInfo.value, pxSurface.value) < 1.8) {
            pxInfo = cand("skin_highlight_color")
                ?.let { Slot(opaque(it), true) }
                ?.takeIf { contrastRatio(it.value, pxSurface.value) >= 1.8 }
                ?: Slot(
                    opaque(mix(pxPrimary.value, pxText.value, 0.5f)),
                    pxPrimary.keyHit || pxText.keyHit,
                )
        }

        val pxScrim = cand("skin_mask_color")?.let { Slot(minA(it, 0x60), true) }
            ?: cand("skin_sub_mask_color")?.let { Slot(minA(it, 0x60), true) }
            ?: Slot(0x9E000000L, false)

        val pxShadow = if (isDark) {
            Slot(0xFF000000L, pxBg.keyHit)
        } else {
            // §3.5 亮包软影：mix(#000000, pxText, 0.30).copy(alpha=0.30)
            Slot(withAlpha(mix(0xFF000000L, pxText.value, 0.30f), 0.30f), pxText.keyHit)
        }

        // matchedKeyCount = 消费了 config 键（或派生自消费键槽位）的槽数——
        // §3.6 走查：样例 14/15（仅 pxError 恒 builtin）；空 config → 0 → 调用方判败
        val slots = listOf(
            "pxBg" to pxBg, "pxSurface" to pxSurface, "pxSurfaceHi" to pxSurfaceHi,
            "pxPrimary" to pxPrimary, "pxPrimaryDim" to pxPrimaryDim,
            "pxOnPrimary" to pxOnPrimary, "pxText" to pxText, "pxTextDim" to pxTextDim,
            "pxBorder" to pxBorder, "pxBorderHi" to pxBorderHi, "pxError" to pxError,
            "pxWarn" to pxWarn, "pxInfo" to pxInfo, "pxScrim" to pxScrim,
            "pxShadow" to pxShadow,
        )
        val matchedKeyCount = slots.count { it.second.keyHit }
        if (matchedKeyCount == 0) return null

        return ColorResolution(
            slots = slots.associate { (n, s) -> n to s.value },
            isDark = isDark,
            panelIsDark = panelIsDark,
            matchedKeyCount = matchedKeyCount,
        )
    }

    // ── §3.1/§3.2 颜色模型（内部统一 ARGB Long 运算） ──

    /** `over(fg, bg)`——composite-over：out.rgb = fg.rgb·α + bg.rgb·(1-α)，out.α=1（§3.2 立论函数） */
    private fun over(fg: Long, bg: Long): Long {
        val fa = alphaOf(fg) / 255f
        val r = (redOf(fg) * fa + redOf(bg) * (1 - fa)).roundToInt().coerceIn(0, 255)
        val g = (greenOf(fg) * fa + greenOf(bg) * (1 - fa)).roundToInt().coerceIn(0, 255)
        val b = (blueOf(fg) * fa + blueOf(bg) * (1 - fa)).roundToInt().coerceIn(0, 255)
        return argb(0xFF, r, g, b)
    }

    private fun opaque(c: Long): Long = c or 0xFF000000L

    /** `minA(c, a)`——α 抬底（rgb 不动）；byte 档 */
    private fun minA(c: Long, minAlpha: Int): Long {
        val a = maxOf(alphaOf(c), minAlpha)
        return (c and 0x00FFFFFFL) or (a.toLong() shl 24)
    }

    /** `mix(a, b, t)`——ARGB 逐通道线性插值（t=0→a）；仅作无源槽派生兜底 */
    private fun mix(a: Long, b: Long, t: Float): Long {
        fun ch(x: Long, y: Long) = (x * (1 - t) + y * t).roundToInt().coerceIn(0, 255)
        return argb(
            ch(alphaOf(a).toLong(), alphaOf(b).toLong()),
            ch(redOf(a).toLong(), redOf(b).toLong()),
            ch(greenOf(a).toLong(), greenOf(b).toLong()),
            ch(blueOf(a).toLong(), blueOf(b).toLong()),
        )
    }

    /** `luma(c)` = (299r + 587g + 114b)/1000（sRGB 字节域） */
    private fun luma(c: Long): Int =
        (299 * redOf(c) + 587 * greenOf(c) + 114 * blueOf(c)) / 1000

    /**
     * `contrastRatio(a, b)`——WCAG 对比度 (L浅+0.05)/(L深+0.05)，∈[1,21]
     * （§1 终表 pxInfo 闸专用；纯 commonMain 运算，α 不参与——槽值已 opaque）。
     */
    private fun contrastRatio(a: Long, b: Long): Double {
        val la = relativeLuminance(a)
        val lb = relativeLuminance(b)
        return (maxOf(la, lb) + 0.05) / (minOf(la, lb) + 0.05)
    }

    /** WCAG 相对亮度：0.2126R + 0.7152G + 0.0722B（通道 sRGB→linear 分段线性化） */
    private fun relativeLuminance(c: Long): Double {
        fun ch(v: Int): Double {
            val s = v / 255.0
            return if (s <= 0.04045) s / 12.92 else ((s + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * ch(redOf(c)) + 0.7152 * ch(greenOf(c)) + 0.0722 * ch(blueOf(c))
    }

    /** `contrastOn(c)`：借内置亮/暗文字色（阈值 140 偏亮侧） */
    private fun contrastOn(c: Long): Long =
        if (luma(c) >= 140) 0xFF1A2415L else 0xFFF4FCEBL

    /** `shade(c, t)`——沿面板明度方向微调（surfaceHi/border 的无源派生） */
    private fun shade(c: Long, t: Float): Long =
        if (luma(c) >= 128) mix(c, 0xFF000000L, t) else mix(c, 0xFFFFFFFFL, t)

    /** 文字族主文字规则（§3.4）：α 保留；α<0x40 → opaque（防隐形） */
    private fun textMainRule(c: Long): Long = if (alphaOf(c) >= 0x40) c else opaque(c)

    private fun withAlpha(c: Long, alphaFloat: Float): Long {
        val a = (alphaFloat * 255f).roundToInt().coerceIn(0, 255)
        return (c and 0x00FFFFFFL) or (a.toLong() shl 24)
    }

    private fun alphaOf(c: Long): Int = ((c ushr 24) and 0xFF).toInt()
    private fun redOf(c: Long): Int = ((c ushr 16) and 0xFF).toInt()
    private fun greenOf(c: Long): Int = ((c ushr 8) and 0xFF).toInt()
    private fun blueOf(c: Long): Int = (c and 0xFF).toInt()
    private fun argb(a: Int, r: Int, g: Int, b: Int): Long =
        (a.toLong() shl 24) or (r.toLong() shl 16) or (g.toLong() shl 8) or b.toLong()

    private fun argbOf(c: Color): Long = c.toArgb().toLong() and 0xFFFFFFFFL

    /**
     * 颜色值语法（§3.1）：`#aarrggbb`/`#rrggbb` 直取；裸 6/8 位十六进制容忍
     * （`theme_type=2` 等裸十进制/其他长度 → null，留 rawConfig 不视作颜色）。
     */
    private fun parseColorValue(raw: String): Long? {
        var v = raw.trim()
        if (v.startsWith("#")) v = v.substring(1)
        if (v.length != 6 && v.length != 8) return null
        val n = v.toULongOrNull(16) ?: return null
        return if (v.length == 6) 0xFF000000L or n.toLong() else n.toLong() and 0xFFFFFFFFL
    }

    // ── zip 中央目录原始名录扫（护栏用；不 inflate） ──

    private class RawEntry(val rawName: String, val normalized: String, val isDirectory: Boolean)

    private class ExtractCounter(var total: Long = 0L)
    private class ParseFail(val error: ThemePackError, val detail: String) : Exception(detail)
    private class PerCapExceeded : Exception()

    private fun fail(error: ThemePackError, detail: String): Nothing = throw ParseFail(error, detail)

    /** EOCD 尾扫 + 中央目录头走查——只取原始 entry 名与目录位；坏结构抛 IOException */
    private fun scanZipEntries(
        fs: FileSystem,
        zipPath: Path,
        notZipError: ThemePackError,
    ): List<RawEntry> {
        // 注：okio 类型在 Kotlin/Native 侧非 AutoCloseable——`use` 不可用，统一 try/finally
        val handle = fs.openReadOnly(zipPath)
        try {
                val size = handle.size()
                if (size < EOCD_FIXED_LEN) throw IOException("not a zip: size=$size")
                val tailLen = minOf(size, EOCD_MAX_SCAN)
                val tailSrc = handle.source(size - tailLen).buffer()
                val tail = try {
                    tailSrc.readByteArray(tailLen)
                } finally {
                    tailSrc.close()
                }
                var eocdIdx = -1
                var i = tail.size - EOCD_FIXED_LEN.toInt()
                while (i >= 0) {
                    if (tail[i] == 0x50.toByte() && tail[i + 1] == 0x4B.toByte() &&
                        tail[i + 2] == 0x05.toByte() && tail[i + 3] == 0x06.toByte()
                    ) {
                        val commentLen = (tail[i + 20].toInt() and 0xFF) or
                            ((tail[i + 21].toInt() and 0xFF) shl 8)
                        // Okio openZip locks onto the rightmost EOCD signature without checking
                        // trailing bytes, so fail closed on mismatch rather than continuing backward.
                        if (i + EOCD_FIXED_LEN.toInt() + commentLen != tail.size) {
                            throw IOException("not a zip: EOCD comment length mismatch")
                        }
                        eocdIdx = i
                        break
                    }
                    i--
                }
                if (eocdIdx < 0) throw IOException("not a zip: EOCD 缺失")
                val eocdFileOffset = size - tailLen + eocdIdx
                // Okio unconditionally probes eocdOffset - 20 for a ZIP64 EOCD Locator and
                // switches to the ZIP64 CD even when 32-bit EOCD fields are not 0xFFFF/0xFFFFFFFF.
                // Fail closed so scanZipEntries() and openZip() cannot disagree on the CD.
                if (eocdFileOffset >= ZIP64_LOCATOR_LEN) {
                    val locatorSrc = handle.source(eocdFileOffset - ZIP64_LOCATOR_LEN).buffer()
                    val locatorSig = try {
                        locatorSrc.readIntLe()
                    } finally {
                        locatorSrc.close()
                    }
                    if (locatorSig == ZIP64_EOCD_LOCATOR_SIG) {
                        throw IOException("unsupported zip: ZIP64")
                    }
                }
                val eocd = Buffer().write(tail, eocdIdx, tail.size - eocdIdx)
                if (eocd.readIntLe() != EOCD_SIG) throw IOException("not a zip: bad EOCD sig")
                val disk = eocd.readShortLe().toInt() and 0xFFFF
                val cdDisk = eocd.readShortLe().toInt() and 0xFFFF
                val entriesDisk = eocd.readShortLe().toLong() and 0xFFFF
                val entryCount = eocd.readShortLe().toLong() and 0xFFFF
                val cdSize = eocd.readIntLe().toLong() and 0xFFFFFFFFL
                val cdOffset = eocd.readIntLe().toLong() and 0xFFFFFFFFL
                if (disk != 0 || cdDisk != 0 || entriesDisk != entryCount) {
                    throw IOException("unsupported zip: spanned")
                }
                if (cdOffset > eocdFileOffset || cdSize > eocdFileOffset - cdOffset) {
                    throw IOException("not a zip: central directory out of range")
                }
                if (entryCount > MAX_ENTRIES) {
                    fail(ThemePackError.ENTRY_OVERFLOW, "entries=$entryCount > $MAX_ENTRIES")
                }
                val cdEnd = cdOffset + cdSize
                var cdPos = cdOffset
                val entries = mutableListOf<RawEntry>()
                val src = handle.source(cdOffset).buffer()
                try {
                    repeat(entryCount.toInt()) {
                        if (cdPos + CENTRAL_FIXED_LEN > cdEnd) {
                            throw IOException("bad zip: central directory truncated")
                        }
                        if (src.readIntLe() != CENTRAL_SIG) {
                            throw IOException("bad zip: central sig")
                        }
                        src.skip(24)                            // 至 nameLen 前
                        val nameLen = src.readShortLe().toInt() and 0xFFFF
                        val extraLen = src.readShortLe().toInt() and 0xFFFF
                        val commentLen = src.readShortLe().toInt() and 0xFFFF
                        val entryBytes = CENTRAL_FIXED_LEN + nameLen + extraLen + commentLen
                        if (cdPos + entryBytes > cdEnd) {
                            throw IOException("bad zip: central entry out of bounds")
                        }
                        src.skip(12)                            // diskStart(2)+intAttr(2)+extAttr(4)+localOff(4)
                        // 读名称前即截断超长 entry（UTF-8 至多 4 字节/字符），防构造巨名瞬时 OOM
                        if (nameLen > MAX_ENTRY_NAME * 4) {
                            fail(ThemePackError.UNSAFE_ENTRY_PATH, "entry name too long ($nameLen bytes)")
                        }
                        val name = src.readUtf8(nameLen.toLong())
                        src.skip(extraLen.toLong() + commentLen.toLong())
                        cdPos += entryBytes
                        val normalized = normalizeEntryName(name)
                        entries += RawEntry(name, normalized, name.endsWith("/"))
                    }
                } finally {
                    src.close()
                }
                return entries
        } catch (e: ParseFail) {
            throw e
        } catch (e: IOException) {
            fail(notZipError, e.message ?: "zip scan fail: $zipPath")
        } catch (e: Exception) {
            fail(notZipError, e.message ?: "zip scan fail: $zipPath")
        } finally {
            handle.close()
        }
    }

    /**
     * §4.3 entry 名 normalize：`\`→`/`、折叠重复 `/`、去 `./` 段。
     * 返回 null 形态不另设——归一化结果供匹配用；安全性判在 [checkEntryGuards]。
     */
    private fun normalizeEntryName(name: String): String {
        val unix = name.replace('\\', '/')
        return unix.split('/').filter { it.isNotEmpty() && it != "." }.joinToString("/")
    }

    /** §4.3 每层护栏：entry 数 ≤2048；名归一化后禁 `..`/绝对路径/反斜杠起始、≤240 字符 */
    private fun checkEntryGuards(entries: List<RawEntry>) {
        if (entries.size > MAX_ENTRIES) {
            fail(ThemePackError.ENTRY_OVERFLOW, "entries=${entries.size} > $MAX_ENTRIES")
        }
        for (e in entries) {
            if (e.rawName.length > MAX_ENTRY_NAME) {
                fail(ThemePackError.UNSAFE_ENTRY_PATH, "name > $MAX_ENTRY_NAME: ${e.rawName.take(40)}")
            }
            val unix = e.rawName.replace('\\', '/')
            // 前导 `/`（含原始反斜杠起始，已归一）= 绝对路径；`..` 段 = 逃逸
            if (unix.startsWith("/")) {
                fail(ThemePackError.UNSAFE_ENTRY_PATH, "absolute entry: ${e.rawName}")
            }
            if (unix.split('/').any { it == ".." }) {
                fail(ThemePackError.UNSAFE_ENTRY_PATH, "traversal entry: ${e.rawName}")
            }
            // Windows 卷标形绝对路径（C:/…）同禁
            if (unix.length >= 2 && unix[1] == ':' && unix[0].isLetter()) {
                fail(ThemePackError.UNSAFE_ENTRY_PATH, "drive-letter entry: ${e.rawName}")
            }
        }
    }

    private fun openZipOrFail(fs: FileSystem, zipPath: Path, error: ThemePackError): FileSystem =
        try {
            openZipFileSystem(fs, zipPath)
        } catch (e: IOException) {
            fail(error, e.message ?: "openZip fail: $zipPath")
        }

    private fun rawNameOf(entries: List<RawEntry>, normalized: String): String =
        entries.first { !it.isDirectory && it.normalized == normalized }.rawName

    /**
     * zip 视图内单件 → ByteString，双帽计数：单件 cap 越界抛 [PerCapExceeded]
     *（capFatal=false）或 [ParseFail]`(OVERSIZE)`（capFatal=true）；全局
     * 抽取总量 >64MiB 恒 OVERSIZE。
     */
    private fun readEntry(
        layerFs: FileSystem,
        entry: RawEntry,
        perCap: Long,
        extracted: ExtractCounter,
        capFatal: Boolean,
        capDetail: String,
    ): ByteString {
        val path = "/".toPath() / entry.rawName
        val buf = Buffer()
        val src = layerFs.source(path).buffer()
        try {
            while (true) {
                val n = src.read(buf, COPY_CHUNK.toLong())
                if (n == -1L) break
                extracted.total += n
                if (extracted.total > MAX_EXTRACTED_TOTAL) {
                    fail(ThemePackError.OVERSIZE, "extracted total > ${MAX_EXTRACTED_TOTAL}B")
                }
                if (buf.size > perCap) {
                    if (capFatal) fail(ThemePackError.OVERSIZE, capDetail)
                    throw PerCapExceeded()
                }
            }
        } finally {
            src.close()
        }
        return buf.readByteString()
    }

    /** srcFs 内 srcPath → dst 有界拷贝（skin.zip 解出；cap 越界 → capError） */
    private fun copyBounded(
        fs: FileSystem,
        srcFs: FileSystem,
        srcPath: Path,
        dst: Path,
        cap: Long,
        counter: ExtractCounter?,
        capError: ThemePackError,
        capDetail: String,
    ) {
        val sink = fs.sink(dst).buffer()
        try {
            val src = srcFs.source(srcPath).buffer()
            try {
                var written = 0L
                val buf = Buffer()
                while (true) {
                    val n = src.read(buf, COPY_CHUNK.toLong())
                    if (n == -1L) break
                    written += n
                    if (written > cap) fail(capError, capDetail)
                    if (counter != null) {
                        counter.total += n
                        if (counter.total > MAX_EXTRACTED_TOTAL) {
                            fail(ThemePackError.OVERSIZE, "extracted total > ${MAX_EXTRACTED_TOTAL}B")
                        }
                    }
                    sink.write(buf, n)
                }
            } finally {
                src.close()
            }
        } finally {
            sink.close()
        }
    }

    /** 外层 zip sha1 流式累计（§4.1 packId 派生输入；ByteString.sha1 同款算法） */
    private fun sha1Hex(fs: FileSystem, path: Path): String {
        val raw = fs.source(path)
        try {
            // hash 属性挂在 HashingSource 本体（buffer() 包装后类型即丢）
            val hs = HashingSource.sha1(raw)
            hs.buffer().readAll(blackholeSink())
            return hs.hash.hex()
        } finally {
            raw.close()
        }
    }

    /** §4.4 drawable 目录密度优先级：xxxhdpi > xxhdpi > xhdpi > hdpi > mdpi/drawable */
    private fun densityRank(normalized: String): Int =
        when (normalized.split('/').getOrNull(1)) {
            "drawable-xxxhdpi" -> 4
            "drawable-xxhdpi" -> 3
            "drawable-xhdpi" -> 2
            "drawable-hdpi" -> 1
            "drawable-mdpi", "drawable" -> 0
            else -> -1
        }

    /**
     * 白名单终表（decor-v2 §3）——单件槽行：源 stem 候选链（首个命中即取，
     * 未取件记 skippedAssets）+ `.9.png` 准入标记（评审 L1 收口：仅渲染侧
     * 走引导环内缩裁边的槽可收 `.9.png`——nav_bg（navbg-tile 起
     * `paintDecorFitHeightTile` 平铺；fix-round1：内缩量按 npTc 在场性
     * 折叠——raw 原件 1px、aapt 成品 0）/mini_player_bg
     *（`paintDecorBackground`）；直出 AsyncImage/paint 槽
     * 收 .9 会带 1px 引导环上屏）。
     */
    private class SingleSlotRow(val chain: List<String>, val allowNinePatch: Boolean)

    private val DECOR_SLOT_SINGLE = linkedMapOf(
        "main_bg" to SingleSlotRow(listOf("main_bg"), allowNinePatch = false),
        "player_theme_bg" to SingleSlotRow(listOf("player_theme_bg"), allowNinePatch = false),
        // §2（v3 #11）：歌词屏底图——player_theme_bg 兼作链尾兜底（同件可再
        // 以 lyrics_bg 键发一份，skipped 去重不重复计）
        "lyrics_bg" to SingleSlotRow(
            listOf("player_theme_lyric_bg", "player_theme_bg"), allowNinePatch = false,
        ),
        "nav_bg" to SingleSlotRow(
            // §2（v3 #7）：skin_minibar_bg = QQ 原生「迷你条+底栏」整带底图
            //（750×253 蕾丝合带）——旧序把全透明 navigation_bg 排在蕾丝带前
            listOf("skin_minibar_bg", "navigation_bg", "skin_common_tab_img"),
            allowNinePatch = true,
        ),
        "mini_player_bg" to SingleSlotRow(
            listOf("skin_mini_player_bg", "minibar_bg"), allowNinePatch = true,
        ),
        "mini_cover" to SingleSlotRow(
            listOf("minibar_album_default", "player_albumcover_default"),
            allowNinePatch = false,
        ),
        // §2（v3 #8）：260×40 挂件条（6190 音符星兔），探出胶囊右上缘
        "mini_pendant" to SingleSlotRow(
            listOf("skin_mini_player_pendant"), allowNinePatch = false,
        ),
        // §1（v4 #10）：播放页单件装饰——运输键/滑块 thumb/封面占位，全部直出
        // 槽（恒拒 .9.png，L1 口径同 mini_cover）。prev 链收 QQ 两代词表
        //（pre→pre_normal→prev→prev_normal）。player_cover_default 与
        // mini_cover 共享 player_albumcover_default 链尾——同件双键各发一份
        //（emitted 去重不重复计 skipped，同 lyrics_bg/player_theme_bg 口径）
        "player_play" to SingleSlotRow(
            listOf("player_btn_play", "player_btn_play_normal"),
            allowNinePatch = false,
        ),
        "player_pause" to SingleSlotRow(
            listOf("player_btn_pause", "player_btn_pause_normal"),
            allowNinePatch = false,
        ),
        "player_prev" to SingleSlotRow(
            listOf(
                "player_btn_pre", "player_btn_pre_normal",
                "player_btn_prev", "player_btn_prev_normal",
            ),
            allowNinePatch = false,
        ),
        "player_next" to SingleSlotRow(
            listOf("player_btn_next", "player_btn_next_normal"),
            allowNinePatch = false,
        ),
        "seek_thumb" to SingleSlotRow(
            listOf("player_seekbar_playback_thumb", "player_seekbar_thumb"),
            allowNinePatch = false,
        ),
        "player_cover_default" to SingleSlotRow(
            listOf("player_albumcover_default", "player_albumcover_bg"),
            allowNinePatch = false,
        ),
    )

    /** `.9.png` 准入 stem 域——由槽表 [SingleSlotRow.allowNinePatch] 派生（单一事实源） */
    private val NINE_PATCH_STEMS: Set<String> =
        DECOR_SLOT_SINGLE.values.filter { it.allowNinePatch }
            .flatMap { it.chain }.toSet()

    /**
     * 白名单终表（decor-v2 §3）——成对槽：槽名 → 源 stem 候选链。
     * stem S 命中条件 = `{S}_normal` 与 `{S}_selected` 均存在（各自独立密度
     * 择优，§3.4 成对门控）；胜出后发 `${slot}_normal`/`${slot}_selected` 两键。
     * 两链互斥不重叠（library 用 mine/home/5/1，archive 用 2/3/4/…——§3.2）。
     * 成对槽恒不收 `.9.png`（其 stem 不入 [NINE_PATCH_STEMS]——评审 L1）。
     */
    private val DECOR_SLOT_PAIRED = linkedMapOf(
        "tab_library" to
            listOf("skin_tab_mine", "skin_tab_home", "skin_tab_5", "skin_tab_1"),
        "tab_archive" to
            listOf(
                "skin_tab_2", "skin_tab_3", "skin_tab_4", "skin_tab_putoo",
                "skin_tab_live", "skin_tab_radio", "skin_tab_video",
            ),
    )

    /**
     * 白名单 stem 解析——`res/drawable{,-密度}/<stem>.<ext>` 返回 stem；
     * 扩展名白名单 `png|jpg|jpeg|webp` + `9.png`（后者视作一个扩展名单元——
     * `navigation_bg.9.png` 的 stem 是 `navigation_bg` 而非 `navigation_bg.9`）。
     * 非 drawable 三层路径/非白名单扩展名 → null。
     * `.9.png` 件能否入链由索引期 [NINE_PATCH_STEMS] 另判（L1），本函数只管形态。
     */
    private fun decorStem(normalized: String): String? {
        val segs = normalized.split('/')
        if (segs.size != 3 || segs[0] != "res") return null
        if (densityRank(normalized) < 0) return null
        val file = segs[2]
        val stem = if (file.lowercase().endsWith(".9.png")) {
            file.dropLast(".9.png".length)
        } else {
            when (file.substringAfterLast('.', "").lowercase()) {
                "png", "jpg", "jpeg", "webp" -> file.substringBeforeLast('.')
                else -> return null
            }
        }
        return stem.takeIf { it.isNotEmpty() }
    }

    /** `.9.png` 扩展名单元判定——与 [decorStem] 同口径（尾段小写后缀匹配） */
    private fun isNinePatchName(normalized: String): Boolean =
        normalized.lowercase().endsWith(".9.png")

    /**
     * 落盘名规范化 `<decor键>.<源扩展名>`（decor-v2 §4.1）——`.9.png` 双后缀
     * 保留（渲染侧裁边信号，§6.3）；扩展名归一小写。
     */
    private fun decorFileName(key: String, normalized: String): String {
        val file = normalized.substringAfterLast('/')
        return if (file.lowercase().endsWith(".9.png")) {
            "$key.9.png"
        } else {
            "$key.${file.substringAfterLast('.', "").lowercase()}"
        }
    }

    /**
     * displayName 白名单单字判定（\p{L}∪\p{N}∪"._-"）：
     * `isLetter` 覆盖 L* 全类目（CJK 保留，§4.1 显示名语义）；
     * `category` ∈ {Nd,Nl,No} 精确等价 \p{N}（含 ²Ⅻ 等非十进制数字）。
     */
    private fun Char.isDisplayNameChar(): Boolean =
        isLetter() ||
            category == CharCategory.DECIMAL_DIGIT_NUMBER ||
            category == CharCategory.LETTER_NUMBER ||
            category == CharCategory.OTHER_NUMBER ||
            this in "._-"

    /** §3.5 槽位解算结果（value=ARGB Long；keyHit=是否消费 config 键/派生自消费键槽） */
    private class Slot(val value: Long, val keyHit: Boolean)
}
