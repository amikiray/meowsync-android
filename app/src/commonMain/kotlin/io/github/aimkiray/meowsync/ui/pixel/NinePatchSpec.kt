package io.github.aimkiray.meowsync.ui.pixel

import kotlinx.serialization.Serializable
import okio.ByteString

/**
 * themepack-visual-v7：npTc 九点元数据模型 + 块解析 + 轴分段几何——
 * 「渲染侧所需的一切 .9.png 知识」单文件收口。纯 Kotlin + okio，
 * 平台无关（commonTest 可脱离 UI 初始化单测；不取 Android `NinePatch`/
 * `Bitmap.ninePatchChunk`，渲染侧不取 `ImageBitmap`——P-3 裁决 b）。
 * 落点 ui.pixel 守 `core.themepack → ui.pixel` 单向依赖
 *（`PixelColorScheme` 先例——themepack 侧只做调用）。
 */

/**
 * npTc 九点元数据（aapt 成品 .9.png：位图无引导环，divs 为全位图坐标）。
 * 固定段渲染语义：源段长 × fixedScale（屏 density ÷ densityScale），不随目标区伸缩。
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
 * 任一校验失败 → null（资产照常发射、渲染回落 fillBounds，不影响导入成败）：
 * 1. PNG 签名 8B 前缀匹配；首块必须为 IHDR，取其 w/h 为 srcWidth/srcHeight（>0）；
 * 2. 块走查只做表头跳读（len/type/skip data+crc），遇 npTc 取 data、遇 IEND
 *    或流尽为止；单块 len 越界即中止判 null；
 * 3. npTc data `len ≥ 32`；偏移自洽闸：`xDivsOffset == 32`、
 *    `yDivsOffset == 32 + 4·numXDivs`、`colorsOffset == 32 + 4·(numXDivs+numYDivs)`
 *    且各 `off + 4·num ≤ data.size`（端序读错的损坏件在此被拦）；
 * 4. numXDivs/numYDivs 均偶数（允许 0——该轴无拉伸段，P-2-4 兜底）且
 *    各 ≤ [MAX_AXIS_DIVS]（S1 上限闸：u8 域 254 的恶意件会令渲染侧轴分段
 *    ×对轴交叉出数万次位图绘制/帧——jank 注入面；超限与非法件同口径 null）。
 *    证据出处：仓外真实样本 `10006048.zip` / `10006190.zip` 内嵌 `skin.zip`
 *    的 12 件 `.9.png` 逐字节实测每轴 max 4 divs（两包实为同一套模板资产，
 *    非 24 件独立样本），32 对**该模板族**有 8× 余量；仓内无真实 `.9.png`
 *    夹具（`TestZipBuilder.pngNinePatch` 为程序合成），故这是样本实测，
 *    不是「aapt 产出恒 ≤4/轴」的保证。超帽语义 = **仅该资产**回落
 *    `fillBounds` 渲染（本函数返 null → 资产照常发射、`ninePatch` 缺席 →
 *    渲染侧整图拉伸），**不是拒包**、不影响 import 成败——勿按「恶意包
 *    过滤」理解；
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
    // numX/numY 均偶数（允许 0——该轴无拉伸段由 P-2-4 兜底）
    if (numX % 2 != 0 || numY % 2 != 0) return null
    // S1 上限闸：每轴 divs ≤32（证据 = 仓外样本 6048/6190 内嵌 skin.zip 的
    // 12 件 .9.png 实测每轴 max 4；非仓内夹具）——u8 域未封顶时恶意件每轴
    // 254 divs → 分段格数 ~65k、逐格位图绘制/帧 jank 注入面。超帽只令
    // **本资产**解析 null（渲染侧回落 fillBounds 整图拉伸、资产照常发射），
    // **不拒包**。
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
 * S1：npTc 每轴 divs 上限 32（u8 域防分段爆炸）。证据 = 仓外真实样本
 * `10006048.zip` / `10006190.zip` 内嵌 `skin.zip` 的 12 件 `.9.png` 实测
 * 每轴 max 4 divs（同一套模板资产，非独立样本面）。超限只让**该资产**
 * 回落 `fillBounds` 渲染（整图拉伸），不是拒包、不影响 import 成败。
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

/**
 * P-2 [canonical] 轴分段产物——painter 像素坐标 [srcStart, srcEnd) 到
 * 目标像素坐标 [dstStart, dstEnd) 的一段；stretch=奇数界段可拉伸。
 */
internal class NinePatchSeg(
    val srcStart: Int, val srcEnd: Int,       // painter 像素坐标
    val dstStart: Float, val dstEnd: Float,   // 目标像素坐标
    val stretch: Boolean,
)

/**
 * P-2 [canonical] 轴分段算法——边界表 `b = [0] + (divs 排序、钳位
 * [0,srcLen]、去重) + [srcLen]`；相邻界对成段 [b_i, b_{i+1})，**i 奇数 =
 * stretch 段**、偶数 = 固定段；`b_i == b_{i+1}` 零长段产出、绘制期跳过。
 * 固定段 dst 长 = 源段长 × [fixedScale]（屏 density ÷ spec.densityScale，
 * **永不缩放**）；stretch 段共享 `max(dstLen − Σ固定段dst长, 0)` 按各自源段
 * 长比例分配。**冠不压缩条款**：Σ固定dst长 > dstLen 时拉伸段全取 0、固定段
 * 仍取自然长——超出部分交外层 `clipToBounds` 裁掉（裁渐层尾/底缘收边，
 * 非蕾丝实纹）。某轴空 divs 或钳位去重后有效拉伸段源长总和为 0（奇数段
 * 无 srcLen>0 者）→ 该轴退化为单段 `[0, srcLen, 0, dstLen, stretch=true]`
 *（底图槽位语义：手改 manifest 全钳空形态不留未绘缝——铺满优于空洞）。
 * dst 边界取累计 float（相邻段共享同一边界值 → 无缝无叠；不做 roundToInt）。
 */
internal fun ninePatchAxisSegments(
    divs: List<Int>,     // 已重标定到 painter 像素坐标
    srcLen: Int,         // painter 该轴全长
    dstLen: Float,
    fixedScale: Float,   // 屏 density ÷ spec.densityScale
): List<NinePatchSeg> {
    // 边界表（P-2-1）：divs 排序 → 钳位 [0,srcLen] → 去重；首尾补 0/srcLen
    val inner = divs.sorted().map { it.coerceIn(0, srcLen) }.distinct()
    val bounds = IntArray(inner.size + 2)
    inner.forEachIndexed { i, v -> bounds[i + 1] = v }
    bounds[bounds.size - 1] = srcLen
    val rawStretch = BooleanArray(bounds.size - 1) { it % 2 == 1 }
    // P-2-4：空 divs 或钳位去重后有效拉伸段源长总和为 0（奇数段无
    // srcLen>0 者——如手改 manifest 全越界 [800,900]→钳空 [750]，旧判据
    // 产出 F[0,750)+S[750,750) 零长拉伸、dst 右缘留未绘缝）→ 单段退化
    // 铺满：铺满优于空洞
    val hasStretchSeg = (0 until bounds.size - 1).any { i ->
        rawStretch[i] && bounds[i + 1] - bounds[i] > 0
    }
    if (!hasStretchSeg) {
        return listOf(NinePatchSeg(0, srcLen, 0f, dstLen, stretch = true))
    }
    // P-2-2/3：固定段 dst 长 = 源段长 × fixedScale（永不缩放→冠零压缩）；
    // stretch 段共享余额按源段长比例分配；Σ固定 > dstLen 时拉伸全 0
    var fixedDstTotal = 0f
    var stretchSrcTotal = 0
    for (i in 0 until bounds.size - 1) {
        if (rawStretch[i]) {
            stretchSrcTotal += bounds[i + 1] - bounds[i]
        } else {
            fixedDstTotal += (bounds[i + 1] - bounds[i]) * fixedScale
        }
    }
    val stretchBudget = maxOf(dstLen - fixedDstTotal, 0f)
    var cursor = 0f
    return (0 until bounds.size - 1).map { i ->
        val srcStart = bounds[i]
        val srcEnd = bounds[i + 1]
        val dstLenI = if (rawStretch[i]) {
            if (stretchSrcTotal > 0) {
                stretchBudget * (srcEnd - srcStart) / stretchSrcTotal
            } else {
                0f
            }
        } else {
            (srcEnd - srcStart) * fixedScale
        }
        NinePatchSeg(srcStart, srcEnd, cursor, cursor + dstLenI, rawStretch[i])
            .also { cursor += dstLenI }
    }
}
