package app.meowsync

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.ComposeUIViewController
import app.meowsync.ui.pixel.PixelColors
import app.meowsync.ui.pixel.PixelLoader
import app.meowsync.ui.pixel.PixelLoaderStyle
import app.meowsync.ui.pixel.PixelPanel
import app.meowsync.ui.pixel.PixelText
import app.meowsync.ui.pixel.PixelTypography
import app.meowsync.ui.theme.MeowSyncTheme
import platform.UIKit.UIViewController

/**
 * T6e/G1 门：iOS 壳入口，由根仓 `iosApp/` SwiftUI 壳经
 * `MainViewControllerKt.MainViewController()` 托管。
 *
 * G1 退出门只要求「渲染像素主题的空屏」——本屏即品牌/状态页：
 * `PixelTypography.display`（SilkFusion 合并体，拉丁取 Silkscreen 字形）
 * + `body`（Fusion Pixel，CJK 主力）证明合并字体经 CMP composeResources
 * 管线在 iOS 真渲染；`PixelPanel` 切角描边 + Scan loader 证像素组件树可用。
 *
 * 刻意不接 `AppScaffold`/`NavHost`：那需要 iOS 侧 Koin DI 图
 *（Playback/网络/存储 actual 装配），属后续分片范围，不在 G1 门内。
 */
fun MainViewController(): UIViewController =
    ComposeUIViewController { IosShellScreen() }

@Composable
private fun IosShellScreen() {
    // 钉 dark：暗色主调为像素主题基准态，截图取证不受宿主深浅色模式影响。
    MeowSyncTheme(themeMode = "dark") {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(PixelColors.pxBg),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                PixelPanel(elevated = true) {
                    Column(
                        modifier = Modifier.padding(horizontal = 28.dp, vertical = 22.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        PixelText(
                            "MEOWSYNC",
                            style = PixelTypography.display,
                            color = PixelColors.pxPrimary,
                        )
                        Spacer(Modifier.height(10.dp))
                        PixelText(
                            "像素主题 iOS 壳已就位",
                            style = PixelTypography.body,
                            color = PixelColors.pxText,
                        )
                        Spacer(Modifier.height(6.dp))
                        PixelText(
                            "G1 取证屏 · DI/播放壳未装配",
                            style = PixelTypography.caption,
                            color = PixelColors.pxTextDim,
                        )
                    }
                }
                Spacer(Modifier.height(24.dp))
                PixelLoader(style = PixelLoaderStyle.Scan, label = "待机")
            }
        }
    }
}
