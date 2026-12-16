package io.github.aimkiray.meowsync.ui.ipod

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.zIndex

/** Home pages partition into independent LCD layers; they never share one animated width. */
enum class IpodHomeLayerKind {
    Split,
    CoverFlow,
    Full,
}

fun ipodHomeLayerKind(page: IpodHomePage): IpodHomeLayerKind =
    when (page) {
        IpodHomePage.Main, IpodHomePage.Music -> IpodHomeLayerKind.Split
        IpodHomePage.CoverFlow -> IpodHomeLayerKind.CoverFlow
        IpodHomePage.Playlists, IpodHomePage.Archives -> IpodHomeLayerKind.Full
    }

/** The menu stack underneath Cover Flow/full-screen pages is logically Music. */
fun ipodHomeSplitPage(page: IpodHomePage): IpodHomePage =
    if (page == IpodHomePage.Main) IpodHomePage.Main else IpodHomePage.Music

internal const val IPOD_VIEW_LAYER_ANIMATION_MS = 350
internal const val IPOD_SPLIT_HIDE_DELAY_MS = 50
internal const val IPOD_VIEW_CHILD_ANIMATION_MS = 300
internal const val IPOD_COVER_FLOW_LAYER_FADE_MS = 300

/** Kept as the split-layer timing name; width itself is no longer animated. */
internal const val IPOD_SPLIT_ANIMATION_MS = IPOD_VIEW_LAYER_ANIMATION_MS

/** CSS default `ease`: cubic-bezier(0.25, 0.1, 0.25, 1), not linear. */
internal val IpodCssEase = CubicBezierEasing(0.25f, 0.1f, 0.25f, 1f)

internal const val IPOD_COVER_FLOW_LAYER_Z_INDEX = 0f
internal const val IPOD_SPLIT_LAYER_Z_INDEX = 2f
internal const val IPOD_FULL_SCREEN_LAYER_Z_INDEX = 3f

fun ipodSplitLeftWidthFraction(): Float = 0.5f

fun ipodSplitPreviewWidthFraction(): Float = ipodSplitLeftWidthFraction()

fun ipodHiddenSplitTranslationX(ownWidthPx: Float, progress: Float): Float =
    0f - ownWidthPx * progress

fun ipodHiddenPreviewTranslationX(ownWidthPx: Float, progress: Float): Float =
    ownWidthPx * progress

fun ipodFullScreenWidthFraction(): Float = 1f

fun ipodFullScreenTranslationX(ownWidthPx: Float, hiddenProgress: Float): Float =
    ownWidthPx * hiddenProgress

fun ipodPreviewAlpha(hiddenProgress: Float): Float = 1f - hiddenProgress

fun ipodSplitShadowVisible(menuHiddenProgress: Float): Boolean = menuHiddenProgress < 1f

internal data class IpodSplitMenuGeometry(
    val widthFraction: Float,
    val translationX: Float,
    val shadowVisible: Boolean,
)

internal fun ipodSplitMenuGeometry(ownWidthPx: Float, hiddenProgress: Float): IpodSplitMenuGeometry =
    IpodSplitMenuGeometry(
        widthFraction = ipodSplitLeftWidthFraction(),
        translationX = ipodHiddenSplitTranslationX(ownWidthPx, hiddenProgress),
        shadowVisible = ipodSplitShadowVisible(hiddenProgress),
    )

internal data class IpodSplitPreviewGeometry(
    val widthFraction: Float,
    val translationX: Float,
    val alpha: Float,
)

internal fun ipodSplitPreviewGeometry(ownWidthPx: Float, hiddenProgress: Float): IpodSplitPreviewGeometry =
    IpodSplitPreviewGeometry(
        widthFraction = ipodSplitPreviewWidthFraction(),
        translationX = ipodHiddenPreviewTranslationX(ownWidthPx, hiddenProgress),
        alpha = ipodPreviewAlpha(hiddenProgress),
    )

internal data class IpodFullScreenGeometry(
    val widthFraction: Float,
    val translationX: Float,
)

internal fun ipodFullScreenLayerGeometry(ownWidthPx: Float, hiddenProgress: Float): IpodFullScreenGeometry =
    IpodFullScreenGeometry(
        widthFraction = ipodFullScreenWidthFraction(),
        translationX = ipodFullScreenTranslationX(ownWidthPx, hiddenProgress),
    )

fun ipodLayerTargetHiddenProgress(hidden: Boolean): Float = if (hidden) 1f else 0f

fun ipodLayerInitialHiddenProgress(hidden: Boolean): Float = ipodLayerTargetHiddenProgress(hidden)

internal data class IpodLayerTiming(
    val durationMs: Int,
    val delayMs: Int,
)

internal fun ipodSplitMenuTiming(menuHidden: Boolean): IpodLayerTiming = IpodLayerTiming(
    durationMs = IPOD_VIEW_LAYER_ANIMATION_MS,
    delayMs = if (menuHidden) IPOD_SPLIT_HIDE_DELAY_MS else 0,
)

/** Split menus own input only while their layer and child transition are the visible target. */
fun ipodSplitMenuInputEnabled(page: IpodHomePage, transitionVisible: Boolean): Boolean =
    ipodHomeLayerKind(page) == IpodHomeLayerKind.Split && transitionVisible

fun ipodCoverFlowInputEnabled(page: IpodHomePage): Boolean =
    ipodHomeLayerKind(page) == IpodHomeLayerKind.CoverFlow

fun ipodFullScreenInputEnabled(activePage: IpodHomePage?, renderedPage: IpodHomePage): Boolean =
    activePage == renderedPage && ipodHomeLayerKind(renderedPage) == IpodHomeLayerKind.Full

/** Null target means exit: retain the last page only until the slide-out completes. */
fun ipodFullScreenRenderedPage(
    activePage: IpodHomePage?,
    lastRenderedPage: IpodHomePage?,
): IpodHomePage? = activePage ?: lastRenderedPage

/** Outward half of the classic `box-shadow: 0 0 24px black` (half-plane Gaussian edge alpha 0.50). */
internal val IpodSplitPreviewShadowStops: Array<Pair<Float, Color>> = arrayOf(
    0f to Color.Black.copy(alpha = 0.50f),
    0.25f to Color.Black.copy(alpha = 0.28f),
    0.55f to Color.Black.copy(alpha = 0.10f),
    1f to Color.Transparent,
)

/** Full strength until 75% hidden, then fades smoothly to 0 over 0.75..1.0 to avoid a 1-frame pop-off. */
internal fun ipodSplitShadowAlpha(menuHiddenProgress: Float): Float =
    ((1f - menuHiddenProgress) / 0.25f).coerceIn(0f, 1f)

/**
 * Fixed-half split layer. Width is layout constant; only translation/alpha animate,
 * so rows and text never squash during layer transitions.
 */
@Composable
fun IpodSplitScreenLayer(
    menuHidden: Boolean,
    previewHidden: Boolean,
    left: @Composable () -> Unit,
    preview: @Composable () -> Unit,
    modifier: Modifier = Modifier,
) {
    val lcd = LocalIpodColors.current
    val menuHiddenProgress = remember {
        Animatable(ipodLayerInitialHiddenProgress(menuHidden))
    }
    val previewHiddenProgress = remember {
        Animatable(ipodLayerInitialHiddenProgress(previewHidden))
    }
    LaunchedEffect(menuHidden) {
        val timing = ipodSplitMenuTiming(menuHidden)
        menuHiddenProgress.animateTo(
            targetValue = ipodLayerTargetHiddenProgress(menuHidden),
            animationSpec = tween(
                durationMillis = timing.durationMs,
                delayMillis = timing.delayMs,
                easing = IpodCssEase,
            ),
        )
    }
    LaunchedEffect(previewHidden) {
        previewHiddenProgress.animateTo(
            targetValue = ipodLayerTargetHiddenProgress(previewHidden),
            animationSpec = tween(IPOD_VIEW_LAYER_ANIMATION_MS, easing = IpodCssEase),
        )
    }

    Box(
        modifier
            .fillMaxSize()
            .zIndex(IPOD_SPLIT_LAYER_Z_INDEX),
    ) {
        Box(
            Modifier
                .align(Alignment.CenterEnd)
                .fillMaxHeight()
                .fillMaxWidth(ipodSplitPreviewWidthFraction())
                .zIndex(0f)
                .graphicsLayer {
                    val geometry = ipodSplitPreviewGeometry(size.width, previewHiddenProgress.value)
                    translationX = geometry.translationX
                    alpha = geometry.alpha
                }
                .background(lcd.background),
        ) {
            preview()
        }
        Box(
            Modifier
                .align(Alignment.CenterStart)
                .fillMaxHeight()
                .fillMaxWidth(ipodSplitLeftWidthFraction())
                .zIndex(1f)
                .graphicsLayer {
                    val geometry = ipodSplitMenuGeometry(size.width, menuHiddenProgress.value)
                    translationX = geometry.translationX
                    clip = false
                }
                .background(lcd.background)
                .drawWithCache {
                    val shadowWidth = IpodSplitPreviewShadowWidth.toPx()
                    val shadowBrush = Brush.horizontalGradient(
                        colorStops = IpodSplitPreviewShadowStops,
                        startX = size.width,
                        endX = size.width + shadowWidth,
                    )
                    val shadowTopLeft = Offset(size.width, 0f)
                    val shadowSize = Size(shadowWidth, size.height)
                    onDrawWithContent {
                        drawContent()
                        val shadowAlpha = ipodSplitShadowAlpha(menuHiddenProgress.value)
                        if (shadowAlpha > 0f) {
                            drawRect(
                                brush = shadowBrush,
                                topLeft = shadowTopLeft,
                                size = shadowSize,
                                alpha = shadowAlpha,
                            )
                        }
                    }
                },
        ) {
            left()
        }
    }
}

/**
 * Independent full-width layer. The outgoing page remains composed while it
 * slides to +100%, but callers gate input with [ipodFullScreenInputEnabled].
 */
@Composable
fun IpodFullScreenLayer(
    page: IpodHomePage?,
    modifier: Modifier = Modifier,
    content: @Composable (IpodHomePage) -> Unit,
) {
    val lcd = LocalIpodColors.current
    var lastRenderedPage by remember { mutableStateOf<IpodHomePage?>(null) }
    val renderedPage = ipodFullScreenRenderedPage(page, lastRenderedPage)
    val hiddenProgress = remember {
        Animatable(ipodLayerInitialHiddenProgress(page == null))
    }

    SideEffect {
        if (page != null) lastRenderedPage = page
    }
    LaunchedEffect(page) {
        hiddenProgress.animateTo(
            targetValue = ipodLayerTargetHiddenProgress(page == null),
            animationSpec = tween(IPOD_VIEW_LAYER_ANIMATION_MS, easing = IpodCssEase),
        )
        if (page == null) lastRenderedPage = null
    }

    Box(
        modifier
            .fillMaxSize()
            .zIndex(IPOD_FULL_SCREEN_LAYER_Z_INDEX),
    ) {
        val current = renderedPage
        if (current != null) {
            Box(
                Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        val geometry = ipodFullScreenLayerGeometry(size.width, hiddenProgress.value)
                        translationX = geometry.translationX
                    }
                    .background(lcd.background),
            ) {
                content(current)
            }
        }
    }
}

/** Bottom independent Cover Flow layer; the manager fade is separate from card fade timing. */
@Composable
fun IpodCoverFlowLayer(
    visible: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    var retainForExit by remember { mutableStateOf(visible) }
    val renderContent = visible || retainForExit
    val alpha = remember { Animatable(if (visible) 1f else 0f) }

    SideEffect {
        if (visible) retainForExit = true
    }
    LaunchedEffect(visible) {
        alpha.animateTo(
            targetValue = if (visible) 1f else 0f,
            animationSpec = tween(IPOD_COVER_FLOW_LAYER_FADE_MS, easing = IpodCssEase),
        )
        if (!visible) retainForExit = false
    }

    Box(
        modifier
            .fillMaxSize()
            .zIndex(IPOD_COVER_FLOW_LAYER_Z_INDEX),
    ) {
        if (renderContent) {
            Box(
                Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        this.alpha = alpha.value
                    },
            ) {
                content()
            }
        }
    }
}
