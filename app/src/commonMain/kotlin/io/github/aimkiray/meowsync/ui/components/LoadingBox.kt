package io.github.aimkiray.meowsync.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.dp
import io.github.aimkiray.meowsync.ui.pixel.PixelColors
import io.github.aimkiray.meowsync.ui.pixel.PixelLoader
import io.github.aimkiray.meowsync.ui.pixel.PixelLoaderStyle
import io.github.aimkiray.meowsync.ui.pixel.PixelText
import io.github.aimkiray.meowsync.ui.pixel.PixelTypography

/**
 * §13.3/§6.20 加载态：居中 `PixelLoader` 分段扫描条（~12 段轨 +
 * ≤4 段移动亮窗；不确定进度语义——长任务不伪造进度；
 * reduced-motion 下静态化由 PixelLoader 自理）。
 *
 * `hint` 可选小字（loader 下方 bodySm/pxTextDim，如长等探针文案）；
 * null 时与原单 loader 布局完全同形。小屏间距同 OnboardingScreen
 * compact 口径（LocalWindowInfo.containerSize <500dp）。
 */
@Composable
fun LoadingBox(
    modifier: Modifier = Modifier,
    hint: String? = null,
) {
    val viewportHeightDp = with(LocalDensity.current) {
        LocalWindowInfo.current.containerSize.height.toDp()
    }
    val compact = viewportHeightDp < 500.dp
    Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            PixelLoader(style = PixelLoaderStyle.Scan)
            if (hint != null) {
                Spacer(Modifier.height(if (compact) 8.dp else 12.dp))
                PixelText(
                    text = hint,
                    style = PixelTypography.bodySm,
                    color = PixelColors.pxTextDim,
                )
            }
        }
    }
}
