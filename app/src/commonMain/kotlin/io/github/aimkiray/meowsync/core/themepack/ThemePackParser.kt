package io.github.aimkiray.meowsync.core.themepack

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import io.github.aimkiray.meowsync.ui.pixel.PixelColorScheme
import io.github.aimkiray.meowsync.ui.pixel.PixelDarkColors
import io.github.aimkiray.meowsync.ui.pixel.PixelLightColors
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
    private const val MAX_CONFIG_BYTES = 64L * 1024             // config_rule.txt
    private const val MAX_DECOR_BYTES = 8L * 1024 * 1024        // 装饰图单件
    private const val MAX_DECOR_FILES = 4                       // 装饰图总数
    private const val COPY_CHUNK = 32 * 1024

    // zip 头签名（中央目录扫用）
    private const val EOCD_SIG = 0x06054b50
    private const val CENTRAL_SIG = 0x02014b50
    private const val EOCD_FIXED_LEN = 22L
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
        val rawConfig = LinkedHashMap<String, String>()
        var parseableLines = 0
        for (line in configText.split('\n')) {
            val t = line.trim().trimEnd('\r').trim()
            if (t.isEmpty()) continue
            val eq = t.indexOf('=')
            if (eq < 0) continue
            val key = t.substring(0, eq).trim()
            if (key.isEmpty()) continue
            parseableLines++
            rawConfig[key] = t.substring(eq + 1).trim()
        }
        if (parseableLines == 0) {
            fail(ThemePackError.CONFIG_UNREADABLE, "无可解析行")
        }

        // 颜色候选视图：仅收集语法合法且 α≥0x08 的值（§3.1/§3.5 候选门槛）
        val colors = HashMap<String, Long>()
        for ((k, v) in rawConfig) {
            parseColorValue(v)?.takeIf { alphaOf(it) >= 0x08 }?.let { colors[k] = it }
        }
        fun cand(key: String): Long? = colors[key]

        // ── §3.5 逐槽候选链（带 keyHit 标记——matchedKeyCount 语义见 §3.6 注） ──
        val pxBg = cand("back_color")?.let { Slot(opaque(it), true) }
            ?: cand("lightskin")?.let { Slot(opaque(it), true) }
            ?: Slot(0xFF000000L, false)
        val isDark = luma(pxBg.value) < 128

        val pxSurface = cand("skin_floor_color")?.let { Slot(opaque(it), true) }
            ?: cand("skin_common_listitem_bg_color")?.let { Slot(over(it, pxBg.value), true) }
            ?: cand("skin_mutil_minibg_color")?.let { Slot(over(it, pxBg.value), true) }
            ?: Slot(shade(pxBg.value, 0.06f), pxBg.keyHit)
        val panelIsDark = luma(pxSurface.value) < 128
        val builtin = if (panelIsDark) PixelDarkColors else PixelLightColors

        val pxSurfaceHi =
            cand("skin_list_header_bg_color")?.let { Slot(over(it, pxSurface.value), true) }
                ?: cand("skin_search_content_color")?.let { Slot(over(it, pxSurface.value), true) }
                ?: Slot(shade(pxSurface.value, 0.08f), pxSurface.keyHit)

        val pxPrimary = cand("skin_highlight_color")?.let { Slot(opaque(it), true) }
            ?: cand("skin_highlight_selected_color")?.let { Slot(opaque(it), true) }
            ?: cand("skin_banner_tips_color")?.let { Slot(opaque(it), true) }
            ?: Slot(argbOf(builtin.pxPrimary), false)

        val pxPrimaryDim = cand("skin_highlight_disabled_color")?.let { Slot(minA(it, 0x30), true) }
            ?: cand("skin_button_border_color")?.let { Slot(minA(it, 0x30), true) }
            ?: Slot(minA(pxPrimary.value, 0.45f), pxPrimary.keyHit)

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

        val pxBorder = cand("skin_divider_color")?.let { Slot(over(it, pxSurface.value), true) }
            ?: cand("skin_button_border_color")?.let { Slot(over(it, pxSurface.value), true) }
            ?: Slot(shade(pxSurface.value, 0.18f), pxSurface.keyHit)

        val pxBorderHi = cand("skin_highlight_selected_color")?.let { Slot(opaque(it), true) }
            ?: cand("skin_button_border_color")?.let { Slot(opaque(it), true) }
            ?: Slot(pxPrimary.value, pxPrimary.keyHit)

        // pxError：无 QQ 源键——直接取 builtin；panelIsDark 轴保证亮面板上拿到 #B3261E
        val pxError = Slot(argbOf(builtin.pxError), false)

        val pxWarn = cand("skin_banner_tips_color")?.let { Slot(opaque(it), true) }
            ?: Slot(argbOf(builtin.pxWarn), false)

        val pxInfo = cand("skin_progress_left_color")?.let { Slot(opaque(it), true) }
            ?: cand("skin_progress_load_color")?.let { Slot(opaque(it), true) }
            ?: cand("skin_highlight_selected_color")?.let { Slot(opaque(it), true) }
            ?: Slot(argbOf(builtin.pxInfo), false)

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
        // §3.6 走查：样例 14/15（仅 pxError 恒 builtin）；空 config → 0 → NO_MAPPABLE_KEYS
        val slots = listOf(
            "pxBg" to pxBg, "pxSurface" to pxSurface, "pxSurfaceHi" to pxSurfaceHi,
            "pxPrimary" to pxPrimary, "pxPrimaryDim" to pxPrimaryDim,
            "pxOnPrimary" to pxOnPrimary, "pxText" to pxText, "pxTextDim" to pxTextDim,
            "pxBorder" to pxBorder, "pxBorderHi" to pxBorderHi, "pxError" to pxError,
            "pxWarn" to pxWarn, "pxInfo" to pxInfo, "pxScrim" to pxScrim,
            "pxShadow" to pxShadow,
        )
        val matchedKeyCount = slots.count { it.second.keyHit }
        if (matchedKeyCount == 0) {
            fail(ThemePackError.NO_MAPPABLE_KEYS, "config 无可映射键")
        }

        // ── §4.4 装饰资产白名单（同名多件取最高密度；跳过件记 skippedAssets） ──
        val skippedAssets = mutableListOf<String>()
        val decor = LinkedHashMap<String, ByteString>()
        run {
            // 候选：res/drawable{,-hdpi,-xhdpi,-xxhdpi}/{main_bg|player_theme_bg}.{白名单 ext}
            val candidates = entries
                .filter { !it.isDirectory && it.normalized.startsWith("res/") }
                .groupBy { decorKind(it.normalized) }
            val picked = mutableListOf<RawEntry>()
            for ((kind, list) in candidates) {
                if (kind == null) {
                    // drawable* 下的未列名件（含 *.9.png/*.pag/*.mp4/他密度）——记 skipped
                    list.filter { it.normalized.startsWith("res/drawable") }
                        .forEach { skippedAssets += it.normalized }
                    continue
                }
                val best = list.maxByOrNull { densityRank(it.normalized) }!!
                picked += best
                list.filter { it !== best && it.normalized.startsWith("res/drawable") }
                    .forEach { skippedAssets += it.normalized }
            }
            for (entry in picked.sortedBy { it.normalized }) {
                if (decor.size >= MAX_DECOR_FILES) {
                    skippedAssets += entry.normalized
                    continue
                }
                val path = "/".toPath() / entry.rawName
                val size = runCatching { layerFs.metadataOrNull(path)?.size }.getOrNull()
                if (size != null && size > MAX_DECOR_BYTES) {
                    skippedAssets += entry.normalized       // 单件 >8MiB 跳过（非致命）
                    continue
                }
                val bytes = try {
                    readEntry(layerFs, entry, MAX_DECOR_BYTES, extracted,
                        capFatal = false, capDetail = "")
                } catch (e: PerCapExceeded) {
                    skippedAssets += entry.normalized       // 流式超限同样跳过
                    continue
                }
                decor[entry.normalized.substringAfterLast('/')] = bytes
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
            ?.replace(Regex("[^\\p{L}\\p{N}._-]"), "_")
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
            pxBg = Color(pxBg.value),
            pxSurface = Color(pxSurface.value),
            pxSurfaceHi = Color(pxSurfaceHi.value),
            pxPrimary = Color(pxPrimary.value),
            pxPrimaryDim = Color(pxPrimaryDim.value),
            pxOnPrimary = Color(pxOnPrimary.value),
            pxText = Color(pxText.value),
            pxTextDim = Color(pxTextDim.value),
            pxBorder = Color(pxBorder.value),
            pxBorderHi = Color(pxBorderHi.value),
            pxError = Color(pxError.value),
            pxWarn = Color(pxWarn.value),
            pxInfo = Color(pxInfo.value),
            pxScrim = Color(pxScrim.value),
            pxShadow = Color(pxShadow.value),
        )
        val draft = ThemePackDraft(
            packId = packId,
            displayName = displayName,
            qqPackId = qqPackId,
            isDark = isDark,
            panelIsDark = panelIsDark,
            colors = scheme,
            colorSlots = slots.associate { (n, s) -> n to s.value },
            decor = decor,
            rawConfig = rawConfig,
            contentHashHex = contentHashHex,
            matchedKeyCount = matchedKeyCount,
            skippedAssets = skippedAssets,
            totalBytes = totalBytes,
        )
        draft.rawConfigText = configText
        return ThemePackParseResult.Ok(draft)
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

    /** `minA(c, a)`——float 档（`minA(pxPrimary, 0.45)` 用） */
    private fun minA(c: Long, minAlpha: Float): Long =
        minA(c, (minAlpha * 255f).roundToInt())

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
                        eocdIdx = i
                        break
                    }
                    i--
                }
                if (eocdIdx < 0) throw IOException("not a zip: EOCD 缺失")
                val eocd = Buffer().write(tail, eocdIdx, tail.size - eocdIdx)
                if (eocd.readIntLe() != EOCD_SIG) throw IOException("not a zip: bad EOCD sig")
                val entryCount: Long
                val cdOffset: Long
                eocd.skip(6)                                    // disk(2)+cdDisk(2)+entriesDisk(2)
                entryCount = eocd.readShortLe().toLong() and 0xFFFF
                eocd.skip(4)                                    // cdSize
                cdOffset = eocd.readIntLe().toLong() and 0xFFFFFFFFL
                val entries = mutableListOf<RawEntry>()
                val src = handle.source(cdOffset).buffer()
                try {
                    repeat(entryCount.toInt().coerceAtMost(MAX_ENTRIES + 1)) {
                        if (src.readIntLe() != CENTRAL_SIG) {
                            throw IOException("bad zip: central sig")
                        }
                        src.skip(24)                            // 至 nameLen 前
                        val nameLen = src.readShortLe().toInt() and 0xFFFF
                        val extraLen = src.readShortLe().toInt() and 0xFFFF
                        val commentLen = src.readShortLe().toInt() and 0xFFFF
                        src.skip(12)                            // diskStart(2)+intAttr(2)+extAttr(4)+localOff(4)
                        val name = src.readUtf8(nameLen.toLong())
                        src.skip(extraLen.toLong() + commentLen.toLong())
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
                while (true) {
                    val buf = Buffer()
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

    /** §4.4 drawable 目录密度优先级：xxhdpi > xhdpi > hdpi > drawable（无密度限定） */
    private fun densityRank(normalized: String): Int =
        when (normalized.split('/').getOrNull(1)) {
            "drawable-xxhdpi" -> 3
            "drawable-xhdpi" -> 2
            "drawable-hdpi" -> 1
            "drawable" -> 0
            else -> -1
        }

    /**
     * §4.4 白名单命中判定——`res/drawable{,-密度}/{main_bg|player_theme_bg}.{ext}`，
     * 返回逻辑名（"main_bg"/"player_theme_bg"）；未命中返回 null。
     */
    private fun decorKind(normalized: String): String? {
        val segs = normalized.split('/')
        if (segs.size != 3 || segs[0] != "res") return null
        if (densityRank(normalized) < 0) return null
        val file = segs[2]
        val name = file.substringBeforeLast('.', "")
        val ext = file.substringAfterLast('.', "").lowercase()
        val allowed = setOf("png", "jpg", "jpeg", "webp")
        return if (name == "main_bg" && ext in allowed) "main_bg"
        else if (name == "player_theme_bg" && ext in allowed) "player_theme_bg"
        else null
    }

    /** §3.5 槽位解算结果（value=ARGB Long；keyHit=是否消费 config 键/派生自消费键槽） */
    private class Slot(val value: Long, val keyHit: Boolean)
}
