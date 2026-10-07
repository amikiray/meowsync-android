package app.meowsync.feature.player

import android.widget.Toast
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.meowsync.core.model.Track
import app.meowsync.core.playback.QueueItem
import coil3.compose.AsyncImagePainter
import coil3.compose.SubcomposeAsyncImage
import coil3.compose.SubcomposeAsyncImageContent

/**
 * §13.2 MiniPlayer：封面缩略/标题艺人/播放暂停/下一首/细进度条。
 * 点击 `onExpand` → `player` 路由；长按弹 [TrackMenuSheet]（可选增强，规格允许）。
 *
 * 签名逐字照跨单元契约（§17.5）：U5 `MiniPlayerSlot` 调本函数，
 * MainActivity 组合两者。显隐按 §13.2 内置判定——隐藏路由（全屏播放链路
 * 自身 + 鉴权链路）不渲染，`queueState.current == null` 不渲染。
 */
private val MINI_PLAYER_HIDDEN_ROUTES = setOf("player", "queue", "lyrics", "onboarding", "login")

@Composable
fun MiniPlayer(
    currentRoute: String?,
    onExpand: () -> Unit,
) {
    // §13.2 隐藏路由集；currentRoute 可能带 query（"login?setup=true"）先剥掉
    if (currentRoute?.substringBefore('?') in MINI_PLAYER_HIDDEN_ROUTES) return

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
            if (msg != null) {
                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                vm.clearNotice()
            }
        }
    }

    var menuTrack by remember { mutableStateOf<Track?>(null) }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surfaceContainer,
        tonalElevation = 3.dp,
        shadowElevation = 4.dp,
    ) {
        Column {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .combinedClickable(
                        onClick = onExpand,
                        onLongClick = { menuTrack = item.track },
                    )
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                MiniCover(coverUrl = vm.coverUrl(item.track, MINI_COVER_PX))
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        text = item.track.name,
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = item.track.artistsText,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                IconButton(onClick = { vm.togglePlayPause() }) {
                    Icon(
                        imageVector = if (playback.isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                        contentDescription = if (playback.isPlaying) "暂停" else "播放",
                    )
                }
                IconButton(onClick = { vm.next() }) {
                    Icon(Icons.Filled.SkipNext, contentDescription = "下一首")
                }
            }
            // §13.2 细进度条（无 thumb，2dp）
            LinearProgressIndicator(
                progress = { progressFraction(playback.positionMs, playback.durationMs) },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(2.dp),
                trackColor = MaterialTheme.colorScheme.surfaceVariant,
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

@Composable
private fun MiniCover(coverUrl: String?, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .size(44.dp)
            .clip(RoundedCornerShape(6.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center,
    ) {
        if (coverUrl == null) {
            Icon(
                Icons.Filled.MusicNote,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            SubcomposeAsyncImage(
                model = coverUrl,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
            ) {
                val state by painter.state.collectAsState()
                if (state is AsyncImagePainter.State.Success) {
                    SubcomposeAsyncImageContent()
                } else {
                    Icon(
                        Icons.Filled.MusicNote,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}
