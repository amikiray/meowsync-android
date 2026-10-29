package io.github.aimkiray.meowsync.ui.pixel

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp

/**
 * home 手势条区视觉截顶：iOS `navigationBars.bottom` ~34pt 约为 Android 手势
 * 导航（~16dp）两倍，丸/底栏悬空——视觉死带收敛到 12dp。
 */
private val IOS_NAV_BOTTOM_CAP = 12.dp

/**
 * iOS actual：与 `navigationBarsPadding()` 同语义（走 `windowInsetsPadding` →
 * `InsetsPaddingModifier`），仅垫值来源换成截顶后的 [platformNavBottomInsets]。
 * 上游 consumed-insets 抵扣照常生效——M3 ModalBottomSheet 等已消费底 inset
 * 的容器内依旧量到 0，不双垫。
 */
internal actual fun Modifier.platformNavBottomPadding(): Modifier = composed {
    windowInsetsPadding(platformNavBottomInsets())
}

/**
 * iOS actual：bottom = min(navigationBars.bottom, [IOS_NAV_BOTTOM_CAP])，其余
 * 三边恒 0——iOS 侧 `navigationBars` 本就只载底边（safeArea 底段），截顶即
 * 等价「全量保边后截底」。px 构造（`WindowInsets(Int,Int,Int,Int)` 按原始像素）。
 */
@Composable
internal actual fun platformNavBottomInsets(): WindowInsets {
    val density = LocalDensity.current
    val bottomPx = WindowInsets.navigationBars.getBottom(density)
    val capPx = with(density) { IOS_NAV_BOTTOM_CAP.roundToPx() }
    return WindowInsets(0, 0, 0, minOf(bottomPx, capPx))
}
