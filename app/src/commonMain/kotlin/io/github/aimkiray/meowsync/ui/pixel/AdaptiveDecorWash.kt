package io.github.aimkiray.meowsync.ui.pixel

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import coil3.PlatformContext
import coil3.compose.AsyncImagePainter
import coil3.compose.LocalPlatformContext
import coil3.compose.rememberAsyncImagePainter
import coil3.request.ImageRequest
import io.github.aimkiray.meowsync.core.util.platformLogWarn
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt
import okio.Path.Companion.toPath

// ── 主题包 decor 图染层自适应（themepack-lyrics；QQ 紫包 10006048 实证）─────
// 旧染层 `pxBg@floor` 假定「图色方向与 pxBg 同轴」：skin_floor=#e9e4ef 浅紫
//（isDark=false → 亮包 floor 0.50）而 decor 图 player_theme_lyric_bg 实为深灰
//（均值 ~#454442）——50% 亮纱把深图洗成 ~#979598 中调，暗字 pxText(#5b3e77)
// 对比 ~7.0→~2.9、半透明 pxTextDim 实算 ~1.3，双杀。
// 两层修复之一在本文件：染层 α 按**图实测均值亮度**自适应求解，并把合成出的
// 有效底色 effBg 输出给词文色对比度地板（LyricListItems.kt lyricLegibleColor
// 的 legibleRef）作第二层保底。
// 采样链独立于展示 painter（release 实机崩溃修复）：Android coil3 默认解
// HARDWARE config 位图，往 `renderPainterAvg` 的软件 ImageBitmap canvas
// 重绘即抛 `Software rendering doesn't support hardware bitmaps`——
// `rememberDecorImgAvg` 改收路径、自起一支 `bitmapConfig(ARGB_8888)` 的
// 64px 采样链；Android 侧内存键再经 `memoryCacheKeyExtra` 与展示链解耦——
// bitmapConfig/size 不入 coil 内存键，不解耦热缓存会读回展示链的
// HARDWARE 位图、被 runCatching 吞成 null 致功能静默失效（详见函数 KDoc）。

/**
 * 自适应染层产物：[washColor] = 染层刷色（pxBg@α）；
 * [effBg] = 染层叠到图上后的有效底色（opaque 合成），供词文色地板作参考底。
 */
data class DecorWash(val washColor: Color, val effBg: Color)

/** 染层 α 上限——保 decor 图纹理（洗到 0.88 仍透 ~12% 图，不完全盖成纯色） */
private const val DECOR_WASH_ALPHA_CAP = 0.88f

/** 词面可读目标对比（WCAG AA 大文本口径取 4.2——歌词大字，非 4.5 正文线） */
private const val DECOR_WASH_TARGET = 4.2f

/**
 * 实合成复核的安全对比（[DECOR_WASH_TARGET] + 局部余量）：imgAvg 是全图
 * **均值**，词行落在深于均值的局部图区时卡线 4.2 仍不可读；复核目标上浮至
 * 5.0 罩住深区（对 floor 已达标场景零影响——种子先命中就直接返回）。
 */
private const val DECOR_WASH_SAFE = 5.0f

/** 均值采样边长——Painter 离屏重绘即盒滤波下采样（≥8px 步长抽稀同效且更平滑） */
private const val DECOR_AVG_SAMPLE_PX = 64

/**
 * 按 decor 图实测均值色求染层 α：
 * - [imgAvg] == null（无图/未 Success/采样失败）→ 旧规则原值 α=floor、
 *   effBg=pxBg——与现行为零差；
 * - floor 同旧规则（`pxBg.luminance() < 0.35` → 0.55 否则 0.50），
 *   cap [DECOR_WASH_ALPHA_CAP]；
 * - 暗字（txtLum < 0.5）需有效底够亮：`effLum ≥ target·(txtLum+.05)−.05`；
 *   亮字需够暗：`effLum ≤ (txtLum+.05)/target−.05`（txtLum 按 pxText 叠
 *   pxBg 后的**有效色**取——半透明主文色不按 opaque 亮度解方向）；
 * - 拉向判定：染层只能把 effLum 拉向 bgLum——暗字要更亮、亮字要更暗，
 *   反向（pullHelps=false）时「本侧目标」无解。**例外**：中调暗字
 *   （txtLum 0.2–0.5）存在**反侧解**——对字的对比(α) 呈 V 形、谷底在
 *   effLum==txtLum，把有效底压暗深过字色后字反成亮侧、对比随 α 单调
 *   回升。darkText 且 bgLum<imgLum 时先验「压向 cap 的对比 > floor
 *   对比」（谷底已过、暗向确有净增益），成立则改解 lo 目标
 *   `effLum ≤ (txtLum+.05)/target−.05` 并向 loSafe 只升不降复核，否则
 *   floor；亮字反侧目标（≥target·(txtLum+.05)−.05）恒 >1 不可达，
 *   无对称分支；
 * - 种子对**实合成模型**求：[floor, cap] 上二分 `washOver` 真合亮度取
 *   满足 reqLum 的最小 α。sRGB 线性化凸性使实合成恒暗于线性亮度混合，
 *   旧闭式种子（imgLum·(1−α)+bgLum·α）在亮字方向系统性高估 α（实算
 *   亮字暗包浅图例：闭式 0.796 vs 实需 ~0.60），「只升不降」复核降不
 *   回致 decor 纹理过罩——实合成二分两个方向都直接锚定；
 * - floor 是「不弱化下限」而非「达标即返」：floor 上实合落在 4.2–5.0
 *   带时复核照常升 α（暗包/浅图等 floor 已达 5.0 的场景零行为差）；
 * - 复核向 [DECOR_WASH_SAFE] 只升不降：imgAvg 是全图**均值**，词行落在
 *   深于均值的局部图区时卡线 4.2 仍不可读——safeLum 余量罩深区（cap
 *   封顶=尽力保底）。
 *
 * known-limitation：双峰/分区构图的 decor 图（一侧深一侧浅、文字区恰好
 * 压在深带）取全图均值会落在两峰之间——均值解出的 α 对浅区过罩、对深
 * 区仍欠；safeLum 余量 + cap 只能尽力保底，局部深区可读性无硬保证
 * （分区感知需分块采样，超出现采样口径）。
 */
fun adaptiveDecorWash(imgAvg: Color?, pxBg: Color, pxText: Color): DecorWash {
    val floor = if (pxBg.luminance() < 0.35f) 0.55f else 0.50f
    if (imgAvg == null) return DecorWash(pxBg.copy(alpha = floor), pxBg)

    val bgLum = pxBg.luminance()
    val imgLum = imgAvg.luminance()
    // 主文色带 α（半透明 pxText 主题包）时按叠 pxBg 后的有效亮度判方向——
    // 按 opaque 亮度解会把半透明字估得比实屏更「浅」，req/safe 目标一并失真
    val txtLum = overOpaque(pxText, pxBg).luminance()
    val alpha = if (abs(bgLum - imgLum) < 1e-4f) {
        floor   // 图色≈包底色：解无方向，维持 floor（等价无图）
    } else {
        val darkText = txtLum < 0.5f
        val reqLum = if (darkText) {
            DECOR_WASH_TARGET * (txtLum + 0.05f) - 0.05f
        } else {
            (txtLum + 0.05f) / DECOR_WASH_TARGET - 0.05f
        }
        // 染层只能把有效底拉向包底色——拉向与字色本侧需求反向（暗字配暗包、
        // 亮字配亮包）时本侧无解。但中调暗字存在反侧解：对字对比(α) 呈 V 形
        //（谷底 effLum==txtLum），压暗有效底深过字色后字反成亮侧、对比随 α
        // 单调回升。判据=压向 cap 的对比须优于 floor——bgLum<imgLum 只保证
        // 暗向正确，谷底未过时 floor 才是最优极点；亮字反侧目标恒 >1 不可达
        val pullHelps = if (darkText) bgLum > imgLum else bgLum < imgLum
        if (!pullHelps) {
            // 中调字色反侧目标：压 effLum 过 lo 线使字成亮侧（亮字恒 floor）
            val loTarget = (txtLum + 0.05f) / DECOR_WASH_TARGET - 0.05f
            val loSafe = (txtLum + 0.05f) / DECOR_WASH_SAFE - 0.05f
            val capBetter = darkText &&
                lumContrast(txtLum, washOver(pxBg, DECOR_WASH_ALPHA_CAP, imgAvg).luminance()) >
                lumContrast(txtLum, washOver(pxBg, floor, imgAvg).luminance())
            if (capBetter) {
                // 反侧同两段式：seed 锚 loTarget 最小达标 α，复核向 loSafe 只升不降
                val seed = refineWashAlpha(floor, imgAvg, pxBg, false, loTarget)
                refineWashAlpha(seed, imgAvg, pxBg, false, loSafe)
            } else {
                floor
            }
        } else {
            // 种子对实合成模型二分求 reqLum 最小达标 α（floor 已达标→floor）
            val seed = refineWashAlpha(floor, imgAvg, pxBg, darkText, reqLum)
            val safeLum = if (darkText) {
                DECOR_WASH_SAFE * (txtLum + 0.05f) - 0.05f
            } else {
                (txtLum + 0.05f) / DECOR_WASH_SAFE - 0.05f
            }
            // 复核只升不降：实合亮度未达 safeLum 则续升 α——种子即承诺下限
            refineWashAlpha(seed, imgAvg, pxBg, darkText, safeLum)
        }
    }
    return DecorWash(pxBg.copy(alpha = alpha), washOver(pxBg, alpha, imgAvg))
}

/**
 * 实合成二分：在 [[loBound], cap] 上求满足目标亮度的最小 α（[wantLighter]
 * 时需 effLum ≥ [targetLum]，否则需 ≤）。实合成 lum(α) 对 α 单调——各
 * sRGB 通道先对 α 线性插值、再过同一凸性线性化，合成色整体向 wash 色
 * 收敛；注意对**中调字**的对比(α) 呈 V 形非单调（谷底在 effLum==txtLum），
 * 二分安全性不依赖对比单调——ok() 是 effLum 阈值谓词，lum(α) 单调使
 * ok(α) 阶梯化，且 hi 只接已验证 ok 的 mid（返回 hi 即最小达标 α）。
 * [loBound] 已达标即原样返回（「只升不降」下限语义），cap 仍欠 →
 * 返回 cap（尽力保底）。reqLum 种子解（loBound=floor）与 safeLum 复核
 * （loBound=seed）共用此路——同一段二分既是种子又是复核。
 */
private fun refineWashAlpha(
    loBound: Float,
    imgAvg: Color,
    pxBg: Color,
    wantLighter: Boolean,
    targetLum: Float,
): Float {
    fun ok(lum: Float) = if (wantLighter) lum >= targetLum else lum <= targetLum
    if (ok(washOver(pxBg, loBound, imgAvg).luminance())) return loBound
    var lo = loBound
    var hi = DECOR_WASH_ALPHA_CAP
    repeat(20) {
        val mid = (lo + hi) / 2f
        if (ok(washOver(pxBg, mid, imgAvg).luminance())) hi = mid else lo = mid
    }
    return hi
}

/** 相对亮度空间的 WCAG 对比 (L1+.05)/(L2+.05)——两侧皆取 luminance 值 */
private fun lumContrast(l1: Float, l2: Float): Float =
    (maxOf(l1, l2) + 0.05f) / (minOf(l1, l2) + 0.05f)

/** src 按自身 α 叠不透明 dst 的 opaque 合成色（与 LyricListItems.overOpaque 同口径） */
private fun overOpaque(src: Color, dst: Color): Color = washOver(src, src.alpha, dst)

/** pxBg@α 叠 imgAvg 的 opaque 合成色（sRGB 通道直混——与运行时 drawBehind 绘制同口径） */
private fun washOver(wash: Color, alpha: Float, dst: Color): Color {
    val keep = 1f - alpha
    return Color(
        red = wash.red * alpha + dst.red * keep,
        green = wash.green * alpha + dst.green * keep,
        blue = wash.blue * alpha + dst.blue * keep,
        alpha = 1f,
    )
}

/**
 * 采样链的位图/内存键约束（expect/actual——release 实机崩溃修复 + 热缓存
 * 静默失效修复）。Android actual 三道：`bitmapConfig(ARGB_8888)` 强制
 * 软件位图——coil3 默认将可硬件加速的位图解为 HARDWARE config，
 * `renderPainterAvg` 把该 BitmapPainter 画进软件 `ImageBitmap` canvas
 * 即抛 `IllegalArgumentException: Software rendering doesn't support
 * hardware bitmaps`；`allowHardware(false)` 使 `isCacheValueValid` 拒读
 * 展示链的 HARDWARE entry（不拒则读回硬件位图、被 runCatching 吞成
 * null，功能稳态静默失效）；`memoryCacheKeyExtra("decor_sample","64")`
 * 将内存键与展示链解耦（bitmapConfig/size 不入 coil 内存键）。iOS
 * actual 仅键解耦一道——Skia 位图恒 raster 可读回、无 HARDWARE 语义，
 * bitmapConfig/allowHardware 不需要。键解耦两端同需：「共享键命中展示
 * 链全尺寸图、省一次解码」是错误前提——两端 ImageLoader 默认
 * Precision.EXACT，cached 尺寸 != 请求尺寸的 entry 被
 * `isCacheValueValidForSize` 判 invalid → remove，64px↔~750px 共享键
 * 实为互剔 ping-pong（每轮各多一次解码）。
 */
internal expect fun ImageRequest.Builder.forceSoftwareBitmap(): ImageRequest.Builder

/**
 * 采样链请求构建（独立纯函数，JVM 可钉）：`.size(64px)` 小图解码——
 * 采样均值不需要大图（≤64×64 ARGB_8888 软图 ~16KB 即够，顺带省解码
 * 内存）；[forceSoftwareBitmap] 钉软件位图（Android HARDWARE 位图渲进
 * 软件 canvas 必崩，见上）。两端 cache key 均经 memoryCacheKeyExtra
 * 与展示链解耦——bitmapConfig/size 不入 coil 内存键：Android 不解耦
 * 热缓存下会读回展示链的 HARDWARE 位图、被 runCatching 吞成 null 致
 * 功能静默失效；iOS 虽无硬件位图之虞，两端 ImageLoader 默认
 * Precision.EXACT——cached 尺寸 != 请求尺寸的 entry 被
 * `isCacheValueValidForSize` 判 invalid → remove，共享键实为 64px↔
 * ~750px 互剔 ping-pong 而非复用（各多一次解码）。代价是同一 decor
 * 图双解码（展示链原尺寸 + 采样链 64px）——换崩溃安全与采样通路，
 * 可接受。
 */
internal fun decorSampleRequest(context: PlatformContext, path: String): ImageRequest =
    ImageRequest.Builder(context)
        .data(path.toPath())
        .size(DECOR_AVG_SAMPLE_PX, DECOR_AVG_SAMPLE_PX)
        .forceSoftwareBitmap()
        .build()

/**
 * decor 图均值采样（@Composable）：入参收**路径**、自起一支采样专用
 * `rememberAsyncImagePainter`（旧版收展示 painter 二次订阅其 state——
 * 其 Success painter 在 Android 是 HARDWARE config 硬件位图，
 * `renderPainterAvg` 离屏重绘进软件 canvas 必抛，见上）。Success 时离屏
 * 重绘至 ≤[DECOR_AVG_SAMPLE_PX]px 的 ImageBitmap 求全均值——重绘本身
 * 即盒滤波下采样，且对 BitmapPainter/DrawablePainter/ImagePainter 一切
 * coil3 产物同口径（不解包平台位图；BitmapPainter.image 在 androidx
 * ui-graphics 为私有字段，coil3.Image 在 commonMain 无位图出口，重绘是
 * 唯一的全平台通路）。Loading/Error/无图/内禀非有限 → null。
 * `remember(state)` 缓存——一图一次采样，换图/换包才重算；`runCatching`
 * 兜底——采样路径任何异常归 null（wash 回落 floor 规则），永不可崩
 * UI；失败经 platformLogWarn 留痕（吞掉即回落 floor 属预期内静默降级，
 * 但日志保留排障线索）。
 */
@Composable
fun rememberDecorImgAvg(path: String?): Color? {
    val context = LocalPlatformContext.current
    val painter = path?.let { p ->
        rememberAsyncImagePainter(remember(p, context) { decorSampleRequest(context, p) })
    }
    val state = painter?.state?.collectAsState()?.value
    return remember(state) {
        val success = state as? AsyncImagePainter.State.Success ?: return@remember null
        runCatching { renderPainterAvg(success.painter) }
            .onFailure { platformLogWarn("DecorWash", "decor 图均值采样失败，染层回落 floor", it) }
            .getOrNull()
    }
}

/**
 * Painter 离屏重绘采样均值（纯函数）：内禀非有限/非正 → null；
 * 最长边缩至 ≤[DECOR_AVG_SAMPLE_PX]px 渲染后逐像素求均值——`toPixelMap`
 * 返回非预乘 ARGB，按像素 α 加权（α=0 不计）：半透明 PNG decor 的透明区
 * 不再把均值拉向黑。注意 α 加权均色≠有效合成色——半透明像素缺
 * (1−ᾱ)·backdrop 项（透过部分未合成到所在底）：半透明区被估得比实屏
 * 更「纯图」，暗图例表现为 imgLum 低估、解 α 偏高——偏差方向为保守
 * 多罩，可接受。全部像素透明（Σα=0）→ null 按无图回落。
 */
internal fun renderPainterAvg(painter: Painter): Color? {
    val iw = painter.intrinsicSize.width
    val ih = painter.intrinsicSize.height
    if (!iw.isFinite() || !ih.isFinite() || iw <= 0f || ih <= 0f) return null
    val scale = minOf(1f, DECOR_AVG_SAMPLE_PX / max(iw, ih))
    val w = maxOf(1, (iw * scale).roundToInt())
    val h = maxOf(1, (ih * scale).roundToInt())
    val bmp = ImageBitmap(w, h)
    val canvas = Canvas(bmp)
    CanvasDrawScope().draw(
        Density(1f),
        LayoutDirection.Ltr,
        canvas,
        Size(w.toFloat(), h.toFloat()),
    ) {
        with(painter) { draw(Size(w.toFloat(), h.toFloat())) }
    }
    val map = bmp.toPixelMap()
    var r = 0.0
    var g = 0.0
    var b = 0.0
    var alphaSum = 0.0
    for (y in 0 until map.height) {
        for (x in 0 until map.width) {
            val c = map[x, y]
            if (c.alpha <= 0f) continue
            r += c.red * c.alpha
            g += c.green * c.alpha
            b += c.blue * c.alpha
            alphaSum += c.alpha
        }
    }
    if (alphaSum <= 0.0) return null
    return Color(
        (r / alphaSum).toFloat(),
        (g / alphaSum).toFloat(),
        (b / alphaSum).toFloat(),
    )
}
