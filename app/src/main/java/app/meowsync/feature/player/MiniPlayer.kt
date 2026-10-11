package app.meowsync.feature.player

import android.widget.Toast
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.meowsync.core.model.Track
import app.meowsync.core.playback.QueueItem
import app.meowsync.ui.components.TrackCover
import app.meowsync.ui.nav.routeBase
import app.meowsync.ui.pixel.PixelColors
import app.meowsync.ui.pixel.PixelIconButton
import app.meowsync.ui.pixel.PixelIcons
import app.meowsync.ui.pixel.PixelMarquee
import app.meowsync.ui.pixel.PixelProgressBar
import app.meowsync.ui.pixel.PixelText
import app.meowsync.ui.pixel.PixelTypography

/**
 * §13.2 MiniPlayer：封面缩略/标题艺人/播放暂停/下一首/细进度条。
 * 点击 `onExpand` → `player` 路由；长按弹 [TrackMenuSheet]（可选增强，规格允许）。
 *
 * 签名逐字照跨单元契约（§17.5）：U5 `MiniPlayerSlot` 调本函数，
 * MainActivity 组合两者。显隐按 §13.2 内置判定——隐藏路由（全屏播放链路
 * 自身 + 鉴权链路）不渲染，`queueState.current == null` 不渲染。
 *
 * §6.9 像素换皮（Finamp `now_playing_bar.dart` 对应）：
 * - 顶部 `3dp` 分段进度线（`PixelProgressBar`，quantized 整段跳变）——
 *   外壳（`pxSurface` 底 + 顶边上光 + 硬上投影）归 W1 `MiniPlayerSlot`，本件只出内容；
 * - 40dp `TrackCover`（steps=2 切角 + 1dp 描边）+ marquee 曲名 + caption 艺人；
 * - play/next = ghost `PixelIconButton`（透明按压变 `pxPrimary`）。
 */

/**
 * §13.2 隐藏路由集。`internal`：AppScaffold 复用本集判定 bottomBar 是否空壳
 *（命中即底槽 Column 透底、不画 pxSurface 白条，见 AppScaffold.bottomBar）。
 */
internal val MINI_PLAYER_HIDDEN_ROUTES = setOf("player", "queue", "lyrics", "onboarding", "login")

@Composable
fun MiniPlayer(
    currentRoute: String?,
    onExpand: () -> Unit,
) {
    // §13.2 隐藏路由集；routeBase() 统一剥 query/path（与 AppScaffold 显隐判定同口径）
    if (routeBase(currentRoute) in MINI_PLAYER_HIDDEN_ROUTES) return

    val vm: PlayerViewModel = hiltViewModel()
    val queue by vm.queueState.collectAsStateWithLifecycle()
    val item = queue.current ?: return          // §13.2 无当前曲不渲染
    MiniPlayerBody(item = item, onExpand = onExpand, vm = vm)
}

/**
 * §17.5 备选接线形态：`MiniPlayerSlot` 已判出 `current` 时可直接传 item
 *（等价于上者——内部同样走 PlayerViewModel 单例流）。
 */
@Composable
fun MiniPlayer(
    item: QueueItem,
    onExpand: () -> Unit,
) = MiniPlayerBody(item = item, onExpand = onExpand, vm = hiltViewModel())

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MiniPlayerBody(
    item: QueueItem,
    onExpand: () -> Unit,
    vm: PlayerViewModel,
) {
    val playback by vm.playback.collectAsStateWithLifecycle()
    val context = LocalContext.current

    // MiniPlayer 无 snackbar 宿主——notice 用 Toast 兜底（队列满等边缘提示）
    LaunchedEffect(vm) {
        vm.notice.collect { msg ->
            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
        }
    }

    var menuTrack by remember { mutableStateOf<Track?>(null) }

    // §6.9：顶部 3dp 分段进度线 + 56dp 内容行；底/上光/投影归 MiniPlayerSlot
    Column(Modifier.fillMaxWidth()) {
        PixelProgressBar(
            progress = { progressFraction(playback.positionMs, playback.durationMs) },
            height = 3.dp,
            modifier = Modifier.fillMaxWidth(),
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(56.dp)
                .combinedClickable(
                    onClick = onExpand,
                    onLongClick = { menuTrack = item.track },
                )
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TrackCover(
                track = item.track,
                sizePx = MINI_COVER_PX,
                modifier = Modifier.size(40.dp),
                contentDescription = null,   // 行内标题/艺人紧随其后，封面仅装饰
                steps = 2,
            )
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                PixelMarquee(
                    text = item.track.name,
                    style = PixelTypography.body,
                )
                PixelText(
                    text = item.track.artistsText,
                    style = PixelTypography.caption,
                    color = PixelColors.pxTextDim,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            PixelIconButton(
                icon = if (playback.isPlaying) PixelIcons.Pause else PixelIcons.Play,
                onClick = { vm.togglePlayPause() },
                contentDescription = if (playback.isPlaying) "暂停" else "播放",
                boxed = false,
            )
            PixelIconButton(
                icon = PixelIcons.SkipNext,
                onClick = { vm.next() },
                contentDescription = "下一首",
                boxed = false,
            )
        }
    }

    menuTrack?.let { track ->
        TrackMenuSheet(
            track = track,
            isCurrent = track.id == item.track.id,
            onPlayNext = { vm.addNext(track) },
            onAddToQueue = { vm.addToQueue(track) },
            onDownload = { vm.download(track) },
            onRemove = null,
            onDismiss = { menuTrack = null },
        )
    }
}

private const val MINI_COVER_PX = 96
