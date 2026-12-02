package io.github.aimkiray.meowsync.ui.ipod

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.aimkiray.meowsync.generated.resources.Res
import io.github.aimkiray.meowsync.generated.resources.ipod_noise
import org.jetbrains.compose.resources.painterResource

internal val IpodFrameMaxWidth = 450.dp
internal val IpodFrameMaxHeight = 960.dp
internal val IpodLcdHeight = 310.dp
internal val IpodLcdBezel = 5.dp
internal val IpodPadH = 20.dp
internal val IpodPadT = 30.dp
internal val IpodPadB = 20.dp
internal val IpodMinFullHeight = 520.dp
internal val IpodMinWheelDiameter = 152.dp
internal val IpodMinGap = 8.dp
internal const val IpodWheelRatio = 0.61f
internal const val IpodSelectRatio = 0.2175f

/**
 * Device-column geometry from the usable viewport (after system insets,
 * before decorative device padding). Non-positive space is no-draw.
 */
@Immutable
data class IpodShellLayout(
    val columnWidth: Dp,
    val columnHeight: Dp,
    val lcdHeight: Dp,
    val wheelDiameter: Dp,
    val selectDiameter: Dp,
    val showWheel: Boolean,
) {
    val compact: Boolean get() = !showWheel
}

fun ipodShellLayout(usableWidth: Dp, usableHeight: Dp): IpodShellLayout {
    val width = usableWidth.coerceAtLeast(0.dp)
    val height = usableHeight.coerceAtLeast(0.dp)
    val columnW = minOf(width - IpodPadH * 2, IpodFrameMaxWidth).coerceAtLeast(0.dp)
    val columnH = minOf(height - IpodPadT - IpodPadB, IpodFrameMaxHeight).coerceAtLeast(0.dp)
    val preferred = (columnW + IpodPadH * 2) * IpodWheelRatio
    val heightRoom = (columnH - IpodLcdHeight - IpodMinGap).coerceAtLeast(0.dp)
    val fitted = minOf(preferred, columnW, heightRoom).coerceAtLeast(0.dp)
    val showWheel = height >= IpodMinFullHeight && fitted >= IpodMinWheelDiameter
    val select = if (fitted > 0.dp) fitted * (IpodSelectRatio / IpodWheelRatio) else 0.dp
    val lcd = if (showWheel) IpodLcdHeight else minOf(IpodLcdHeight, columnH)
    return IpodShellLayout(
        columnWidth = columnW,
        columnHeight = columnH,
        lcdHeight = lcd.coerceAtLeast(0.dp),
        wheelDiameter = if (showWheel) fitted else 0.dp,
        selectDiameter = if (showWheel) select else 0.dp,
        showWheel = showWheel,
    )
}

/** Compact ≡ wheel omitted. [width]/[height] are the usable viewport before padding. */
internal fun isIpodCompact(width: Dp, height: Dp): Boolean =
    !ipodShellLayout(width, height).showWheel

/**
 * Presentation-only shell wrapper. One [content] call site in full, compact,
 * and unframed modes so Scaffold/NavHost identity survives Pixel↔iPod and
 * auth↔Home. Disabled = a full-size neutral container (no cap, body paint,
 * padding, bezel, or wheel). Enabled = centered column (inner cap 450×960
 * after L20/T30/R20/B20 padding) that owns body gradient, noise texture,
 * and bezel. Compact/roomy only toggles [showWheel] and LCD height.
 */
@Composable
fun IpodDeviceFrame(
    enabled: Boolean,
    showWheel: Boolean,
    deviceColor: String,
    lcdHeight: Dp = IpodLcdHeight,
    wheel: @Composable () -> Unit,
    content: @Composable () -> Unit,
) {
    val chrome = if (enabled) ipodDeviceChrome(deviceColor) else null
    val lcd = if (enabled) LocalIpodColors.current else null
    val screenHeight = if (enabled) lcdHeight.coerceAtLeast(0.dp) else 0.dp
    Box(
        Modifier
            .fillMaxSize()
            .then(if (enabled) Modifier.background(Color.Black) else Modifier),
        contentAlignment = if (enabled) Alignment.Center else Alignment.TopStart,
    ) {
        Box(
            Modifier
                .then(
                    if (enabled) {
                        Modifier
                            .windowInsetsPadding(WindowInsets.systemBars)
                            .consumeWindowInsets(WindowInsets.systemBars)
                            .widthIn(max = IpodFrameMaxWidth + IpodPadH * 2)
                            .heightIn(max = IpodFrameMaxHeight + IpodPadT + IpodPadB)
                    } else {
                        Modifier
                    },
                )
                .fillMaxWidth()
                .fillMaxHeight()
                .then(
                    if (chrome != null) {
                        Modifier
                            .clip(RectangleShape)
                            .background(chrome.bodyBrush)
                    } else {
                        Modifier
                    },
                ),
        ) {
            if (chrome != null) {
                IpodNoiseOverlay(
                    alpha = chrome.noiseAlpha,
                    modifier = Modifier.matchParentSize(),
                )
            }
            Column(
                Modifier
                    .fillMaxSize()
                    .then(
                        if (enabled) {
                            Modifier.padding(
                                start = IpodPadH,
                                top = IpodPadT,
                                end = IpodPadH,
                                bottom = IpodPadB,
                            )
                        } else {
                            Modifier
                        },
                    ),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = if (enabled && !showWheel) {
                    Arrangement.Center
                } else {
                    Arrangement.Top
                },
            ) {
                Box(
                    Modifier
                        .then(
                            if (lcd != null) {
                                Modifier
                                    .fillMaxWidth()
                                    .height(screenHeight)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(Color.Black)
                                    .padding(IpodLcdBezel)
                                    .clip(RoundedCornerShape(3.dp))
                                    .background(lcd.background)
                            } else {
                                Modifier.fillMaxSize()
                            },
                        ),
                ) {
                    content()
                }
                if (showWheel) {
                    Spacer(Modifier.weight(2f))
                    Box(
                        Modifier.fillMaxWidth(),
                        contentAlignment = Alignment.Center,
                    ) {
                        wheel()
                    }
                    Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
internal fun IpodNoiseOverlay(alpha: Float, modifier: Modifier = Modifier) {
    Image(
        painter = painterResource(Res.drawable.ipod_noise),
        contentDescription = null,
        modifier = modifier,
        contentScale = ContentScale.Crop,
        alpha = alpha,
    )
}
