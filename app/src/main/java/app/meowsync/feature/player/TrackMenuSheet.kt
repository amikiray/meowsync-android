package app.meowsync.feature.player

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.automirrored.filled.PlaylistPlay
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.meowsync.core.model.Track

/**
 * 曲目操作菜单（§13.2 MiniPlayer 长按 / §13.4 player more / queue 行菜单共用）。
 *
 * @param isCurrent 当前播放曲（「移除」语义仍允许——QueueManager 自动接下一项，§9.4）
 * @param onMoveUp/onMoveDown 队列上下文「上移/下移」——拖拽排序的无障碍替代，
 *   非队列上下文/不可移方向传 null 则不展示
 * @param onRemove null 则不展示移除项（MiniPlayer/player 屏的非队列上下文）
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TrackMenuSheet(
    track: Track,
    isCurrent: Boolean,
    onPlayNext: () -> Unit,
    onAddToQueue: () -> Unit,
    onDownload: () -> Unit,
    onRemove: (() -> Unit)?,
    onDismiss: () -> Unit,
    onMoveUp: (() -> Unit)? = null,
    onMoveDown: (() -> Unit)? = null,
) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.navigationBarsPadding()) {
            // 头部：曲名 + 艺人
            Column(Modifier.padding(horizontal = 20.dp, vertical = 8.dp)) {
                Text(
                    track.name,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    track.artistsText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            MenuAction(
                icon = { Icon(Icons.AutoMirrored.Filled.PlaylistPlay, null) },
                label = "下一首播放",
                onClick = { onPlayNext(); onDismiss() },
            )
            MenuAction(
                icon = { Icon(Icons.AutoMirrored.Filled.PlaylistAdd, null) },
                label = "加入队列",
                onClick = { onAddToQueue(); onDismiss() },
            )
            MenuAction(
                icon = { Icon(Icons.Filled.Download, null) },
                label = "下载",
                onClick = { onDownload(); onDismiss() },
            )
            if (onMoveUp != null) {
                MenuAction(
                    icon = { Icon(Icons.Filled.KeyboardArrowUp, null) },
                    label = "上移",
                    onClick = { onMoveUp(); onDismiss() },
                )
            }
            if (onMoveDown != null) {
                MenuAction(
                    icon = { Icon(Icons.Filled.KeyboardArrowDown, null) },
                    label = "下移",
                    onClick = { onMoveDown(); onDismiss() },
                )
            }
            if (onRemove != null) {
                MenuAction(
                    icon = {
                        Icon(
                            Icons.Filled.Clear,
                            null,
                            tint = MaterialTheme.colorScheme.error,
                        )
                    },
                    label = if (isCurrent) "移除（将播放下一首）" else "从队列移除",
                    tint = MaterialTheme.colorScheme.error,
                    onClick = { onRemove(); onDismiss() },
                )
            }
            Spacer(Modifier.height(12.dp))
        }
    }
}

@Composable
private fun MenuAction(
    icon: @Composable () -> Unit,
    label: String,
    onClick: () -> Unit,
    tint: androidx.compose.ui.graphics.Color = MaterialTheme.colorScheme.onSurface,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        icon()
        Spacer(Modifier.width(16.dp))
        Text(label, style = MaterialTheme.typography.bodyLarge, color = tint)
    }
}
