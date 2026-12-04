package io.github.aimkiray.meowsync.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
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
 * 胶囊透明圆端透出壳层底衬（main_bg 壁纸/pxBg+扫描线，浮丸观感即 QQ 语义）。Loading/Error →
 * 原状回落（pxSurface+顶光），无中间态。
 * §8 矩阵格「nav_bg 有而 mini_player_bg 无」：胶囊缺席但 nav_bg 激活时
 * 槽体同样不画 pxSurface 底与顶光——壳层 main_bg 底衬透上来（否则底栏呈
 * 「TabBar 区皮肤图 + MiniPlayer 一条不透明 pxSurface」割裂带）。
 *
 * themepack-visual-v3 §0#8/§4 胶囊几何：画法改 Cover 保纵横比裁剪（弃
 * FillBounds 压扁），区域=槽内缩 horizontal 8dp/vertical 4dp 成浮丸
 * （上下不顶死列底蕾丝带、左右呼吸边）；锚 `CenterEnd`——QQ 胶囊
 * 右圆帽锚定恒正圆。themepack-visual-v4 §0#1：Spacer 在
 * `paintDecorBackground` 前加 `clip(RoundedCornerShape(percent = 50))`——
 * 整条胶囊裁成左右对称药丸（左帽半径=槽高/2=右帽半径），v3 残留的
 * `x=8dp` 左平边垂直断头直角消除。
 * §1 评审增补胶囊几何定稿：槽 Box 链零 padding，胶囊底图改挂内层首子
 * `Spacer(matchParentSize).padding(8,4).paintDecorBackground(CenterEnd)`
 * ——clipToBounds 只圈 Spacer 自身，内容/progress/挂件脱裁（旧法 padding
 * 挂 Box 链 = clipToBounds 裁掉挂件探出，且空内容时残留 8dp 死带）；
 * MiniPlayerContent 早退时 matchParentSize=0 → 槽高回 0、chrome 一笔不画
 * （空槽旧契约恢复）。§0#8/§2 `mini_pendant` 挂件（260×40 条，6190）已迁
 * 入 `MiniPlayer` 内容 Box 最末子节点——随内容早退自动消亡，槽内不再渲染。
 */
@Composable
fun MiniPlayerSlot(
    currentRoute: String?,
    onExpand: () -> Unit,
) {
    val borderHi = PixelColors.pxBorderHi
    val ipod = io.github.aimkiray.meowsync.ui.ipod.isIpodChrome()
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
                    // v3 §1 评审增补：槽 Box 链零 padding——胶囊底图改挂内层
                    // Spacer（见下），本链只留三态分支（胶囊/透出/像素底）
                    capsule != null -> Modifier
                    // nav_bg 激活透出（无槽底图）——槽体透明透出壳层底衬（main_bg 壁纸/pxBg+扫描线）
                    navBgActive -> Modifier
                    else -> Modifier.background(
                        if (io.github.aimkiray.meowsync.ui.ipod.isIpodChrome()) {
                            io.github.aimkiray.meowsync.ui.ipod.LocalIpodColors.current.surface
                        } else {
                            PixelColors.pxSurface
                        },
                    )
                },
            )
            .drawWithContent {
                drawContent()
                // 顶边上光——仅像素壳态；胶囊态皮肤图自带边界不叠双层 chrome；
                // nav_bg 透出态同省（硬光条会把整条皮肤带切成两段）
                if (capsule == null && !navBgActive && size.height > 0f && !ipod) {
                    drawRect(borderHi, size = Size(size.width, 2.dp.toPx()))
                }
            },
    ) {
        // v3 §1 评审增补/§4：胶囊底图挂 Box 首子节点 Spacer——matchParentSize
        // 铺到槽实测尺寸再内缩 horizontal 8dp/vertical 4dp 成浮丸区，
        // paintDecorBackground 的 clipToBounds 只圈 Spacer 自身（内容/进度线
        // 脱裁）；MiniPlayerContent 早退时槽高=0 → Spacer 尺寸=0，chrome
        // 一笔不画（空槽旧契约恢复）。无胶囊不挂空 Spacer。
        // v4 §0#1：paint 前 clip 50% 药丸——资产左平边被裁成对称圆帽，
        // clip 在 draw 链上先于 paintDecorBackground 生效（clipToBounds 同位）
        if (capsule != null) {
            Spacer(
                Modifier
                    .matchParentSize()
                    .padding(horizontal = 8.dp, vertical = 4.dp)
                    .clip(RoundedCornerShape(percent = 50))
                    .paintDecorBackground(
                        capsule.second,
                        anchor = Alignment.CenterEnd,
                        ninePatch = capsule.first.endsWith(".9.png"),
                    ),
            )
        }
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
