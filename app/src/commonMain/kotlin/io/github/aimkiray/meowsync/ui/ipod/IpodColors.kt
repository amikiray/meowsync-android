package io.github.aimkiray.meowsync.ui.ipod

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.MarqueeSpacing
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import io.github.aimkiray.meowsync.core.data.SettingsRepository
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.aimkiray.meowsync.ui.pixel.LocalPixelEffects

/**
 * iPod Classic LCD tokens. Body/wheel colors live in [IpodDeviceChrome]
 * and stay independent of LCD light/dark.
 *
 * Header and selected fills follow tannerv ipod-classic-js (2-stop).
 * playbackIcon stays cyan. Body/wheel hex lives on [IpodDeviceChrome].
 */
@Immutable
class IpodColors(
    val background: Color,
    val surface: Color,
    val headerTop: Color,
    val headerMiddle: Color,
    val headerBottom: Color,
    val statusBarBorder: Color,
    val text: Color,
    val textSecondary: Color,
    val divider: Color,
    val selectedTop: Color,
    val selectedMiddle: Color,
    val selectedBottom: Color,
    val selectedForeground: Color,
    val selectedBorderTop: Color,
    val selectedBorderBottom: Color,
    val progressTrack: Color,
    val progressStops: List<Color>,
    val playbackIcon: Color,
    /** Field errors and player failure hints; never reuse [selectedBottom]. */
    val error: Color,
) {
    val headerBrush: Brush = Brush.verticalGradient(listOf(headerTop, headerBottom))
    val selectedBrush: Brush = Brush.verticalGradient(listOf(selectedTop, selectedBottom))
    val progressBrush: Brush = Brush.horizontalGradient(progressStops)
}

/** Light LCD — Classic white screen. Selected white-on-blue is the hardware look. */
val IpodLightColors = IpodColors(
    background = Color(0xFFFFFFFF),
    surface = Color(0xFFFAFAFA),
    headerTop = Color(0xFFFEFFFF),
    headerMiddle = Color(0xFFB1B6B9),
    headerBottom = Color(0xFFB1B6B9),
    statusBarBorder = Color(0xFF7995A3),
    text = Color(0xFF000000),
    textSecondary = Color(0xFF646464),
    divider = Color(0xFFC8C8C8),
    selectedTop = Color(0xFF3CB8FF),
    selectedMiddle = Color(0xFF347AB5),
    selectedBottom = Color(0xFF347AB5),
    selectedForeground = Color(0xFFFFFFFF),
    selectedBorderTop = Color(0xFF9ADEF8),
    selectedBorderBottom = Color(0xFF154E83),
    progressTrack = Color(0xFFD0D0D0),
    progressStops = listOf(
        Color(0xFF9ADEF8),
        Color(0xFF1577C2),
        Color(0xFF0D5FA8),
        Color(0xFF0A4F8C),
    ),
    playbackIcon = Color(0xFF3DC4F1),
    error = Color(0xFFB3261E),
)

/** Dark LCD — not a pixel-art invert; a dim Classic screen. */
val IpodDarkColors = IpodColors(
    background = Color(0xFF121418),
    surface = Color(0xFF1C2026),
    headerTop = Color(0xFF333942),
    headerMiddle = Color(0xFF2B3138),
    headerBottom = Color(0xFF22272E),
    statusBarBorder = Color(0xFF3E4045),
    text = Color(0xFFE8EAED),
    textSecondary = Color(0xFFB0B6C0),
    divider = Color(0xFF2A3038),
    selectedTop = Color(0xFF3CB8FF),
    selectedMiddle = Color(0xFF347AB5),
    selectedBottom = Color(0xFF347AB5),
    selectedForeground = Color(0xFFFFFFFF),
    selectedBorderTop = Color(0xFF4A8FBF),
    selectedBorderBottom = Color(0xFF0E2A48),
    progressTrack = Color(0xFF2A3038),
    progressStops = listOf(
        Color(0xFF4A8FBF),
        Color(0xFF245F95),
        Color(0xFF194775),
        Color(0xFF0E2A48),
    ),
    playbackIcon = Color(0xFF3DC4F1),
    error = Color(0xFFFF6B6B),
)

val LocalIpodColors = staticCompositionLocalOf { IpodLightColors }

@Immutable
class IpodDeviceChrome(
    val bodyTop: Color,
    val bodyBottom: Color,
    val wheel: Color,
    val wheelInnerTop: Color,
    val wheelInnerBottom: Color,
    val accent: Color,
    val icon: Color,
    val control: Color,
    val controlBorder: Color,
    val noiseAlpha: Float,
    val isDarkChassis: Boolean = false,
    val vignetteColor: Color = if (isDarkChassis) Color.Black else Color(0xFF555555),
    val wheelBorder: Color = controlBorder,
) {
    /**
     * tannerv `#e3e3e3 → #d6d6d6` / `#7d7c7d → #1e1e1e` with an ease so a
     * tall phone column reads as a lit metal face, not a two-stop wipe.
     */
    val bodyBrush: Brush = Brush.verticalGradient(
        0.00f to bodyTop,
        0.22f to lerp(bodyTop, bodyBottom, 0.12f),
        0.70f to lerp(bodyTop, bodyBottom, 0.55f),
        1.00f to bodyBottom,
    )
    val innerButtonBrush: Brush = Brush.verticalGradient(listOf(wheelInnerTop, wheelInnerBottom))
}

val IpodSilverChrome = IpodDeviceChrome(
    bodyTop = Color(0xFFE3E3E3),
    bodyBottom = Color(0xFFD6D6D6),
    wheel = Color(0xFFFFFFFF),
    wheelInnerTop = Color(0xFFBFBFBF),
    wheelInnerBottom = Color(0xFFBFBFBF),
    accent = Color(0xFFAFAFAF),
    icon = Color(0xFFAFAFAF),
    control = Color(0xFFFFFFFF),
    controlBorder = Color(0xFFB9B9B9),
    noiseAlpha = 0f,
    isDarkChassis = false,
)

val IpodBlackChrome = IpodDeviceChrome(
    bodyTop = Color(0xFF7D7C7D),
    bodyBottom = Color(0xFF1E1E1E),
    wheel = Color(0xFF2A2A2A),
    wheelInnerTop = Color(0xFF323232),
    wheelInnerBottom = Color(0xFF323232),
    accent = Color(0xFFFFFFFF),
    icon = Color(0xFFFFFFFF),
    control = Color(0xFF7D7C7D),
    controlBorder = Color(0xFF1A1A1A),
    noiseAlpha = 0f,
    isDarkChassis = true,
)

/** 经典 U2 特别版：曜石黑机身 + 绯红转盘 + 炭黑中央键 */
val IpodU2Chrome = IpodDeviceChrome(
    bodyTop = Color(0xFF6B6A6C),
    bodyBottom = Color(0xFF1A1A1C),
    wheel = Color(0xFFD61F2C),
    wheelInnerTop = Color(0xFF1A1A1C),
    wheelInnerBottom = Color(0xFF1A1A1C),
    accent = Color(0xFFFFFFFF),
    icon = Color(0xFFFFFFFF),
    control = Color(0xFF3E3E42),
    controlBorder = Color(0xFF1A1A1C),
    noiseAlpha = 0f,
    isDarkChassis = true,
    wheelBorder = Color(0xFF7D111A),
)

/** 樱花粉特别版：珍珠粉白机身 + 樱花粉转盘 + 纯白柔粉凹面中央键 */
val IpodSakuraChrome = IpodDeviceChrome(
    bodyTop = Color(0xFFF3ECEF),
    bodyBottom = Color(0xFFE3D8DD),
    wheel = Color(0xFFE67899),
    wheelInnerTop = Color(0xFFD89EB0),
    wheelInnerBottom = Color(0xFFD89EB0),
    accent = Color(0xFFFFFFFF),
    icon = Color(0xFFFFFFFF),
    control = Color(0xFFFFFFFF),
    controlBorder = Color(0xFFD9A6B5),
    noiseAlpha = 0f,
    isDarkChassis = false,
    vignetteColor = Color(0xFF6A5960),
    wheelBorder = Color(0xFFC96081),
)

/** 暗夜粉特别版：曜石黑机身 + 玫瑰粉转盘 + 炭黑中央键 */
val IpodBlackPinkChrome = IpodDeviceChrome(
    bodyTop = Color(0xFF6E6B6E),
    bodyBottom = Color(0xFF1C1B1D),
    wheel = Color(0xFFE1608B),
    wheelInnerTop = Color(0xFF1C1B1D),
    wheelInnerBottom = Color(0xFF1C1B1D),
    accent = Color(0xFFFFFFFF),
    icon = Color(0xFFFFFFFF),
    control = Color(0xFF3F3D42),
    controlBorder = Color(0xFF1C1B1D),
    noiseAlpha = 0f,
    isDarkChassis = true,
    wheelBorder = Color(0xFF963455),
)

/** 红圈银特别版：经典银白机身 + 绯红转盘 + 纯白中央键 */
val IpodRedWheelChrome = IpodDeviceChrome(
    bodyTop = Color(0xFFE5E5E5),
    bodyBottom = Color(0xFFD7D7D7),
    wheel = Color(0xFFD61F2C),
    wheelInnerTop = Color(0xFFC4B6B8),
    wheelInnerBottom = Color(0xFFC4B6B8),
    accent = Color(0xFFFFFFFF),
    icon = Color(0xFFFFFFFF),
    control = Color(0xFFFFFFFF),
    controlBorder = Color(0xFFB5A9AB),
    noiseAlpha = 0f,
    isDarkChassis = false,
    wheelBorder = Color(0xFFA31621),
)

fun ipodDeviceChrome(deviceColor: String): IpodDeviceChrome = when (deviceColor) {
    SettingsRepository.DEVICE_COLOR_BLACK -> IpodBlackChrome
    SettingsRepository.DEVICE_COLOR_U2 -> IpodU2Chrome
    SettingsRepository.DEVICE_COLOR_SAKURA -> IpodSakuraChrome
    SettingsRepository.DEVICE_COLOR_BLACK_PINK -> IpodBlackPinkChrome
    SettingsRepository.DEVICE_COLOR_RED_WHEEL -> IpodRedWheelChrome
    else -> IpodSilverChrome
}

/**
 * tannerv.com/ipod stack: `-apple-system, BlinkMacSystemFont, Segoe UI, Roboto,
 * …, sans-serif`. [FontFamily.Default] is that stack (SF on iOS, Roboto on
 * Android). Do not bundle Helvetica. Do not force [FontFamily.SansSerif]
 * (iOS generic sans can resolve to Helvetica Neue).
 */
internal val IpodLcdFontFamily: FontFamily = FontFamily.Default

private val LcdLineHeightStyle = LineHeightStyle(
    alignment = LineHeightStyle.Alignment.Center,
    trim = LineHeightStyle.Trim.None,
)

/** CSS `normal` ≈ 1.2; lineHeight is explicit so 13/14/16 match the web LCD. */
private fun lcdStyle(
    weight: FontWeight,
    size: TextUnit,
    lineHeight: TextUnit = (size.value * 1.2f).sp,
): TextStyle = TextStyle(
    fontFamily = IpodLcdFontFamily,
    fontWeight = weight,
    fontSize = size,
    lineHeight = lineHeight,
    letterSpacing = 0.sp,
    lineHeightStyle = LcdLineHeightStyle,
)

/**
 * LCD type: tannerv sizes and weights. h3 labels are 700; now playing is 600;
 * settings preview is 500; sublabels are 400. Sizes respect font scale.
 */
object IpodTypography {
    val family: FontFamily = IpodLcdFontFamily

    /** Settings preview title — 16px / 500. */
    val title = lcdStyle(FontWeight.Medium, 16.sp, 19.2.sp)

    val body = lcdStyle(FontWeight.Normal, 16.sp, 19.2.sp)

    val bodySm = lcdStyle(FontWeight.Normal, 13.sp, 15.6.sp)

    val caption = lcdStyle(FontWeight.Normal, 12.sp, 14.4.sp)

    /** Menu / settings label — h3 14px / 700. */
    val menu = lcdStyle(FontWeight.Bold, 14.sp, 18.67.sp)

    /** Status bar title — h3 13px / 700. */
    val statusTitle = lcdStyle(FontWeight.Bold, 13.sp, 15.6.sp)

    /** Playlist / track title — h3 14px / 700. */
    val mediaTitle = lcdStyle(FontWeight.Bold, 14.sp, 16.8.sp)

    /** List sublabel — 12px / 400. */
    val mediaSubtitle = lcdStyle(FontWeight.Normal, 12.sp, 14.4.sp)

    /** Now Playing title — 0.92rem / 600. */
    val nowPlayingTitle = lcdStyle(FontWeight.SemiBold, 14.72.sp, 17.664.sp)

    /** Now Playing artist/album — 0.75rem / 600. */
    val nowPlayingMeta = lcdStyle(FontWeight.SemiBold, 12.sp, 14.4.sp)

    /** Cover Flow album/playlist line — Classipod bold black larger line. */
    val coverTitle = lcdStyle(FontWeight.Bold, 16.sp, 19.2.sp)

    /** Cover Flow artist/count line — smaller regular line under the bold title. */
    val coverSubtitle = lcdStyle(FontWeight.Normal, 14.sp, 16.8.sp)

    /** Settings split preview value — 14px / 500. */
    val previewValue = lcdStyle(FontWeight.Medium, 14.sp, 16.8.sp)

    /** Tabular monospace track duration — guarantees aligned `:` and digit columns across OEM fonts. */
    val duration = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        lineHeight = 14.4.sp,
        letterSpacing = 0.sp,
        fontFeatureSettings = "tnum",
        lineHeightStyle = LcdLineHeightStyle,
    )
}

/**
 * Map PixelTypography metrics onto [IpodTypography].
 * Already-LCD styles keep their IpodTypography slot.
 */
internal fun lcdTypography(style: TextStyle): TextStyle {
    if (style.fontFamily == FontFamily.Monospace) {
        return if (style.fontFeatureSettings == "tnum") {
            style
        } else {
            style.copy(fontFeatureSettings = "tnum")
        }
    }
    if (style.fontFeatureSettings == "tnum") {
        return IpodTypography.duration
    }
    if (style.fontFamily == IpodLcdFontFamily) {
        return when {
            style.fontWeight == FontWeight.Medium &&
                style.fontSize == IpodTypography.title.fontSize -> IpodTypography.title
            style.fontSize == IpodTypography.body.fontSize -> IpodTypography.body
            style.fontSize == IpodTypography.bodySm.fontSize -> IpodTypography.bodySm
            style.fontSize == IpodTypography.caption.fontSize -> IpodTypography.caption
            else -> style
        }
    }
    val size = style.fontSize
    val line = style.lineHeight
    return when {
        size.value >= 20f -> IpodTypography.title
        size.value >= 15f ->
            if (line.value >= 26f) IpodTypography.body else IpodTypography.title
        size.value >= 12f -> IpodTypography.body
        size.value >= 11f -> IpodTypography.bodySm
        else -> IpodTypography.caption
    }
}

@Composable
internal fun IpodText(
    text: String,
    modifier: Modifier = Modifier,
    style: TextStyle = IpodTypography.body,
    color: Color = LocalIpodColors.current.text,
    maxLines: Int = Int.MAX_VALUE,
    overflow: TextOverflow = TextOverflow.Clip,
    softWrap: Boolean = true,
    textAlign: TextAlign? = null,
) {
    Text(
        text = text,
        modifier = modifier,
        color = color,
        style = style,
        maxLines = maxLines,
        overflow = overflow,
        softWrap = softWrap,
        textAlign = textAlign,
        fontFamily = style.fontFamily ?: IpodLcdFontFamily,
    )
}

internal val IpodMarqueeVelocity = 22.dp
internal const val IPOD_MARQUEE_INITIAL_DELAY_MS = 1_500
internal const val IPOD_MARQUEE_REPEAT_DELAY_MS = 3_000
internal val IpodMarqueeSpacing = 36.dp
internal val IpodMarqueeLeftFade = 6.dp
internal val IpodMarqueeRightFade = 16.dp

/** Overflowing titles marquee when enabled and reduced-motion is off; otherwise ellipsis. */
internal fun ipodOverflowIsMarquee(
    reducedMotion: Boolean,
    marqueeEnabled: Boolean = true,
): Boolean = marqueeEnabled && !reducedMotion

/** True only when measured single-line text exceeds a positive container width. */
internal fun ipodMarqueeOverflows(
    textWidthPx: Int,
    containerWidthPx: Int,
): Boolean = containerWidthPx > 0 && textWidthPx > containerWidthPx

/**
 * One-line LCD title: calm iPod Classic marquee clock with soft alpha edge
 * feathering when [marqueeEnabled] is true, reduced-motion is off, and the text
 * actually overflows its container; short names and disabled/reduced-motion
 * slots stay static with zero offscreen layer overhead.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun IpodOverflowText(
    text: String,
    color: Color,
    style: TextStyle,
    modifier: Modifier = Modifier,
    textAlign: TextAlign = TextAlign.Start,
    marqueeEnabled: Boolean = true,
) {
    val marquee = ipodOverflowIsMarquee(LocalPixelEffects.current.reducedMotion, marqueeEnabled)
    var containerWidthPx by remember { mutableIntStateOf(0) }
    var textWidthPx by remember(text, style, marquee) { mutableIntStateOf(0) }
    val showFade = marquee && ipodMarqueeOverflows(textWidthPx, containerWidthPx)
    Box(
        modifier = modifier
            .onSizeChanged { containerWidthPx = it.width }
            .then(
                if (showFade) {
                    Modifier
                        .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
                        .drawWithCache {
                            val w = size.width
                            val fadeBrush = if (w > 0f) {
                                val leftFrac = (
                                    IpodMarqueeLeftFade.toPx().coerceAtMost(w * 0.25f) / w
                                    ).coerceIn(0f, 0.25f)
                                val rightFadeFrac = (
                                    IpodMarqueeRightFade.toPx().coerceAtMost(w * 0.5f) / w
                                    ).coerceIn(0f, 0.5f)
                                val rightFrac = (1f - rightFadeFrac)
                                    .coerceAtLeast(leftFrac + 0.01f)
                                    .coerceAtMost(1f)
                                Brush.horizontalGradient(
                                    colorStops = arrayOf(
                                        0f to Color.Black.copy(alpha = 0.45f),
                                        leftFrac to Color.Black,
                                        rightFrac to Color.Black,
                                        1f to Color.Transparent,
                                    ),
                                    startX = 0f,
                                    endX = w,
                                )
                            } else {
                                null
                            }
                            onDrawWithContent {
                                drawContent()
                                if (fadeBrush != null) {
                                    drawRect(
                                        brush = fadeBrush,
                                        blendMode = BlendMode.DstIn,
                                    )
                                }
                            }
                        }
                } else {
                    Modifier
                },
            ),
    ) {
        if (marquee) {
            key(text) {
                Text(
                    text = text,
                    modifier = Modifier
                        .fillMaxWidth()
                        .basicMarquee(
                            iterations = Int.MAX_VALUE,
                            repeatDelayMillis = IPOD_MARQUEE_REPEAT_DELAY_MS,
                            initialDelayMillis = IPOD_MARQUEE_INITIAL_DELAY_MS,
                            spacing = MarqueeSpacing(IpodMarqueeSpacing),
                            velocity = IpodMarqueeVelocity,
                        ),
                    color = color,
                    style = style,
                    maxLines = 1,
                    overflow = TextOverflow.Clip,
                    textAlign = textAlign,
                    fontFamily = IpodLcdFontFamily,
                    onTextLayout = { textWidthPx = it.size.width },
                )
            }
        } else {
            Text(
                text = text,
                modifier = Modifier.fillMaxWidth(),
                color = color,
                style = style,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = textAlign,
                fontFamily = IpodLcdFontFamily,
            )
        }
    }
}
