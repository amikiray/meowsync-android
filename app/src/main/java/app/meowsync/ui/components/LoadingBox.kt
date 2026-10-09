package app.meowsync.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import app.meowsync.ui.pixel.PixelLoader
import app.meowsync.ui.pixel.PixelLoaderStyle

/**
 * §13.3/§6.20 加载态：居中 `PixelLoader` 4 段扫描条（不确定进度语义——
 * 长任务不伪造进度；reduced-motion 下静态化由 PixelLoader 自理）。
 */
@Composable
fun LoadingBox(modifier: Modifier = Modifier) {
    Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        PixelLoader(style = PixelLoaderStyle.Scan)
    }
}
