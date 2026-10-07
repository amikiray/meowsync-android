package app.meowsync.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.meowsync.core.model.Track
import app.meowsync.core.util.SourceKind
import app.meowsync.core.util.sourceKind

/**
 * §13.4 曲目行：序号（可选）+ 封面缩略 + 标题/艺人·专辑 + 来源小牌 + VIP 徽标
 * + 时长 + trailing 槽（操作菜单锚点等）。
 *
 * - `qqLoggedIn`：§4.7 凭据感知——VIP 且不可播的曲目整行降透明度；
 *   `isVip` 曲目恒挂 VIP 徽标（可播 VIP 也标出）。
 * - 千曲歌单渲染约束：行内不持重型对象、不做 IO；封面走缩略 URL（§8.7）。
 */
@Composable
fun TrackRow(
    track: Track,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    index: Int? = null,
    qqLoggedIn: Boolean = false,
    trailing: @Composable RowScope.() -> Unit = {},
) {
    val dimmed = track.isUnplayable(qqLoggedIn)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp)
            .alpha(if (dimmed) 0.45f else 1f),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (index != null) {
            Text(
                text = index.toString(),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.width(28.dp),
            )
        }
        // 封面不命名朗读：行文本已含曲名/艺人，重复朗读是纯噪音
        TrackCover(
            track = track,
            sizePx = 96,
            modifier = Modifier.size(44.dp),
            corner = 5.dp,
            contentDescription = null,
        )
        Spacer(Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = track.name.ifBlank { "(未命名)" },
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = listOfNotNull(
                    track.artistsText,
                    track.albumName?.takeIf { it.isNotBlank() },
                ).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        SourceBadge(track)
        if (track.isVip) SourceTag("VIP", accent = true)
        if (track.durationMs > 0) {
            Text(
                text = formatDurationMs(track.durationMs),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 8.dp),
            )
        }
        trailing()
    }
}

/** §13.4 来源小牌：bv_/yt_/qq_/file_ 曲挂来源标，网易曲不挂（多数派降噪） */
@Composable
private fun RowScope.SourceBadge(track: Track) {
    val label = when (track.sourceKind()) {
        SourceKind.BILIBILI -> "B站"
        SourceKind.YOUTUBE -> "YT"
        SourceKind.QQ -> "QQ"
        SourceKind.FILE -> "本地"
        SourceKind.NETEASE -> null
    } ?: return
    SourceTag(label)
}

@Composable
private fun SourceTag(label: String, accent: Boolean = false) {
    Surface(
        color = if (accent) MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)
        else MaterialTheme.colorScheme.surfaceVariant,
        shape = RoundedCornerShape(4.dp),
        modifier = Modifier.padding(start = 6.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = if (accent) MaterialTheme.colorScheme.primary
            else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp),
        )
    }
}

/**
 * 曲目行尾三点菜单（播放下一首 / 加入队列 / 下载）。
 * 回调由宿主屏 VM 提供（QueueManager.addNext/addToQueue、TrackDownloadManager.enqueue）。
 */
@Composable
fun TrackMenuButton(
    onPlayNext: () -> Unit,
    onAddToQueue: () -> Unit,
    onDownload: () -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    IconButton(onClick = { expanded = true }) {
        Icon(Icons.Filled.MoreVert, contentDescription = "更多", tint = MaterialTheme.colorScheme.onSurfaceVariant)
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(
                text = { Text("下一首播放") },
                onClick = { expanded = false; onPlayNext() },
            )
            DropdownMenuItem(
                text = { Text("加入队列") },
                onClick = { expanded = false; onAddToQueue() },
            )
            DropdownMenuItem(
                text = { Text("下载") },
                onClick = { expanded = false; onDownload() },
            )
        }
    }
}

/** "m:ss" 时长格式化（负值/越界归一） */
internal fun formatDurationMs(ms: Long): String {
    val totalSec = ms.coerceAtLeast(0L) / 1000
    return "%d:%02d".format(totalSec / 60, totalSec % 60)
}
