package app.meowsync.ui.pixel

import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import app.meowsync.R

/**
 * DESIGN.md §3 字体系统。
 *
 * - [PixelBody]：Fusion Pixel 12px 等宽（GB2312 子集）——正文/CJK 主力，
 *   缺字落平台自动回退。
 * - [PixelDisplay]：Silkscreen（拉丁/数字街机字）——经平台
 *   `Typeface.CustomFallbackBuilder` 串链 Silkscreen → Fusion Pixel →
 *   系统回退，CJK 字形落 Fusion Pixel 而非系统字体（API < 29 无链式回退，
 *   退化为 Silkscreen + 系统回退——展示位 CJK 属降级可接受）。
 *
 * 注意：Compose `FontFamily(Font, Font, …)` 的字体列表只按 weight/style
 * 匹配，**不做缺字回退**——把 Fusion Pixel 排在 Silkscreen 后面是死代码，
 * 缺字永远落平台字体解析。所以 API<29 分支只列 Silkscreen，CJK 诚实交给
 * 系统回退。
 */
val PixelBody: FontFamily = FontFamily(
    Font(R.font.fusion_pixel_12, weight = FontWeight.Normal),
)

val PixelDisplay: FontFamily
    @Composable get() {
        val context = LocalContext.current
        return remember {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                buildDisplayTypefaceChain(context)
            } else {
                // API26–28：无 CustomFallbackBuilder；FontFamily 列表不做
                // 缺字回退（fusion 排尾够不到），只列 Silkscreen，CJK 落系统回退。
                FontFamily(
                    Font(R.font.silkscreen_regular, weight = FontWeight.Normal),
                    Font(R.font.silkscreen_bold, weight = FontWeight.Bold),
                )
            }
        }
    }

/** Silkscreen(reg+bold) platform family，Fusion Pixel 作 glyph fallback，最后系统回退。 */
@RequiresApi(Build.VERSION_CODES.Q)
private fun buildDisplayTypefaceChain(context: android.content.Context): FontFamily {
    val platform = runCatching {
        val res = context.resources
        val silk = android.graphics.fonts.FontFamily.Builder(
            android.graphics.fonts.Font.Builder(res, R.font.silkscreen_regular).build(),
        ).addFont(
            android.graphics.fonts.Font.Builder(res, R.font.silkscreen_bold).build(),
        ).build()
        val fallback = android.graphics.fonts.FontFamily.Builder(
            android.graphics.fonts.Font.Builder(res, R.font.fusion_pixel_12).build(),
        ).build()
        android.graphics.Typeface.CustomFallbackBuilder(silk)
            .addCustomFallback(fallback)
            .setSystemFallback("sans-serif")
            .build()
    }.getOrNull() ?: return FontFamily(
        Font(R.font.silkscreen_regular, weight = FontWeight.Normal),
        Font(R.font.silkscreen_bold, weight = FontWeight.Bold),
    )
    return FontFamily(platform)
}

/**
 * DESIGN.md §3.2 字级表。全部 `letterSpacing = 0`、`FontWeight.Normal`
 * （像素字体无可靠粗体，强调走反色块/主色，不用 Bold）。
 */
object PixelTypography {
    /** 24sp 展示大字——仅限短拉丁/数字（PS2P 风格），长句用 [title]。 */
    val display: TextStyle
        @Composable get() = pixelStyle(PixelDisplay, 24, 32)

    /** 16sp 区块/TopBar/对话框标题。 */
    val title: TextStyle
        @Composable get() = pixelStyle(PixelBody, 16, 24)

    /** 12sp 展示小号——播放器曲名（拉丁走 Silkscreen，CJK 落 Fusion）。 */
    val titleSm: TextStyle
        @Composable get() = pixelStyle(PixelDisplay, 12, 16)

    /** 12sp 正文/列表主行/按钮文字。 */
    val body: TextStyle
        @Composable get() = pixelStyle(PixelBody, 12, 18)

    /** 11sp 次级行/说明文字（小屏正文下限）。 */
    val bodySm: TextStyle
        @Composable get() = pixelStyle(PixelBody, 11, 16)

    /** 10sp 徽标/时间戳/meta（CJK 绝对下限）。 */
    val caption: TextStyle
        @Composable get() = pixelStyle(PixelBody, 10, 14)

    /** 10sp 数字串——进度时间、比特率、计数。 */
    val mono: TextStyle
        @Composable get() = pixelStyle(PixelDisplay, 10, 14)

    /** 8sp 特性 chip / VIP·HTTP 徽标（拉丁短词专用）。 */
    val chip: TextStyle
        @Composable get() = pixelStyle(PixelDisplay, 8, 12)

    /** 16sp 歌词行。 */
    val lyric: TextStyle
        @Composable get() = pixelStyle(PixelBody, 16, 26)

    /** 16sp 当前歌词行（不换号，换色+描边底块表达当前）。 */
    val lyricCurrent: TextStyle
        @Composable get() = pixelStyle(PixelBody, 16, 26)
}

private fun pixelStyle(family: FontFamily, sizeSp: Int, lineSp: Int): TextStyle =
    TextStyle(
        fontFamily = family,
        fontSize = sizeSp.sp,
        lineHeight = lineSp.sp,
        fontWeight = FontWeight.Normal,
        letterSpacing = 0.sp,
    )
