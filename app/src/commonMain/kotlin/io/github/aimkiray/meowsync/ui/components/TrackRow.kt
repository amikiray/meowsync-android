package io.github.aimkiray.meowsync.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import io.github.aimkiray.meowsync.core.data.DownloadState
import io.github.aimkiray.meowsync.core.model.Track
import io.github.aimkiray.meowsync.core.util.SourceKind
import io.github.aimkiray.meowsync.core.util.sourceKind
import io.github.aimkiray.meowsync.ui.pixel.PixelColors
import io.github.aimkiray.meowsync.ui.pixel.PixelCornerShape
import io.github.aimkiray.meowsync.ui.pixel.PixelIconButton
import io.github.aimkiray.meowsync.ui.pixel.PixelIcons
import io.github.aimkiray.meowsync.ui.pixel.PixelListItem
import io.github.aimkiray.meowsync.ui.ipod.LocalIpodColors
import io.github.aimkiray.meowsync.ui.ipod.isIpodChrome
import io.github.aimkiray.meowsync.ui.pixel.PixelText
import io.github.aimkiray.meowsync.ui.pixel.PixelTypography
import io.github.aimkiray.meowsync.ui.pixel.rememberBlink

/**
 * §13.4/§6.18 曲目行（PixelListItem 换皮）：序号/播放中指示（可选）+
 * 像素封面缩略 + marquee 标题/艺人·专辑 + 来源小牌 + VIP 徽标 + mono 时长
 * + trailing 槽（操作菜单锚点等）。
 *
 * - `isCurrent`（当前曲标识）：左 3dp `pxPrimary` 条 + 主行 `pxPrimary` +
 *   `PixelIcons.Waveform` 指示——序号页（`index != null`）顶替序号槽位，
 *   无序号页叠于封面中心（pxScrim 罩+20dp 波形）；`isPlaying` 门控波形闪烁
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
    val ipod = isIpodChrome()
    val lcd = if (ipod) LocalIpodColors.current else null
    val lcdMeta = when {
        ipod && isCurrent -> lcd!!.selectedForeground
        lcd != null -> lcd.textSecondary
        else -> PixelColors.pxTextDim
    }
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
                // 28dp 指示槽仅序号页挂载（v6 #6）：index==null 页零槽——
                // 封面贴齐 12dp 行缘，消除常设槽 28dp 空白缩进
                if (index != null) {
                    Box(Modifier.width(28.dp), contentAlignment = Alignment.CenterStart) {
                        if (isCurrent && !ipod) {
                            val on = if (isPlaying) rememberBlink() else false
                            Icon(
                                imageVector = PixelIcons.Waveform,
                                contentDescription = null,
                                tint = PixelColors.pxPrimary.copy(
                                    alpha = if (on) 1f else 0.25f,
                                ),
                                modifier = Modifier.size(14.dp),
                            )
                        } else {
                            PixelText(
                                text = index.toString(),
                                style = PixelTypography.mono,
                                color = lcdMeta,
                                maxLines = 1,
                            )
                        }
                    }
                }
                Box {  // 封面容器：index==null 且当前行时叠层承载播放中指示
                    // 封面不命名朗读：行文本已含曲名/艺人，重复朗读是纯噪音
                    TrackCover(
                        track = track,
                        sizePx = 96,
                        modifier = Modifier.size(44.dp),
                        corner = if (ipod) 2.dp else 5.dp,
                        contentDescription = null,
                        steps = if (ipod) 0 else 2,
                    )
                    if (isCurrent && index == null && !ipod) {
                        // 半透 scrim（PixelColors.pxScrim 0x9E000000/62%——既有
                        // 遮罩令牌，主题包可覆写，与 PixelOverlays 遮罩同族）+ 中心
                        // Waveform；切角与 TrackCover 显式同形（steps=2, step=2）
                        Spacer(
                            Modifier
                                .matchParentSize()
                                .clip(PixelCornerShape(steps = 2, step = 2.dp))
                                .background(PixelColors.pxScrim),
                        )
                        val on = if (isPlaying) rememberBlink() else false
                        Icon(
                            imageVector = PixelIcons.Waveform,
                            contentDescription = "正在播放",
                            tint = PixelColors.pxPrimary.copy(
                                alpha = if (on) 1f else 0.25f,
                            ),
                            modifier = Modifier
                                .align(Alignment.Center)
                                .size(20.dp),
                        )
                    }
                }
            }
        },
        trailing = {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SourceBadge(track, selected = ipod && isCurrent)
                if (track.isVip) {
                    if (ipod) {
                        PixelText(
                            text = "VIP",
                            style = PixelTypography.caption,
                            color = if (isCurrent) lcd!!.selectedForeground else lcd!!.textSecondary,
                            maxLines = 1,
                        )
                    } else {
                        PixelTag("VIP", color = PixelColors.pxWarn)
                    }
                }
                if (track.durationMs > 0) {
                    PixelText(
                        text = formatDurationMs(track.durationMs),
                        style = PixelTypography.mono,
                        color = lcdMeta,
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
private fun RowScope.SourceBadge(track: Track, selected: Boolean = false) {
    val label = when (track.sourceKind()) {
        SourceKind.BILIBILI -> "B站"
        SourceKind.YOUTUBE -> "YT"
        SourceKind.QQ -> "QQ"
        SourceKind.FILE -> "上传"
        SourceKind.NETEASE -> null
    } ?: return
    if (isIpodChrome()) {
        val lcd = LocalIpodColors.current
        PixelText(
            text = label,
            style = PixelTypography.caption,
            color = if (selected) lcd.selectedForeground else lcd.textSecondary,
            maxLines = 1,
        )
    } else {
        PixelTag(label, color = PixelColors.pxTextDim)
    }
}

/**
 * 曲目行尾三点菜单——锚点 ghost ⋮ + `TrackMenuSheet`（下一首播放/加入队列/
 * 下载到本机）。行内上下文无队列语义：`isCurrent=false`、`onRemove=null`。
 * 回调由宿主屏 VM 提供（QueueManager.addNext/addToQueue、TrackDownloadManager.enqueue）。
 */
@Composable
fun TrackMenuButton(
    track: Track,
    onPlayNext: () -> Unit,
    onAddToQueue: () -> Unit,
    onDownload: () -> Unit,
    modifier: Modifier = Modifier,
    // 「删除已下载」双闸透传（缺省 null = 旧行为）：downloads 行状态 +
    // 宿主确认态回调——sheet 内点击先调本回调再 dismiss，PixelDialog
    // 由宿主屏渲染
    downloadState: DownloadState? = null,
    onDeleteDownload: (() -> Unit)? = null,
    // 「添加到歌单」picker 入口透传（候选规格 B §E——非 null 行才渲染；
    // 宿主回调置 AddToPlaylistSheet 候选态，sheet 行点击即关惯例同形）
    onAddToPlaylist: (() -> Unit)? = null,
    // 「换源」面板入口透传（android-source-switch D6——非 null 且曲 id 过
    // 服务端收单闸行才渲染；宿主回调置 SourcePickerSheet 开屏态）
    onSwitchSource: (() -> Unit)? = null,
    // lib_ 歌单曲目编辑/移除入口透传（缺省 null = 非歌单编辑态）
    onEditTrack: (() -> Unit)? = null,
    onRemoveFromPlaylist: (() -> Unit)? = null,
) {
    var expanded by remember { mutableStateOf(false) }
    Box(modifier) {
        PixelIconButton(
            icon = PixelIcons.MoreVertical,
            onClick = { expanded = true },
            contentDescription = "更多",
            boxed = false,
        )
    }
    if (expanded) {
        TrackMenuSheet(
            track = track,
            isCurrent = false,
            onPlayNext = onPlayNext,
            onAddToQueue = onAddToQueue,
            onDownload = onDownload,
            onRemove = null,
            onDismiss = { expanded = false },
            onSwitchSource = onSwitchSource,
            downloadState = downloadState,
            onDeleteDownload = onDeleteDownload,
            onAddToPlaylist = onAddToPlaylist,
            onEditTrack = onEditTrack,
            onRemoveFromPlaylist = onRemoveFromPlaylist,
        )
    }
}

/** "m:ss" 时长格式化（负值/越界归一）；common 无 String.format，手工补零同口径 */
internal fun formatDurationMs(ms: Long): String {
    val totalSec = ms.coerceAtLeast(0L) / 1000
    return "${totalSec / 60}:${(totalSec % 60).toString().padStart(2, '0')}"
}
