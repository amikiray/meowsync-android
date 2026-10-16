package io.github.aimkiray.meowsync.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImagePainter
import io.github.aimkiray.meowsync.ui.pixel.LocalPixelDecor
import io.github.aimkiray.meowsync.ui.pixel.PixelColors
import io.github.aimkiray.meowsync.ui.pixel.paintDecorBackground
import io.github.aimkiray.meowsync.ui.pixel.rememberDecorPainter

/**
 * §13.2/§6.9 MiniPlayer 槽位契约（§17.5）：U5 声明签名，U6
 * `feature/player/MiniPlayer.kt` 提供实现，MainActivity 的 Scaffold
 * bottomBar 调本槽。
 *
 * 显隐门控由 U6 MiniPlayer 内置（隐藏路由 = player/queue/lyrics/onboarding/
 * login，`queueState.current == null` 不渲染）——本槽不重复判定：
 * 槽外壳 chrome（顶 `2dp pxBorderHi` 上光，`pxSurface` 底）
 * 按实测高度挂起——MiniPlayer 早退时槽高为 0，chrome 一笔不画。
 * 顶部分段进度线归 MiniPlayer 自身（W5 域），槽只给外壳。
 *
 * themepack-decor-v2 §5.6：`mini_player_bg` 解码成功时槽体铺胶囊皮肤图、
 * 省 pxSurface 底与 2dp 顶光——胶囊自带圆角边界，再叠像素硬光=双层 chrome；
 * 胶囊透明圆端透出列底 nav_bg/壁纸（浮丸观感即 QQ 语义）。Loading/Error →
 * 原状回落（pxSurface+顶光），无中间态。
 * §8 矩阵格「nav_bg 有而 mini_player_bg 无」：胶囊缺席但列底 nav_bg 激活时
 * 槽体同样不画 pxSurface 底与顶光——列底皮肤图整条透上来（否则底栏呈
 * 「TabBar 区皮肤图 + MiniPlayer 一条不透明 pxSurface」割裂带）。
 */
@Composable
fun MiniPlayerSlot(
    currentRoute: String?,
    onExpand: () -> Unit,
) {
    val borderHi = PixelColors.pxBorderHi
    val decor = LocalPixelDecor.current
    // themepack-decor-v2 §5.6：(path, painter) 对——解码 Success 才激活胶囊
    // 底图；Loading/Error → null → 原状回落（pxSurface+顶光），无中间态
    val capsule = decor.miniPlayerBgPath?.let { path ->
        rememberDecorPainter(path)
            .takeIf {
                it.state.collectAsState().value is AsyncImagePainter.State.Success
            }
            ?.let { path to it }
    }
    // §8 矩阵格「nav_bg 有而 mini_player_bg 无」：自订阅列底同款 nav_bg
    // painter（coil 同模型缓存共享、零额外解码），Success 才算激活；
    // bottomBarEmpty 时 MiniPlayer 早退、槽高为 0（chrome 一笔不画），无需额外门
    val navBgActive = decor.navBgPath?.let { path ->
        rememberDecorPainter(path).state.collectAsState().value is
            AsyncImagePainter.State.Success
    } == true
    Box(
        Modifier
            .fillMaxWidth()
            .then(
                when {
                    capsule != null -> Modifier.paintDecorBackground(
                        capsule.second,
                        ninePatch = capsule.first.endsWith(".9.png"),
                    )
                    // 列底图透出（无槽底图）——槽体透明让列底 nav_bg 整条透上来
                    navBgActive -> Modifier
                    else -> Modifier.background(PixelColors.pxSurface)
                },
            )
            .drawWithContent {
                drawContent()
                // 顶边上光——仅像素壳态；胶囊态皮肤图自带边界不叠双层 chrome；
                // nav_bg 透出态同省（硬光条会把整条皮肤带切成两段）
                if (capsule == null && !navBgActive && size.height > 0f) {
                    drawRect(borderHi, size = Size(size.width, 2.dp.toPx()))
                }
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
