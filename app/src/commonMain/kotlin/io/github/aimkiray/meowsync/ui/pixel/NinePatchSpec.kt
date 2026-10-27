package io.github.aimkiray.meowsync.ui.pixel

import kotlinx.serialization.Serializable
import okio.ByteString

/**
 * themepack-visual-v7：npTc 九点元数据模型 + 块解析 + 密度表——主题包
 * `.9.png` **元数据管线**（parse → manifest.decorNinePatch → pack →
 * `PixelDecor` 物化槽）单文件收口。纯 Kotlin + okio，平台无关
 *（commonTest 可脱离 UI 初始化单测；不取 Android `NinePatch`/
 * `Bitmap.ninePatchChunk`）。navbg-tile 起渲染侧分段链
 *（`ninePatchAxisSegments`/`paintDecorNinePatch`）整体退役删除——底栏
 * nav_bg 唯一口径 = `paintDecorFitHeightTile` 平铺；本文件保留元数据
 * 物化面（裁决 e 同例：meta 留盘）——fix-round1 起渲染侧仅消费 spec
 * **在场性**（aapt 成品 ⟺ 无引导环 → `navBgContentInsetPx` 剥环判别），
 * divs/densityScale 值仍不消费。落点 ui.pixel 守
 * `core.themepack → ui.pixel` 单向依赖（`PixelColorScheme` 先例——
 * themepack 侧只做调用）。
 */

/**
 * npTc 九点元数据（aapt 成品 .9.png：位图无引导环，divs 为全位图坐标）。
 * v7 渲染语义（固定段 = 源段长 × fixedScale）已随 navbg-tile 退役——
 * divs/densityScale 现为纯物化元数据不消费；fix-round1 起渲染侧仅消费
 * spec **在场性**（在场 ⟺ aapt 成品无环 → contentInset 0，见
 * `navBgContentInsetPx`）。
 */
@Serializable
data class NinePatchSpec(
    val srcWidth: Int,
    val srcHeight: Int,
    val xDivs: List<Int>,       // 可拉伸区间对 [s0,e0, s1,e1, …]（全位图源坐标）
    val yDivs: List<Int>,
    val densityScale: Float,    // 源 drawable 密度桶 px/dp（xhdpi=2f，P-4）
)

/**
 * P-0 [canonical] npTc 块解析——PNG 签名 + IHDR + 块表头走查取 npTc data，
 * 按「偏移字段 LE、divs/padding/colors BE」唯一端序解释（6048/6190/
 * mini_player/navigation_bg 四件实料全同构，不做多端序探测组合）。
 * 任一校验失败 → null（资产照常发射、spec 缺席仅意味无元数据，不影响导入成败）：
 * 1. PNG 签名 8B 前缀匹配；首块必须为 IHDR，取其 w/h 为 srcWidth/srcHeight（>0）；
 * 2. 块走查只做表头跳读（len/type/skip data+crc），遇 npTc 取 data、遇 IEND
 *    或流尽为止；单块 len 越界即中止判 null；
 * 3. npTc data `len ≥ 32`；偏移自洽闸：`xDivsOffset == 32`、
 *    `yDivsOffset == 32 + 4·numXDivs`、`colorsOffset == 32 + 4·(numXDivs+numYDivs)`
 *    且各 `off + 4·num ≤ data.size`（端序读错的损坏件在此被拦）；
 * 4. numXDivs/numYDivs 均偶数（允许 0——该轴无拉伸段）且
 *    各 ≤ [MAX_AXIS_DIVS]（S1 上限闸：u8 域 254 的恶意件曾令渲染侧轴分段
 *    ×对轴交叉出数万次位图绘制/帧——jank 注入面；navbg-tile 后保留为
 *    元数据卫生界；超限与非法件同口径 null）。
 *    证据出处：仓外真实样本 `10006048.zip` / `10006190.zip` 内嵌 `skin.zip`
 *    的 12 件 `.9.png` 逐字节实测每轴 max 4 divs（两包实为同一套模板资产，
 *    非 24 件独立样本），32 对**该模板族**有 8× 余量；仓内无真实 `.9.png`
 *    夹具（`TestZipBuilder.pngNinePatch` 为程序合成），故这是样本实测，
 *    不是「aapt 产出恒 ≤4/轴」的保证。超帽语义 = **仅该资产**不发元数据
 *   （本函数返 null → 资产照常发射、`ninePatch` 缺席），**不是拒包**、
 *    不影响 import 成败——勿按「恶意包过滤」理解；
 *    divs 序列严格递增、s_i < e_i、每项 ∈ [0, srcDim]；
 * 5. padding/colors 读而不消费（QQ 内容盒/布局色残留）；npOl/npLb 块忽略；
 * 6. [densityScale] 非有限或 ≤0 → 按 `2.0f` 计（防御手改 manifest/调用方传错）。
 */
internal fun parseNinePatchChunk(bytes: ByteString, densityScale: Float): NinePatchSpec? {
    // P-0-6：densityScale 防御（手改 manifest/调用方传错 → xhdpi 默认值）
    val ds = if (!densityScale.isFinite() || densityScale <= 0f) 2.0f else densityScale

    // ── 1. PNG 签名 8B 前缀 ──
    if (bytes.size < 8) return null
    for (i in PNG_SIGNATURE.indices) {
        if (bytes[i] != PNG_SIGNATURE[i]) return null
    }

    // ── 2. 首块必须为 IHDR，取 srcWidth/srcHeight ──
    var pos = 8
    if (pos + 8 > bytes.size) return null
    var len = u32be(bytes, pos)
    if (!chunkTypeIs(bytes, pos, CHUNK_IHDR)) return null
    if (len < 8 || pos + 12 + len > bytes.size) return null
    val srcWidth = u32be(bytes, pos + 8).toInt()
    val srcHeight = u32be(bytes, pos + 12).toInt()
    if (srcWidth <= 0 || srcHeight <= 0) return null
    pos += (12 + len).toInt()

    // ── 3. 块表头走查：遇 npTc 取 data 解析；遇 IEND/流尽 → null ──
    while (pos + 8 <= bytes.size) {
        len = u32be(bytes, pos)
        if (pos + 12 + len > bytes.size) return null       // 单块 len 越界即中止
        when {
            chunkTypeIs(bytes, pos, CHUNK_NPTC) ->
                return parseNpTcData(bytes, pos + 8, len, srcWidth, srcHeight, ds)
            chunkTypeIs(bytes, pos, CHUNK_IEND) -> return null
            else -> pos += (12 + len).toInt()
        }
    }
    return null
}

/**
 * npTc data 布局（P-0 表；已对四件实料逐字节核验）：
 * `+0` wasDeserialized u8 / `+1` numXDivs u8 / `+2` numYDivs u8 / `+3` numColors u8；
 * `+4` xDivsOffset u32 **LE** / `+8` yDivsOffset u32 **LE**；
 * `+12..+27` padding L/R/T/B i32 **BE** ×4（读而不消费——QQ 内容盒残留，
 * 背景绘制无此输入）；`+28` colorsOffset u32 **LE**；
 * 各偏移指向 `num × u32 BE` 数组（colors 读而不消费）。
 */
private fun parseNpTcData(
    bytes: ByteString,
    dataOff: Int,
    dataLen: Long,
    srcWidth: Int,
    srcHeight: Int,
    densityScale: Float,
): NinePatchSpec? {
    if (dataLen < 32) return null
    val numX = bytes[dataOff + 1].toInt() and 0xFF
    val numY = bytes[dataOff + 2].toInt() and 0xFF
    val numColors = bytes[dataOff + 3].toInt() and 0xFF
    val xOff = u32le(bytes, dataOff + 4)
    val yOff = u32le(bytes, dataOff + 8)
    val colorsOff = u32le(bytes, dataOff + 28)
    // 偏移自洽闸：三偏移布局唯一解释（端序读错的损坏件在此被拦）
    if (xOff != 32L) return null
    if (yOff != 32L + 4L * numX) return null
    if (colorsOff != 32L + 4L * (numX + numY)) return null
    if (xOff + 4L * numX > dataLen) return null
    if (yOff + 4L * numY > dataLen) return null
    if (colorsOff + 4L * numColors > dataLen) return null
    // numX/numY 均偶数（允许 0——该轴无拉伸段）
    if (numX % 2 != 0 || numY % 2 != 0) return null
    // S1 上限闸：每轴 divs ≤32（证据 = 仓外样本 6048/6190 内嵌 skin.zip 的
    // 12 件 .9.png 实测每轴 max 4；非仓内夹具）——u8 域未封顶时恶意件每轴
    // 254 divs 曾是渲染侧分段 ~65k 格/帧的 jank 注入面；navbg-tile 后渲染
    // 消费退役，上限保留为元数据卫生界。超帽只令**本资产**解析 null
    //（spec 缺席、资产照常发射），**不拒包**。
    if (numX > MAX_AXIS_DIVS || numY > MAX_AXIS_DIVS) return null
    val xDivs = readDivs(bytes, dataOff + xOff.toInt(), numX)
    val yDivs = readDivs(bytes, dataOff + yOff.toInt(), numY)
    if (!divsValid(xDivs, srcWidth) || !divsValid(yDivs, srcHeight)) return null
    return NinePatchSpec(srcWidth, srcHeight, xDivs, yDivs, densityScale)
}

private fun readDivs(bytes: ByteString, off: Int, num: Int): List<Int> =
    (0 until num).map { u32be(bytes, off + it * 4).toInt() }

/** divs 序列严格递增（成对语义 s_i < e_i 蕴含其中）、每项 ∈ [0, srcDim] */
private fun divsValid(divs: List<Int>, srcDim: Int): Boolean {
    if (divs.any { it < 0 || it > srcDim }) return false
    return divs.zipWithNext().all { (a, b) -> a < b }
}

private val PNG_SIGNATURE = byteArrayOf(
    0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
)

/**
 * S1：npTc 每轴 divs 上限 32。原证据 = 仓外真实样本 `10006048.zip` /
 * `10006190.zip` 内嵌 `skin.zip` 的 12 件 `.9.png` 实测每轴 max 4 divs
 *（同一套模板资产，非独立样本面）——v7 渲染侧 xSegs×ySegs 分段绘制的
 * jank 注入面闸；navbg-tile 后渲染消费退役，上限保留为 manifest 元数据
 * 卫生界。超限只让**该资产**不发 spec（资产照常发射），不是拒包、
 * 不影响 import 成败。
 */
private const val MAX_AXIS_DIVS = 32

private val CHUNK_IHDR = byteArrayOf(0x49, 0x48, 0x44, 0x52)   // "IHDR"
private val CHUNK_NPTC = byteArrayOf(0x6E, 0x70, 0x54, 0x63)   // "npTc"
private val CHUNK_IEND = byteArrayOf(0x49, 0x45, 0x4E, 0x44)   // "IEND"

private fun chunkTypeIs(bytes: ByteString, pos: Int, type: ByteArray): Boolean =
    bytes[pos + 4] == type[0] && bytes[pos + 5] == type[1] &&
        bytes[pos + 6] == type[2] && bytes[pos + 7] == type[3]

private fun u32be(b: ByteString, off: Int): Long =
    ((b[off].toLong() and 0xFF) shl 24) or
        ((b[off + 1].toLong() and 0xFF) shl 16) or
        ((b[off + 2].toLong() and 0xFF) shl 8) or
        (b[off + 3].toLong() and 0xFF)

private fun u32le(b: ByteString, off: Int): Long =
    (b[off].toLong() and 0xFF) or
        ((b[off + 1].toLong() and 0xFF) shl 8) or
        ((b[off + 2].toLong() and 0xFF) shl 16) or
        ((b[off + 3].toLong() and 0xFF) shl 24)

/**
 * P-4 [canonical] 密度表——按 zip entry 规范化路径的目录段取源 drawable
 * 密度桶 px/dp：`drawable-xxxhdpi→3f`、`drawable-xxhdpi→3f`、
 * `drawable-xhdpi→2f`、`drawable-hdpi→1.5f`、`drawable-mdpi→1f`、
 * `drawable`/未识别桶 → `1f`。Store 补齐路径（限定词已丢失）恒取 `2.0f`。
 */
internal fun drawableDensityScale(normalized: String): Float =
    when (normalized.split('/').getOrNull(1)) {
        "drawable-xxxhdpi" -> 3f
        "drawable-xxhdpi" -> 3f
        "drawable-xhdpi" -> 2f
        "drawable-hdpi" -> 1.5f
        "drawable-mdpi" -> 1f
        else -> 1f                                       // drawable/未识别桶
    }
