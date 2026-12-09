package io.github.aimkiray.meowsync.ui.ipod

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import io.github.aimkiray.meowsync.generated.resources.Res
import io.github.aimkiray.meowsync.generated.resources.ipod_noise
import io.github.aimkiray.meowsync.ui.theme.LocalSystemBarDarkOverride
import org.jetbrains.compose.resources.painterResource

internal val IpodFrameMaxWidth = 450.dp
internal val IpodFrameMaxHeight = 960.dp
internal val IpodScaleRefWidth = 375.dp
internal val IpodScaleRefHeight = 600.dp
internal val IpodLcdHeight = 260.dp
internal val IpodLcdBezel = 4.dp

/** Mobile ScreenContainer margins: `1rem` (=16 CSS px); top safe inset is added by layout. */
internal val IpodLcdMarginH = 16.dp
internal val IpodLcdMarginT = 16.dp

/**
 * ClickWheel sizing:
 * - Scaled tablet/wide viewports (`usableWidth > IpodFrameMaxWidth`) keep the upstream
 *   `220 dp` virtual wheel (already enlarged physically by [ipodShellScale], matching Y700/iPad).
 * - Unscaled phone/narrow viewports (`usableWidth <= IpodFrameMaxWidth`, `scale == 1f`)
 *   size the wheel to ~76% of the LCD column width (matching real iPod Classic's 76.8%
 *   wheel-to-screen ratio), clamped to [IpodWheelMinDiameter]..[IpodWheelPhoneMaxDiameter]
 *   with comfortable vertical clearance below the LCD.
 */
internal val IpodWheelDiameter = 220.dp
internal val IpodWheelMinDiameter = 176.dp
internal val IpodWheelPhoneMaxDiameter = 280.dp
internal const val IpodWheelPhoneWidthRatio = 0.76f
internal val IpodWheelPhoneVerticalClearance = 40.dp

/** Classic center-disc to outer-wheel diameter ratio (90/220 ≈ 0.409). */
internal const val IpodCenterRatio = 90f / 220f
internal val IpodCenterDiameter = 90.dp

internal fun ipodWheelDiameter(
    usableWidth: Dp,
    columnWidth: Dp,
    verticalRoom: Dp,
): Dp {
    if (usableWidth > IpodFrameMaxWidth) {
        return if (IpodWheelDiameter <= columnWidth && IpodWheelDiameter <= verticalRoom) {
            IpodWheelDiameter
        } else {
            0.dp
        }
    }
    if (columnWidth < IpodWheelMinDiameter || verticalRoom < IpodWheelMinDiameter) {
        return 0.dp
    }
    val widthTarget = columnWidth * IpodWheelPhoneWidthRatio
    val heightTarget = (verticalRoom - IpodWheelPhoneVerticalClearance)
        .coerceAtLeast(IpodWheelMinDiameter)
    return minOf(widthTarget, heightTarget, IpodWheelPhoneMaxDiameter)
        .coerceAtLeast(IpodWheelMinDiameter)
}

internal fun ipodCenterDiameter(wheelDiameter: Dp): Dp =
    if (wheelDiameter > 0.dp) wheelDiameter * IpodCenterRatio else 0.dp

internal fun ipodCenterRatio(wheelDiameter: Dp): Float =
    if (wheelDiameter > 0.dp) IpodCenterRatio else 0f

internal fun ipodShellScale(usableWidth: Dp, usableHeight: Dp): Float {
    if (!usableWidth.value.isFinite() || !usableHeight.value.isFinite() ||
        usableWidth <= IpodFrameMaxWidth || usableHeight <= 0.dp
    ) {
        return 1f
    }
    val widthScale = usableWidth / IpodScaleRefWidth
    val heightScale = usableHeight / IpodScaleRefHeight
    val raw = minOf(widthScale, heightScale)
    return if (raw.isFinite()) raw.coerceAtLeast(1f) else 1f
}

/**
 * Whether system status/navigation bar icons should use light-on-dark appearance
 * when the iPod chassis is enabled. A black chassis always wants light icons; a
 * silver chassis also wants light icons whenever the viewport exceeds the capped
 * chassis box and exposes `#000000` black letterbox behind the status bar icons
 * (e.g. landscape tablets).
 */
internal fun ipodSystemBarDark(
    deviceColor: String,
    virtualWidth: Dp,
    virtualHeight: Dp,
): Boolean {
    if (deviceColor == "black") return true
    val maxChassisW = IpodFrameMaxWidth + IpodLcdMarginH * 2
    val maxChassisH = IpodFrameMaxHeight + IpodLcdMarginT
    return virtualWidth > maxChassisW || virtualHeight > maxChassisH
}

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
    val scale: Float = 1f,
) {
    val compact: Boolean get() = !showWheel
}

fun ipodShellLayout(usableWidth: Dp, usableHeight: Dp): IpodShellLayout {
    val width = usableWidth.coerceAtLeast(0.dp)
    val height = usableHeight.coerceAtLeast(0.dp)
    val scale = ipodShellScale(width, height)
    val virtualW = width / scale
    val virtualH = height / scale
    val columnW = minOf(virtualW - IpodLcdMarginH * 2, IpodFrameMaxWidth).coerceAtLeast(0.dp)
    val columnH = minOf(virtualH - IpodLcdMarginT, IpodFrameMaxHeight).coerceAtLeast(0.dp)
    val verticalRoom = (columnH - IpodLcdHeight).coerceAtLeast(0.dp)
    val wheel = ipodWheelDiameter(width, columnW, verticalRoom)
    // Compact is a physical-fit fallback for tiny cover/short screens that cannot fit the wheel.
    val showWheel = wheel > 0.dp
    val lcd = if (showWheel) IpodLcdHeight else minOf(IpodLcdHeight, columnH)
    return IpodShellLayout(
        columnWidth = columnW,
        columnHeight = columnH,
        lcdHeight = lcd.coerceAtLeast(0.dp),
        wheelDiameter = wheel,
        selectDiameter = ipodCenterDiameter(wheel),
        showWheel = showWheel,
        scale = scale,
    )
}

/** Compact ≡ wheel omitted. [width]/[height] are the usable viewport before padding. */
internal fun isIpodCompact(width: Dp, height: Dp): Boolean =
    !ipodShellLayout(width, height).showWheel

@Immutable
internal data class IpodFrameSafeInsets(
    val left: Dp,
    val top: Dp,
    val right: Dp,
    val bottom: Dp,
)

/**
 * Effective safe-area padding inside the centered iPod chassis box.
 * Any outer letterbox margin already clears the corresponding edge inset,
 * preventing wide landscape cutouts from pushing a centered chassis off-center.
 */
internal fun ipodFrameSafeInsets(
    viewportWidth: Dp,
    viewportHeight: Dp,
    frameMaxWidth: Dp = IpodFrameMaxWidth + IpodLcdMarginH * 2,
    frameMaxHeight: Dp = IpodFrameMaxHeight + IpodLcdMarginT,
    leftInset: Dp,
    topInset: Dp,
    rightInset: Dp,
    bottomInset: Dp,
): IpodFrameSafeInsets {
    val safeW = viewportWidth.coerceAtLeast(0.dp)
    val safeH = viewportHeight.coerceAtLeast(0.dp)
    val outerH = ((safeW - minOf(safeW, frameMaxWidth.coerceAtLeast(0.dp))) / 2f)
        .coerceAtLeast(0.dp)
    val outerV = ((safeH - minOf(safeH, frameMaxHeight.coerceAtLeast(0.dp))) / 2f)
        .coerceAtLeast(0.dp)
    return IpodFrameSafeInsets(
        left = (leftInset.coerceAtLeast(0.dp) - outerH).coerceAtLeast(0.dp),
        top = (topInset.coerceAtLeast(0.dp) - outerV).coerceAtLeast(0.dp),
        right = (rightInset.coerceAtLeast(0.dp) - outerH).coerceAtLeast(0.dp),
        bottom = (bottomInset.coerceAtLeast(0.dp) - outerV).coerceAtLeast(0.dp),
    )
}

/**
 * Frame-level LCD-vs-IME geometry adjustment.
 *
 * - Compact mode (`showWheel == false`): the outer frame column applies `.imePadding()` so
 *   the centered LCD lifts above the soft keyboard, and caps the LCD height to the unobstructed
 *   space above the keyboard so scrollable auth/search forms remain reachable.
 * - Full wheel mode (`showWheel == true`): the click wheel stays stationary behind the keyboard;
 *   only actual overlap between the LCD bottom edge and the keyboard top edge trims LCD height
 *   (tall phones have `imeOverlap == 0.dp` and stay untouched).
 */
@Immutable
internal data class IpodLcdImeAdjustment(
    val effectiveLcdHeight: Dp,
    val imeOverlap: Dp,
    val applyColumnImePadding: Boolean,
)

internal fun ipodLcdImeAdjustment(
    viewportHeight: Dp,
    systemBarTop: Dp,
    systemBarBottom: Dp,
    imeBottom: Dp,
    lcdHeight: Dp,
    showWheel: Boolean,
    topMargin: Dp = IpodLcdMarginT,
): IpodLcdImeAdjustment {
    val safeViewport = viewportHeight.coerceAtLeast(0.dp)
    val safeTop = systemBarTop.coerceAtLeast(0.dp)
    val safeBottom = systemBarBottom.coerceAtLeast(0.dp)
    val safeIme = imeBottom.coerceAtLeast(0.dp)
    val safeLcd = lcdHeight.coerceAtLeast(0.dp)
    val safeMargin = topMargin.coerceAtLeast(0.dp)

    val frameHeight = minOf(safeViewport, IpodFrameMaxHeight + safeMargin)
    if (!showWheel) {
        val effectiveBottom = maxOf(safeBottom, safeIme)
        val available = (frameHeight - safeTop - safeMargin - effectiveBottom)
            .coerceAtLeast(0.dp)
        val effectiveLcd = minOf(safeLcd, available)
        val overlap = (safeLcd - effectiveLcd).coerceAtLeast(0.dp)
        return IpodLcdImeAdjustment(
            effectiveLcdHeight = effectiveLcd,
            imeOverlap = overlap,
            applyColumnImePadding = true,
        )
    }
    val frameTop = ((safeViewport - frameHeight) / 2f).coerceAtLeast(0.dp)
    val lcdBottom = frameTop + safeTop + safeMargin + safeLcd
    val imeTop = (safeViewport - safeIme).coerceAtLeast(0.dp)
    val overlap = if (safeIme > 0.dp) {
        (lcdBottom - imeTop).coerceAtLeast(0.dp)
    } else {
        0.dp
    }
    return IpodLcdImeAdjustment(
        effectiveLcdHeight = (safeLcd - overlap).coerceAtLeast(0.dp),
        imeOverlap = overlap,
        applyColumnImePadding = false,
    )
}

/**
 * Presentation-only shell wrapper. One [content] call site in full, compact,
 * and unframed modes so Scaffold/NavHost identity survives Pixel↔iPod and
 * auth↔Home. Disabled = a full-size neutral container (no cap, body paint,
 * padding, bezel, or wheel). Enabled = centered column (inner cap 450×960
 * inside 16dp horizontal / 16dp top LCD margins) that owns body gradient, inset vignette,
 * and bezel. Noise alpha is 0. Compact/roomy only toggles [showWheel] and LCD height.
 * The LCD runs fadeFromBlack once per time the frame is enabled.
 */
@Composable
fun IpodDeviceFrame(
    enabled: Boolean,
    showWheel: Boolean,
    deviceColor: String,
    lcdHeight: Dp = IpodLcdHeight,
    scale: Float = 1f,
    wheel: @Composable () -> Unit,
    content: @Composable () -> Unit,
) {
    val chrome = if (enabled) ipodDeviceChrome(deviceColor) else null
    val lcd = if (enabled) LocalIpodColors.current else null
    val screenHeight = if (enabled) lcdHeight.coerceAtLeast(0.dp) else 0.dp
    var reveal by remember { mutableFloatStateOf(if (enabled) 0f else 1f) }
    LaunchedEffect(enabled) {
        if (!enabled) {
            reveal = 1f
            return@LaunchedEffect
        }
        val fade = Animatable(0f)
        reveal = 0f
        fade.animateTo(1f, tween(500, easing = LinearEasing)) {
            reveal = value
        }
    }
    val baseDensity = LocalDensity.current
    val effectiveDensity = remember(baseDensity, enabled, scale) {
        if (enabled && scale > 1f) {
            Density(density = baseDensity.density * scale, fontScale = baseDensity.fontScale)
        } else {
            baseDensity
        }
    }
    CompositionLocalProvider(LocalDensity provides effectiveDensity) {
        BoxWithConstraints(
            Modifier
                .fillMaxSize()
                .then(if (enabled) Modifier.background(Color.Black) else Modifier),
            contentAlignment = if (enabled) Alignment.Center else Alignment.TopStart,
        ) {
            val systemBarDarkOverride = LocalSystemBarDarkOverride.current
            val barDarkOverrideTarget = if (enabled) {
                ipodSystemBarDark(deviceColor, maxWidth, maxHeight)
            } else {
                null
            }
            DisposableEffect(systemBarDarkOverride, barDarkOverrideTarget) {
                systemBarDarkOverride?.value = barDarkOverrideTarget
                onDispose { systemBarDarkOverride?.value = null }
            }
            val safeBarInsets = if (enabled) {
                WindowInsets.systemBars.union(WindowInsets.displayCutout)
            } else {
                null
            }
            val layoutDir = LocalLayoutDirection.current
            val frameInsets = if (enabled && safeBarInsets != null) {
                val density = LocalDensity.current
                ipodFrameSafeInsets(
                    viewportWidth = maxWidth,
                    viewportHeight = maxHeight,
                    leftInset = with(density) { safeBarInsets.getLeft(this, layoutDir).toDp() },
                    topInset = with(density) { safeBarInsets.getTop(this).toDp() },
                    rightInset = with(density) { safeBarInsets.getRight(this, layoutDir).toDp() },
                    bottomInset = with(density) { safeBarInsets.getBottom(this).toDp() },
                )
            } else {
                null
            }
            val imeAdjustment = if (enabled && frameInsets != null) {
                val density = LocalDensity.current
                val ime = WindowInsets.ime
                val imeBottom = with(density) { ime.getBottom(this).toDp() }
                ipodLcdImeAdjustment(
                    viewportHeight = maxHeight,
                    systemBarTop = frameInsets.top,
                    systemBarBottom = frameInsets.bottom,
                    imeBottom = imeBottom,
                    lcdHeight = screenHeight,
                    showWheel = showWheel,
                )
            } else {
                null
            }
            Box(
                Modifier
                    .then(
                        if (enabled) {
                            Modifier
                                .widthIn(max = IpodFrameMaxWidth + IpodLcdMarginH * 2)
                                .heightIn(max = IpodFrameMaxHeight + IpodLcdMarginT)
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
                                .ipodInsetVignette(
                                    if (deviceColor == "black") {
                                        Color.Black
                                    } else {
                                        Color(0xFF555555)
                                    },
                                )
                        } else {
                            Modifier
                        },
                    ),
            ) {
                if (chrome != null && chrome.noiseAlpha > 0f) {
                    IpodNoiseOverlay(
                        alpha = chrome.noiseAlpha,
                        modifier = Modifier.matchParentSize(),
                    )
                }
                Column(
                    Modifier
                        .fillMaxSize()
                        .then(
                            if (enabled && safeBarInsets != null && frameInsets != null) {
                                // Body paint above stays behind system bars & cutout; insets affect
                                // only content placement, minus any outer letterbox margin already
                                // clearing those edges. The extra 16 dp is upstream's mobile LCD
                                // margin (`calc(1rem + env(safe-area-inset-top))`).
                                val startInset = if (layoutDir == LayoutDirection.Ltr) {
                                    frameInsets.left
                                } else {
                                    frameInsets.right
                                }
                                val endInset = if (layoutDir == LayoutDirection.Ltr) {
                                    frameInsets.right
                                } else {
                                    frameInsets.left
                                }
                                Modifier
                                    .padding(
                                        start = startInset,
                                        top = frameInsets.top,
                                        end = endInset,
                                        bottom = frameInsets.bottom,
                                    )
                                    .consumeWindowInsets(safeBarInsets)
                                    .then(
                                        if (imeAdjustment?.applyColumnImePadding == true) {
                                            Modifier
                                                .imePadding()
                                                .consumeWindowInsets(WindowInsets.ime)
                                        } else {
                                            Modifier
                                        },
                                    )
                                    .padding(
                                        start = IpodLcdMarginH,
                                        top = IpodLcdMarginT,
                                        end = IpodLcdMarginH,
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
                    val overlayHost = remember { IpodLcdOverlayHost() }
                    Box(
                        Modifier.then(
                            if (lcd != null) {
                                val isDarkChassis = deviceColor == "black"
                                val bezelShadow = Color.Black.copy(
                                    alpha = if (isDarkChassis) 0.55f else 0.24f,
                                )
                                val bezelHighlight = Color.White.copy(
                                    alpha = if (isDarkChassis) 0.14f else 0.62f,
                                )
                                Modifier
                                    .fillMaxWidth()
                                    .height(imeAdjustment?.effectiveLcdHeight ?: screenHeight)
                                    .drawWithCache {
                                        if (size.width <= 0f || size.height <= 0f) {
                                            return@drawWithCache onDrawBehind {}
                                        }
                                        val bevelPx = 1.dp.toPx()
                                        val half = bevelPx / 2f
                                        val radius = 8.dp.toPx() + half
                                        val bezelBrush = Brush.verticalGradient(
                                            0.00f to bezelShadow,
                                            0.55f to bezelShadow.copy(alpha = bezelShadow.alpha * 0.65f),
                                            0.88f to bezelHighlight.copy(alpha = bezelHighlight.alpha * 0.45f),
                                            1.00f to bezelHighlight,
                                            startY = -half,
                                            endY = size.height + half,
                                        )
                                        onDrawBehind {
                                            drawRoundRect(
                                                brush = bezelBrush,
                                                topLeft = Offset(-half, -half),
                                                size = Size(size.width + bevelPx, size.height + bevelPx),
                                                cornerRadius = CornerRadius(radius, radius),
                                                style = Stroke(width = bevelPx),
                                            )
                                        }
                                    }
                                    .clip(RoundedCornerShape(8.dp))
                                    .then(
                                        if (reveal < 1f) {
                                            Modifier.drawWithContent {
                                                drawContent()
                                                drawRect(Color.Black.copy(alpha = 1f - reveal))
                                            }
                                        } else {
                                            Modifier
                                        },
                                    )
                                    .background(Color.Black)
                                    .padding(IpodLcdBezel)
                                    .clip(RoundedCornerShape(3.dp))
                                    .background(lcd.background)
                                    .drawWithCache {
                                        val shadowH = 2.5.dp.toPx().coerceIn(0f, size.height)
                                        if (shadowH <= 0f || size.width <= 0f) {
                                            onDrawWithContent { drawContent() }
                                        } else {
                                            val recessBrush = Brush.verticalGradient(
                                                colors = listOf(
                                                    Color.Black.copy(alpha = 0.14f),
                                                    Color.Transparent,
                                                ),
                                                startY = 0f,
                                                endY = shadowH,
                                            )
                                            onDrawWithContent {
                                                drawContent()
                                                drawRect(
                                                    brush = recessBrush,
                                                    size = Size(size.width, shadowH),
                                                )
                                            }
                                        }
                                    }
                                    // LCD sits inside a fixed <= 252 dp top bezel; prevent child
                                    // `.imePadding()` calls from subtracting full-window keyboard
                                    // insets out of this slot and collapsing scrollable forms to 0 dp.
                                    .consumeWindowInsets(WindowInsets.ime)
                            } else {
                                Modifier.fillMaxSize()
                            },
                        ),
                    ) {
                        CompositionLocalProvider(
                            LocalIpodLcdOverlayHost provides (if (enabled) overlayHost else null),
                        ) {
                            content()
                            if (enabled) {
                                overlayHost.entries.forEach { entry ->
                                    key(entry.id) {
                                        Box(Modifier.matchParentSize()) {
                                            entry.contentState.value()
                                        }
                                    }
                                }
                            }
                        }
                    }
                    if (showWheel) {
                        // ClickWheelContainer is `margin: auto`: equal free space above and below.
                        Spacer(Modifier.weight(1f))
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
}

/** tannerv `inset 0 0 2.4em`. CSS blur radius is 2σ. */
internal val IpodInsetVignetteBlur = 38.4.dp

/** Gaussian tail as a multiple of the blur radius. */
internal const val IpodInsetShadowExtent = 1.4f

/**
 * Half-plane gaussian alphas for CSS `box-shadow: inset 0 0 blur`.
 * `t` is distance inward divided by the blur radius. The unblurred edge
 * sits at 50% (not opaque), so the face stays silver instead of a dark frame.
 */
internal val IpodInsetShadowStops: List<Pair<Float, Float>> = listOf(
    0.00f to 0.50f,
    0.12f to 0.405f,
    0.25f to 0.309f,
    0.40f to 0.212f,
    0.60f to 0.115f,
    0.85f to 0.045f,
    1.15f to 0.011f,
    1.40f to 0.003f,
)

internal fun ipodInsetGradientStops(
    color: Color,
    edgeFrac: Float,
): Array<Pair<Float, Color>> {
    val frac = edgeFrac.coerceIn(0.02f, 0.5f)
    val rising = IpodInsetShadowStops.map { (t, alpha) ->
        ((t / IpodInsetShadowExtent) * frac).coerceIn(0f, 1f) to color.copy(alpha = alpha)
    }
    val lastRise = rising.last().first
    val falling = IpodInsetShadowStops.asReversed().map { (t, alpha) ->
        (1f - (t / IpodInsetShadowExtent) * frac).coerceIn(0f, 1f) to color.copy(alpha = alpha)
    }.filter { it.first > lastRise + 0.0001f }
    return (rising + falling).toTypedArray()
}

/**
 * `box-shadow: inset 0 0 2.4em`. Clips each of the 4 edge gradients to its
 * exact 45°-mitered trapezoid so corners never double-stack alpha, plus a
 * delicate top metallic rim highlight. Draw-only behind children; hits pass through.
 */
internal fun Modifier.ipodInsetVignette(color: Color): Modifier =
    this.drawWithCache {
        val w = size.width
        val h = size.height
        if (w <= 0f || h <= 0f) {
            onDrawBehind {}
        } else {
            val isBlackChassis = color == Color.Black
            val alphaScale = if (isBlackChassis) 1f else 0.72f
            val extent = IpodInsetVignetteBlur.toPx() * IpodInsetShadowExtent
            val m = minOf(extent, minOf(w, h) / 2f)

            val inwardStops = IpodInsetShadowStops.map { (t, alpha) ->
                (t / IpodInsetShadowExtent).coerceIn(0f, 1f) to
                    color.copy(alpha = alpha * alphaScale)
            }.toTypedArray()
            val outwardStops = IpodInsetShadowStops.asReversed().map { (t, alpha) ->
                (1f - (t / IpodInsetShadowExtent)).coerceIn(0f, 1f) to
                    color.copy(alpha = alpha * alphaScale)
            }.toTypedArray()

            val topPath = Path().apply {
                moveTo(0f, 0f)
                lineTo(w, 0f)
                lineTo(w - m, m)
                lineTo(m, m)
                close()
            }
            val bottomPath = Path().apply {
                moveTo(0f, h)
                lineTo(w, h)
                lineTo(w - m, h - m)
                lineTo(m, h - m)
                close()
            }
            val leftPath = Path().apply {
                moveTo(0f, 0f)
                lineTo(m, m)
                lineTo(m, h - m)
                lineTo(0f, h)
                close()
            }
            val rightPath = Path().apply {
                moveTo(w, 0f)
                lineTo(w, h)
                lineTo(w - m, h - m)
                lineTo(w - m, m)
                close()
            }

            val topBrush = Brush.verticalGradient(
                colorStops = inwardStops,
                startY = 0f,
                endY = extent,
            )
            val bottomBrush = Brush.verticalGradient(
                colorStops = outwardStops,
                startY = h - extent,
                endY = h,
            )
            val leftBrush = Brush.horizontalGradient(
                colorStops = inwardStops,
                startX = 0f,
                endX = extent,
            )
            val rightBrush = Brush.horizontalGradient(
                colorStops = outwardStops,
                startX = w - extent,
                endX = w,
            )

            val rimAlpha = if (isBlackChassis) 0.08f else 0.22f
            val rimHeight = (h * 0.02f).coerceIn(0f, h)
            val rimBrush = Brush.verticalGradient(
                colors = listOf(Color.White.copy(alpha = rimAlpha), Color.Transparent),
                startY = 0f,
                endY = rimHeight.coerceAtLeast(1f),
            )

            onDrawBehind {
                clipPath(topPath) {
                    drawRect(topBrush, topLeft = Offset.Zero, size = Size(w, m))
                }
                clipPath(bottomPath) {
                    drawRect(bottomBrush, topLeft = Offset(0f, h - m), size = Size(w, m))
                }
                clipPath(leftPath) {
                    drawRect(leftBrush, topLeft = Offset.Zero, size = Size(m, h))
                }
                clipPath(rightPath) {
                    drawRect(rightBrush, topLeft = Offset(w - m, 0f), size = Size(m, h))
                }
                if (rimHeight > 0f) {
                    drawRect(rimBrush, topLeft = Offset.Zero, size = Size(w, rimHeight))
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
