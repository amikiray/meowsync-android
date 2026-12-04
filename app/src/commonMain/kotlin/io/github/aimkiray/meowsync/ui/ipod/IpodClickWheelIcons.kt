package io.github.aimkiray.meowsync.ui.ipod

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Click-wheel glyphs from tvillarete/ipod-classic-js (MIT) SVG paths.
 * MENU is a path, not text. Play-pause includes the triangle and both bars.
 *
 * [ImageVector] default size matches the SVG viewBox (1 unit = 1 dp) so
 * [androidx.compose.ui.layout.ContentScale.Fit] in the CSS box is SVG
 * `preserveAspectRatio="xMidYMid meet"`. A mismatched default (45×17 dp
 * into a 61×17 viewBox) stretches MENU into a different typeface.
 */
internal object IpodClickWheelIcons {
    val Menu: ImageVector by lazy {
        wheelIcon("WheelMenu", 61.dp, 17.dp, 61f, 17f, MENU_PATH)
    }
    val Rewind: ImageVector by lazy {
        wheelIcon(
            "WheelRewind",
            33.dp,
            16.dp,
            33f,
            16f,
            "M17 8L29 1.0718V14.9282L17 8Z",
            "M4 8L16 1.0718V14.9282L4 8Z",
            // rect (4,16,4×15) rotated −180° about (4,16), matching RewindIcon
            "M0 1h4v15h-4z",
        )
    }
    val FastForward: ImageVector by lazy {
        wheelIcon(
            "WheelFastForward",
            33.dp,
            16.dp,
            33f,
            16f,
            "M16 8L4 14.9282L4 1.0718L16 8Z",
            "M29 8L17 14.9282V1.0718L29 8Z",
            "M29 0h4v15h-4z",
        )
    }
    val PlayPause: ImageVector by lazy {
        wheelIcon(
            "WheelPlayPause",
            39.dp,
            18.dp,
            39f,
            18f,
            "M18 9L4.5 16.7942L4.5 1.20577L18 9Z",
            "M26 1h4v16h-4z",
            "M35 1h4v16h-4z",
        )
    }
}

/** tannerv CSS width×height of each glyph's `<svg>` box. */
internal val WheelMenuBox = 45.dp to 17.dp
internal val WheelSkipBox = 25.dp to 16.dp
internal val WheelPlayPauseBox = 27.dp to 15.dp

/** Visual ink size of an SVG with `preserveAspectRatio="xMidYMid meet"`. */
internal fun wheelSvgMeetSize(
    cssWidth: Float,
    cssHeight: Float,
    viewportWidth: Float,
    viewportHeight: Float,
): Pair<Float, Float> {
    val scale = minOf(cssWidth / viewportWidth, cssHeight / viewportHeight)
    return viewportWidth * scale to viewportHeight * scale
}

private const val MENU_PATH =
    "M10.6177 0.885742H15.1602V16H12.2173V5.77686C12.2173 5.48291 12.2207 5.07275 " +
        "12.2275 4.54639C12.2344 4.01318 12.2378 3.60303 12.2378 3.31592L9.37695 16H6.31104" +
        "L3.4707 3.31592C3.4707 3.60303 3.47412 4.01318 3.48096 4.54639C3.48779 5.07275 " +
        "3.49121 5.48291 3.49121 5.77686V16H0.54834V0.885742H5.14209L7.89014 12.77L10.6177 " +
        "0.885742ZM29.6895 3.56201H21.6915V6.77148H29.0333V9.39648H21.6915V13.2827H30.0587" +
        "V16H18.6051V0.885742H29.6895V3.56201ZM32.8883 0.885742H36.2004L42.2194 11.437" +
        "V0.885742H45.1623V16H42.0041L35.8312 5.26416V16H32.8883V0.885742ZM48.5354 " +
        "0.885742H51.7449V10.1758C51.7449 11.2148 51.8679 11.9736 52.114 12.4521C52.4968 " +
        "13.2998 53.3308 13.7236 54.616 13.7236C55.8943 13.7236 56.7248 13.2998 57.1077 " +
        "12.4521C57.3537 11.9736 57.4768 11.2148 57.4768 10.1758V0.885742H60.6863V10.1758" +
        "C60.6863 11.7822 60.4368 13.0332 59.9377 13.9287C59.008 15.5693 57.2341 16.3896 " +
        "54.616 16.3896C51.9978 16.3896 50.2204 15.5693 49.2839 13.9287C48.7849 13.0332 " +
        "48.5354 11.7822 48.5354 10.1758V0.885742Z"

private fun wheelIcon(
    name: String,
    defaultWidth: Dp,
    defaultHeight: Dp,
    viewportWidth: Float,
    viewportHeight: Float,
    vararg paths: String,
    extra: (ImageVector.Builder.() -> Unit)? = null,
): ImageVector {
    val builder = ImageVector.Builder(
        name = name,
        defaultWidth = defaultWidth,
        defaultHeight = defaultHeight,
        viewportWidth = viewportWidth,
        viewportHeight = viewportHeight,
    )
    for (d in paths) builder.filled(d)
    extra?.invoke(builder)
    return builder.build()
}

private fun ImageVector.Builder.filled(d: String) {
    addPath(
        pathData = PathParser().parsePathString(d).toNodes(),
        fill = SolidColor(Color.Black),
    )
}
