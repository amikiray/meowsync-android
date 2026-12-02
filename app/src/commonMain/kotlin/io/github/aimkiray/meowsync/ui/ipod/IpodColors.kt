package io.github.aimkiray.meowsync.ui.ipod

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.sp

/**
 * iPod Classic LCD tokens. Body/wheel colors live in [IpodDeviceChrome]
 * and stay independent of LCD light/dark.
 *
 * Hex values follow the public ClassiPod AppPalette / Classic 5th–6th gen
 * screen (verified against that reference, then assigned to original tokens).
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
    val headerBrush: Brush
        get() = Brush.verticalGradient(
            colorStops = arrayOf(
                0f to headerTop,
                0.53f to headerMiddle,
                1f to headerBottom,
            ),
        )
    val selectedBrush: Brush
        get() = Brush.verticalGradient(
            colorStops = arrayOf(
                0f to selectedTop,
                0.4f to selectedMiddle,
                1f to selectedBottom,
            ),
        )
    val progressBrush: Brush
        get() = Brush.horizontalGradient(progressStops)
}

/** Light LCD — Classic white screen. Selected white-on-blue is the hardware look. */
val IpodLightColors = IpodColors(
    background = Color(0xFFFFFFFF),
    surface = Color(0xFFFAFAFA),
    headerTop = Color(0xFFFAFAFA),
    headerMiddle = Color(0xFFD1D1D1),
    headerBottom = Color(0xFFABABAB),
    statusBarBorder = Color(0xFF6A6A6A),
    text = Color(0xFF000000),
    textSecondary = Color(0xFF4A4A4A),
    divider = Color(0xFFC8C8C8),
    selectedTop = Color(0xFF3EABE3),
    selectedMiddle = Color(0xFF339CDD),
    selectedBottom = Color(0xFF1584D3),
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
    selectedTop = Color(0xFF245F95),
    selectedMiddle = Color(0xFF1E5385),
    selectedBottom = Color(0xFF194775),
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
) {
    val bodyBrush: Brush
        get() = Brush.verticalGradient(listOf(bodyTop, bodyBottom))
    val innerButtonBrush: Brush
        get() = Brush.verticalGradient(listOf(wheelInnerTop, wheelInnerBottom))
}

val IpodSilverChrome = IpodDeviceChrome(
    bodyTop = Color(0xFFF2F2F2),
    bodyBottom = Color(0xFFADADAD),
    wheel = Color(0xFFFFFFFF),
    wheelInnerTop = Color(0xFFB1B1B0),
    wheelInnerBottom = Color(0xFFE1E1E1),
    accent = Color(0xFF8793A0),
    icon = Color(0xFF8793A0),
    control = Color(0xFFFFFFFF),
    controlBorder = Color(0xFFAEADAD),
    noiseAlpha = 1f,
)

val IpodBlackChrome = IpodDeviceChrome(
    bodyTop = Color(0xFF939295),
    bodyBottom = Color(0xFF262527),
    wheel = Color(0xFF212122),
    wheelInnerTop = Color(0xFF282829),
    wheelInnerBottom = Color(0xFF676467),
    accent = Color(0xFFFFFFFF),
    icon = Color(0xFFFFFFFF),
    control = Color(0xFF212122),
    controlBorder = Color(0xFF000000),
    noiseAlpha = 0.3f,
)

fun ipodDeviceChrome(deviceColor: String): IpodDeviceChrome =
    if (deviceColor == "black") IpodBlackChrome else IpodSilverChrome

/** SansSerif only — no Helvetica, no bundled face. Sizes respect font scale. */
object IpodTypography {
    val title = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 16.sp,
        lineHeight = 22.sp,
    )
    val body = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 16.sp,
        lineHeight = 22.sp,
    )
    val bodySm = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 13.sp,
        lineHeight = 18.sp,
    )
    val caption = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        lineHeight = 16.sp,
    )
    val menu = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Bold,
        fontSize = 16.sp,
        lineHeight = 19.2.sp,
    )
    val statusTitle = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Bold,
        fontSize = 14.sp,
        lineHeight = 16.8.sp,
    )
    val mediaTitle = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Bold,
        fontSize = 18.sp,
        lineHeight = 21.6.sp,
    )
    val mediaSubtitle = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Bold,
        fontSize = 14.sp,
        lineHeight = 16.8.sp,
    )
}

/**
 * Map PixelTypography metrics onto [IpodTypography].
 * Already-LCD (SansSerif) styles keep their IpodTypography slot.
 */
internal fun lcdTypography(style: TextStyle): TextStyle {
    if (style.fontFamily == FontFamily.SansSerif) {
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
    textAlign: TextAlign? = null,
) {
    Text(
        text = text,
        modifier = modifier,
        color = color,
        style = style,
        maxLines = maxLines,
        overflow = overflow,
        textAlign = textAlign,
        fontFamily = FontFamily.SansSerif,
    )
}
