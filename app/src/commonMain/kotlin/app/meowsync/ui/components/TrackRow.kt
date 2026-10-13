package app.meowsync.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import app.meowsync.core.model.Track
import app.meowsync.core.util.SourceKind
import app.meowsync.core.util.sourceKind
import app.meowsync.ui.pixel.PixelColors
import app.meowsync.ui.pixel.PixelCornerShape
import app.meowsync.ui.pixel.PixelIconButton
import app.meowsync.ui.pixel.PixelIcons
import app.meowsync.ui.pixel.PixelListItem
import app.meowsync.ui.pixel.PixelText
import app.meowsync.ui.pixel.PixelTypography
import app.meowsync.ui.pixel.pixelFrame
import app.meowsync.ui.pixel.rememberBlink

/**
 * §13.4/§6.18 曲目行（PixelListItem 换皮）：序号/播放中指示（可选）+
 * 像素封面缩略 + marquee 标题/艺人·专辑 + 来源小牌 + VIP 徽标 + mono 时长
 * + trailing 槽（操作菜单锚点等）。
 *
 * - `isCurrent`（当前曲标识）：左 3dp `pxPrimary` 条 + 主行 `pxPrimary` +
 *   前置 `PixelIcons.Waveform`（顶替序号槽位）；`isPlaying` 门控波形闪烁
 *   ——播放中 530ms 方波，当前曲但暂停时恒暗（对齐 QueueScreen 行规）。
 * - `isVip` 曲目恒挂 VIP 徽标作为状态标识（可播 VIP 也标出）。
 * - 千曲歌单渲染约束：行内不持重型对象、不做 IO；封面走缩略 URL（§8.7）。
 */
@Composable
fun TrackRow(
    track: Track,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    index: Int? = null,
    isCurrent: Boolean = false,
    // 波形闪烁门控：current 行但暂停 → 恒暗，对齐 QueueScreen 行规
    isPlaying: Boolean = true,
    trailing: @Composable RowScope.() -> Unit = {},
) {
    PixelListItem(
        headline = track.name.ifBlank { "(未命名)" },
        modifier = modifier,
        supporting = listOfNotNull(
            track.artistsText,
            track.albumName?.takeIf { it.isNotBlank() },
        ).joinToString(" · "),
        selected = isCurrent,
        marqueeHeadline = true,
        onClick = onClick,
        leading = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                // 28dp 指示槽：播放中闪烁 Waveform（顶替序号），否则序号
                if (isCurrent || index != null) {
                    Box(Modifier.width(28.dp), contentAlignment = Alignment.CenterStart) {
                        if (isCurrent) {
                            val on = rememberBlink()
                            Icon(
                                imageVector = PixelIcons.Waveform,
                                contentDescription = null,
                                tint = PixelColors.pxPrimary.copy(
                                    alpha = if (!isPlaying) 0.25f else if (on) 1f else 0.25f,
                                ),
                                modifier = Modifier.size(14.dp),
                            )
                        } else {
                            PixelText(
                                text = index.toString(),
                                style = PixelTypography.mono,
                                color = PixelColors.pxTextDim,
                                maxLines = 1,
                            )
                        }
                    }
                }
                // 封面不命名朗读：行文本已含曲名/艺人，重复朗读是纯噪音
                TrackCover(
                    track = track,
                    sizePx = 96,
                    modifier = Modifier.size(44.dp),
                    corner = 5.dp,
                    contentDescription = null,
                )
            }
        },
        trailing = {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SourceBadge(track)
                if (track.isVip) SourceTag("VIP", color = PixelColors.pxWarn)
                if (track.durationMs > 0) {
                    PixelText(
                        text = formatDurationMs(track.durationMs),
                        style = PixelTypography.mono,
                        color = PixelColors.pxTextDim,
                        maxLines = 1,
                    )
                }
                trailing()
            }
        },
    )
}

/**
 * §13.4 来源小牌：bv_/yt_/qq_/file_ 曲挂来源标，网易曲不挂（多数派降噪）。
 * 标签约定：行内徽标位紧用短称（YouTube→"YT"）；播放页 feature chip 位宽足用全称
 * （"YouTube"，见 PlayerScreen.FeatureChipsRow）。
 */
@Composable
private fun RowScope.SourceBadge(track: Track) {
    val label = when (track.sourceKind()) {
        SourceKind.BILIBILI -> "B站"
        SourceKind.YOUTUBE -> "YT"
        SourceKind.QQ -> "QQ"
        SourceKind.FILE -> "上传"
        SourceKind.NETEASE -> null
    } ?: return
    SourceTag(label, color = PixelColors.pxTextDim)
}

/**
 * 行内像素小牌：`PixelBadge` 同款 1dp 同色描边 + `color@12%` 底，
 * 字号升 `caption`——徽标文案含 CJK（B站/上传），不走 8sp `chip`（§3.2 下限）。
 */
@Composable
private fun SourceTag(label: String, color: Color) {
    Box(
        Modifier
            .pixelFrame(
                shape = PixelCornerShape(steps = 2, step = 1.dp),
                backgroundColor = color.copy(alpha = 0.12f),
                borderColor = color,
                borderWidth = 1.dp,
            ),
    ) {
        PixelText(
            text = label,
            style = PixelTypography.caption,
            color = color,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
        )
    }
}

/**
 * 曲目行尾三点菜单（播放下一首 / 加入队列 / 下载到本机）。
 * 回调由宿主屏 VM 提供（QueueManager.addNext/addToQueue、TrackDownloadManager.enqueue）。
 * ghost `PixelIconButton` + `DropdownMenu` 行为壳（形状/底色/描边注入像素壳）。
 */
@Composable
fun TrackMenuButton(
    onPlayNext: () -> Unit,
    onAddToQueue: () -> Unit,
    onDownload: () -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        PixelIconButton(
            icon = PixelIcons.MoreVertical,
            onClick = { expanded = true },
            contentDescription = "更多",
            boxed = false,
        )
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            shape = PixelCornerShape(steps = 2, step = 2.dp),
            containerColor = PixelColors.pxSurfaceHi,
            tonalElevation = 0.dp,
            shadowElevation = 0.dp,
            border = BorderStroke(1.dp, PixelColors.pxBorder),
        ) {
            DropdownMenuItem(
                text = { PixelText("下一首播放", style = PixelTypography.body) },
                onClick = { expanded = false; onPlayNext() },
            )
            DropdownMenuItem(
                text = { PixelText("加入队列", style = PixelTypography.body) },
                onClick = { expanded = false; onAddToQueue() },
            )
            DropdownMenuItem(
                text = { PixelText("下载到本机", style = PixelTypography.body) },
                onClick = { expanded = false; onDownload() },
            )
        }
    }
}

/** "m:ss" 时长格式化（负值/越界归一）；common 无 String.format，手工补零同口径 */
internal fun formatDurationMs(ms: Long): String {
    val totalSec = ms.coerceAtLeast(0L) / 1000
    return "${totalSec / 60}:${(totalSec % 60).toString().padStart(2, '0')}"
}
