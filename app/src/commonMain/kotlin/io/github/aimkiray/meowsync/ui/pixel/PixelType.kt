package io.github.aimkiray.meowsync.ui.pixel

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import io.github.aimkiray.meowsync.generated.resources.Res
import io.github.aimkiray.meowsync.generated.resources.fusion_pixel_12
import io.github.aimkiray.meowsync.generated.resources.silkfusion_merged_bold
import io.github.aimkiray.meowsync.generated.resources.silkfusion_merged_regular
import org.jetbrains.compose.resources.Font

/**
 * DESIGN.md §3 字体系统（T6a CMP 化）。
 *
 * - [PixelBody]：Fusion Pixel 12px 等宽（2026.02.27 zh_hans 全量版按
 *   白名单裁取 ≈21.7k cps——原 GB2312 子集外扩 CJK 统一表意全块（含
 *   JIS/Big5 汉字）、全假名、CJK 符号/全半角、拉丁扩展、希腊/西里尔/
 *   泰/希/阿语、圈号月份等曲目元数据高频码面）——正文/CJK 主力；
 *   码面外（emoji、谚文等极端残留）仍落平台回退，行距一致性由
 *   `PixelLine` 定高槽在布局层兜底。
 * - [PixelDisplay]：SilkFusion 合并体（composeResources
 *   `silkfusion_merged_{regular,bold}.ttf`）——原 Android API29+
 *   `Typeface.CustomFallbackBuilder` 串 Silkscreen→Fusion Pixel→系统回退
 *   链语义的构建期固化版：单 ttf 内拉丁/数字取 Silkscreen 字形，CJK/kana
 *   取 Fusion Pixel 字形（合并工具 `spikes/cmp-smoke/tools/merge_font.py`，
 *   交集码点归 Silkscreen=链首优先，upm 已归一缩放）。
 *
 * 必须合并体的原因（S3 实证）：CMP/Skiko 在 iOS 上 `FontFamily(listOf)`
 * 只做 weight/style 匹配、**不做缺字码点级联**——与 Android
 * `FontFamily(列表)` 同一陷阱，listOf(Silk,Fusion) 的 Fusion 排尾是死代码。
 * 合并单 ttf 让同一 FontFamily 声明在两平台得到同一链式渲染结果；
 * 双平台字体都缺的 codepoint 仍落系统回退（与链尾巴语义一致），且 API<29
 * 旧分支（无 CustomFallbackBuilder 时 CJK 落系统字体的降级形态）不复存在——
 * 合并体对老 API 反而是修复。
 *
 * Android 渲染等价论证：原链 Silkscreen→Fusion→系统 与合并体逐码点同结果
 * （S3 spike 六组截图对拍定案）；`Font(Res.font)` 走 CMP 资源管线落同一
 * typeface 加载路径，`R.font` 散件不再需要。
 */
val PixelBody: FontFamily
    @Composable get() {
        val fusion = Font(Res.font.fusion_pixel_12, weight = FontWeight.Normal)
        return remember(fusion) { FontFamily(listOf(fusion)) }
    }

val PixelDisplay: FontFamily
    @Composable get() {
        val regular = Font(Res.font.silkfusion_merged_regular, weight = FontWeight.Normal)
        val bold = Font(Res.font.silkfusion_merged_bold, weight = FontWeight.Bold)
        return remember(regular, bold) { FontFamily(listOf(regular, bold)) }
    }

/**
 * 缓存化像素字级表：在 `PixelTheme` 根节点按字族构造一次并经 [LocalPixelTypography] 下发，
 * 避免每处 `PixelTypography.*` 读取重复分配 `TextStyle` 与 `FontFamily`。
 */
@Immutable
class PixelTypographyScheme(
    val display: TextStyle,
    val title: TextStyle,
    val titleSm: TextStyle,
    val body: TextStyle,
    val bodySm: TextStyle,
    val caption: TextStyle,
    val mono: TextStyle,
    val chip: TextStyle,
    val lyric: TextStyle,
    val lyricCurrent: TextStyle,
)

internal val LocalPixelTypography = staticCompositionLocalOf<PixelTypographyScheme?> { null }

@Composable
internal fun rememberPixelTypographyScheme(): PixelTypographyScheme {
    val bodyFamily = PixelBody
    val displayFamily = PixelDisplay
    return remember(bodyFamily, displayFamily) {
        val lyric = pixelStyle(bodyFamily, 16, 26)
        PixelTypographyScheme(
            display = pixelStyle(displayFamily, 24, 32),
            title = pixelStyle(bodyFamily, 16, 24),
            titleSm = pixelStyle(displayFamily, 12, 16),
            body = pixelStyle(bodyFamily, 12, 18),
            bodySm = pixelStyle(bodyFamily, 11, 16),
            caption = pixelStyle(bodyFamily, 10, 14),
            mono = pixelStyle(displayFamily, 10, 14).copy(fontFeatureSettings = "tnum"),
            chip = pixelStyle(displayFamily, 8, 12),
            lyric = lyric,
            lyricCurrent = lyric,
        )
    }
}

/**
 * DESIGN.md §3.2 字级表。全部 `letterSpacing = 0`、`FontWeight.Normal`
 * （像素字体无可靠粗体，强调走反色块/主色，不用 Bold）。
 */
object PixelTypography {
    /** 24sp 展示大字——仅限短拉丁/数字（PS2P 风格），长句用 [title]。 */
    val display: TextStyle
        @Composable get() = LocalPixelTypography.current?.display ?: pixelStyle(PixelDisplay, 24, 32)

    /** 16sp 区块/TopBar/对话框标题。 */
    val title: TextStyle
        @Composable get() = LocalPixelTypography.current?.title ?: pixelStyle(PixelBody, 16, 24)

    /** 12sp 展示小号——播放器曲名（拉丁走 Silkscreen，CJK 落 Fusion）。 */
    val titleSm: TextStyle
        @Composable get() = LocalPixelTypography.current?.titleSm ?: pixelStyle(PixelDisplay, 12, 16)

    /** 12sp 正文/列表主行/按钮文字。 */
    val body: TextStyle
        @Composable get() = LocalPixelTypography.current?.body ?: pixelStyle(PixelBody, 12, 18)

    /** 11sp 次级行/说明文字（小屏正文下限）。 */
    val bodySm: TextStyle
        @Composable get() = LocalPixelTypography.current?.bodySm ?: pixelStyle(PixelBody, 11, 16)

    /** 10sp 徽标/时间戳/meta（CJK 绝对下限）。 */
    val caption: TextStyle
        @Composable get() = LocalPixelTypography.current?.caption ?: pixelStyle(PixelBody, 10, 14)

    /** 10sp 数字串——进度时间、比特率、计数。 */
    val mono: TextStyle
        @Composable get() = LocalPixelTypography.current?.mono
            ?: pixelStyle(PixelDisplay, 10, 14).copy(fontFeatureSettings = "tnum")

    /** 8sp 特性 chip / VIP·HTTP 徽标（拉丁短词专用）。 */
    val chip: TextStyle
        @Composable get() = LocalPixelTypography.current?.chip ?: pixelStyle(PixelDisplay, 8, 12)

    /** 16sp 歌词行。 */
    val lyric: TextStyle
        @Composable get() = LocalPixelTypography.current?.lyric ?: pixelStyle(PixelBody, 16, 26)

    /** 16sp 当前歌词行（不换号，换色+描边底块表达当前）。 */
    val lyricCurrent: TextStyle
        @Composable get() = LocalPixelTypography.current?.lyricCurrent ?: pixelStyle(PixelBody, 16, 26)
}

private fun pixelStyle(family: FontFamily, sizeSp: Int, lineSp: Int): TextStyle =
    TextStyle(
        fontFamily = family,
        fontSize = sizeSp.sp,
        lineHeight = lineSp.sp,
        fontWeight = FontWeight.Normal,
        letterSpacing = 0.sp,
    )
