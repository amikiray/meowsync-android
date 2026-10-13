package app.meowsync.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.dp
import app.meowsync.ui.pixel.PixelColors

/**
 * §13.2/§6.9 MiniPlayer 槽位契约（§17.5）：U5 声明签名，U6
 * `feature/player/MiniPlayer.kt` 提供实现，MainActivity 的 Scaffold
 * bottomBar 调本槽。
 *
 * 显隐门控由 U6 MiniPlayer 内置（隐藏路由 = player/queue/lyrics/onboarding/
 * login，`queueState.current == null` 不渲染）——本槽不重复判定：
 * 槽外壳 chrome（顶 `2dp pxBorderHi` 上光 + `4dp` 硬上投影，`pxSurface` 底）
 * 按实测高度挂起——MiniPlayer 早退时槽高为 0，chrome 一笔不画。
 * 顶部分段进度线归 MiniPlayer 自身（W5 域），槽只给外壳。
 */
@Composable
fun MiniPlayerSlot(
    currentRoute: String?,
    onExpand: () -> Unit,
) {
    val borderHi = PixelColors.pxBorderHi
    val shadow = PixelColors.pxShadow
    Box(
        Modifier
            .fillMaxWidth()
            .background(PixelColors.pxSurface)
            .drawWithContent {
                drawContent()
                if (size.height <= 0f) return@drawWithContent
                // 顶边上光
                drawRect(borderHi, size = Size(size.width, 2.dp.toPx()))
                // 4dp 硬上投影（压到上方内容区，零模糊）
                val sh = 4.dp.toPx()
                drawRect(shadow, topLeft = Offset(0f, -sh), size = Size(size.width, sh))
            },
    ) {
        MiniPlayerContent(currentRoute = currentRoute, onExpand = onExpand)
    }
}

/**
 * 槽内播放器实现——`MiniPlayer` 本体已随 feature/player 迁入 commonMain，
 * 双端 actual 转发同一份：`MiniPlayer` 内 `koinViewModel` 依赖的
 * `PlayerViewModel` 等图元已由 iosViewModelModule 注册（iOS DI 全量就位后
 * 无「无图可取」缺口）；Android actual 原样转发 `MiniPlayer`。
 */
@Composable
internal expect fun MiniPlayerContent(currentRoute: String?, onExpand: () -> Unit)
