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
import app.meowsync.core.playback.IosPlaybackHost
import app.meowsync.core.playback.IosQueuePlayer
import app.meowsync.core.playback.PlaybackController
import app.meowsync.di.startIosKoin
import app.meowsync.ui.pixel.PixelColors
import app.meowsync.ui.pixel.PixelLoader
import app.meowsync.ui.pixel.PixelLoaderStyle
import app.meowsync.ui.pixel.PixelPanel
import app.meowsync.ui.pixel.PixelText
import app.meowsync.ui.pixel.PixelTypography
import app.meowsync.ui.theme.MeowSyncTheme
import platform.Foundation.NSLog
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
 * W2a 起本函数兼作 iOS 播放链启动点：`startIosKoin` 建播放域 DI 图 +
 * 显式 `attachPlayer`（等价 Android `PlaybackController.init →
 * MediaController` 连接拉起 service 的语义——AVAudioSession/锁屏命令/
 * 快照恢复提前激活，miniplayer「上次队列」态可用）。选型=显式 attach
 * 而非 `playQueue` 懒拉起：锁屏控件/会话在首次播放前就位，与 android
 * 「controller 接入即拉起 service」同强度；attach 非幂等重入会重放
 * 队列打断在播，故 `host.player == null` 守卫（SwiftUI 可多次回调
 * makeUIViewController）。仍刻意不接 `AppScaffold`/`NavHost`——
 * ViewModel/全量 app DI 图属 Phase 3。
 */
fun MainViewController(): UIViewController {
    runCatching {
        val koin = startIosKoin()
        val host = koin.get<IosPlaybackHost>()
        if (host.player == null) host.attachPlayer(koin.get<IosQueuePlayer>())
        // 暖机：init 起 prefetch + 500ms playback 轮询（内部 ensureAttached 幂等兜底）
        koin.get<PlaybackController>()
    }.onFailure { NSLog("%@", "iOS 播放域接线失败：${it.message ?: it.toString()}") }
    return ComposeUIViewController { IosShellScreen() }
}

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
