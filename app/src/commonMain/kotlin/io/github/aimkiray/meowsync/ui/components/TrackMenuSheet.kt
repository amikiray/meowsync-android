package io.github.aimkiray.meowsync.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.aimkiray.meowsync.core.data.DownloadState
import io.github.aimkiray.meowsync.core.model.Track
import io.github.aimkiray.meowsync.core.util.isUnlockManualTrackId
import io.github.aimkiray.meowsync.ui.ipod.chromeIcon
import io.github.aimkiray.meowsync.ui.pixel.PixelBottomSheet
import io.github.aimkiray.meowsync.ui.pixel.PixelColors
import io.github.aimkiray.meowsync.ui.pixel.chromeColor
import io.github.aimkiray.meowsync.ui.pixel.PixelDivider
import io.github.aimkiray.meowsync.ui.pixel.PixelIcons
import io.github.aimkiray.meowsync.ui.pixel.PixelListItem
import io.github.aimkiray.meowsync.ui.pixel.PixelText
import io.github.aimkiray.meowsync.ui.pixel.PixelTypography

/**
 * 曲目操作菜单（§13.2 MiniPlayer 长按 / §13.4 player more / queue 行菜单 /
 * 行内 ⋮（TrackMenuButton）共用）。
 *
 * @param isCurrent 当前播放曲（「移除」语义仍允许——QueueManager 自动接下一项，§9.4）
 * @param onMoveUp/onMoveDown 队列上下文「上移/下移」——拖拽排序的无障碍替代，
 *   非队列上下文/不可移方向传 null 则不展示
 * @param onRemove null 则不展示移除项（MiniPlayer/player 屏的非队列上下文）
 * @param onSwitchSource 「换源」（手选媒体源绑定面板入口，unlock-manual.js）：
 *   callback 未接 **或** `isUnlockManualTrackId(track.id)` 收单闸不过都不渲染
 *  （[switchSourceMenuVisible] 纯函数下沉，钉测在 SourcePickerSheetTest）——
 *   闸镜像服务端 `UNLOCK_MANUAL_TRACK_RES`：数值 + `qq_`/`bv_`/`yt_` 自有源曲
 *   出项（自有源败亡时 `manualStreamOverride` 顶替，绑定真消费），
 *   `file_`/`srv_`/`mix_`/`ext_`/`>20 位数字` 天然不过（收下=存了永不消费的
 *   僵尸绑定）；位次在「删除已下载」后、move/remove 前
 *  （与 web more 菜单「换源」位次同向）。
 * @param downloadState 本曲 downloads 行状态（任意状态行均可删——进行中的
 *   下载一并取消）；与 [onDeleteDownload] **双闸缺一不可显行**——两者
 *   缺省 null 时行为与旧签名逐字一致。
 * @param onDeleteDownload 「删除已下载」行点击：本函数先被调（宿主据此
 *   置 PixelDialog 确认态），随后 sheet dismiss；位次「下载到本机」后、
 *   「换源」前。
 * @param onAddToPlaylist 「添加到歌单」picker 入口（候选规格 B §E——
 *   非 null 才渲染，行点击先调本回调（宿主置 AddToPlaylistSheet 候选态）
 *   再 dismiss；位次「加入队列」后、「下载到本机」前，与 web more 菜单
 *   「加入歌单」邻近队列动作位同向；`PixelIcons.ListBox`——BulletList
 *   已被「加入队列」占用、Plus 语义偏新建）。缺省 null = 旧行为。
 *
 * §6.13 像素换皮：`PixelBottomSheet` 外壳；头部 = `PixelListItem`
 *（44dp `TrackCover` + 曲名 marquee + 艺人，不可点）+ `PixelDivider`；
 * 动作行 = `MenuActionRow`（leading 20dp `PixelIcons` + `body` 标签），
 * destructive「移除」= `pxError`。上移用 `ChevronDown` 旋转 180°（图标族无上箭头）。
 */
@OptIn(ExperimentalMaterial3Api::class)   // PixelBottomSheet 的默认 sheetState 参数在调用侧展开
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
    onSwitchSource: (() -> Unit)? = null,
    downloadState: DownloadState? = null,
    onDeleteDownload: (() -> Unit)? = null,
    onAddToPlaylist: (() -> Unit)? = null,
    onEditTrack: (() -> Unit)? = null,
    onRemoveFromPlaylist: (() -> Unit)? = null,
) {
    PixelBottomSheet(onDismiss = onDismiss) {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            // 头部：封面 + 曲名 + 艺人（展示行，不可点）
            PixelListItem(
                headline = track.name,
                supporting = track.artistsText,
                minHeight = 56.dp,
                onClick = null,
                leading = {
                    TrackCover(
                        track = track,
                        sizePx = MENU_COVER_PX,
                        modifier = Modifier.size(44.dp),
                        contentDescription = null,
                        steps = 2,
                    )
                },
            )
            PixelDivider(thickness = 1.dp)
            MenuActionRow(
                icon = PixelIcons.Play,
                label = "下一首播放",
                onClick = { onPlayNext(); onDismiss() },
            )
            MenuActionRow(
                icon = PixelIcons.BulletList,
                label = "加入队列",
                onClick = { onAddToQueue(); onDismiss() },
            )
            // 「添加到歌单」行出场闸：宿主接了 picker 回调才渲染——
            // 行点击 = 通知宿主置候选态（AddToPlaylistSheet 屏顶挂载）+ dismiss
            if (onAddToPlaylist != null) {
                MenuActionRow(
                    icon = PixelIcons.ListBox,
                    label = "添加到歌单",
                    onClick = { onAddToPlaylist(); onDismiss() },
                )
            }
            MenuActionRow(
                icon = PixelIcons.Download,
                label = "下载到本机",
                onClick = { onDownload(); onDismiss() },
            )
            // 「删除已下载」行出场闸：downloads 行在场（任意状态）且 callback
            // 已接——双闸缺一不可；行点击 = 通知宿主置确认态 + dismiss
            if (downloadState != null && onDeleteDownload != null) {
                MenuActionRow(
                    icon = PixelIcons.Trash,
                    label = "删除已下载",
                    tint = PixelColors.pxError,
                    onClick = { onDeleteDownload(); onDismiss() },
                )
            }
            // 「换源」行出场闸（纯函数下沉）：callback 未接或 id 不在服务端
            // 收单集都不渲染
            //（图标库无 Broadcast 件——SortHorizontal 取「切换来源」语义最近形）
            if (switchSourceMenuVisible(onSwitchSource, track.id)) {
                MenuActionRow(
                    icon = PixelIcons.SortHorizontal,
                    label = "换源",
                    // 闸内非空已证（helper 无 contract——smart-cast 不透出）走安全调
                    onClick = { onSwitchSource?.invoke(); onDismiss() },
                )
            }
            if (onEditTrack != null) {
                MenuActionRow(
                    icon = PixelIcons.Pencil,
                    label = "编辑歌曲信息",
                    onClick = { onEditTrack(); onDismiss() },
                )
            }
            if (onMoveUp != null) {
                MenuActionRow(
                    icon = PixelIcons.ChevronDown,
                    iconRotation = 180f,
                    label = "上移",
                    onClick = { onMoveUp(); onDismiss() },
                )
            }
            if (onMoveDown != null) {
                MenuActionRow(
                    icon = PixelIcons.ChevronDown,
                    label = "下移",
                    onClick = { onMoveDown(); onDismiss() },
                )
            }
            if (onRemoveFromPlaylist != null) {
                MenuActionRow(
                    icon = PixelIcons.Trash,
                    label = "从歌单移除",
                    tint = PixelColors.pxError,
                    onClick = { onRemoveFromPlaylist(); onDismiss() },
                )
            }
            if (onRemove != null) {
                MenuActionRow(
                    icon = PixelIcons.Close,
                    label = if (isCurrent) "移除（将播放下一首）" else "从队列移除",
                    tint = PixelColors.pxError,
                    onClick = { onRemove(); onDismiss() },
                )
            }
            Spacer(Modifier.height(12.dp))
        }
    }
}

private const val MENU_COVER_PX = 96

/**
 * 「换源」行出场闸（规格 D5 换口落点 + T9/T10 钉测锚——闸本体即两子句
 * 合取）：callback 已接 **且** `isUnlockManualTrackId(trackId)`——服务端
 * `UNLOCK_MANUAL_TRACK_RES` 收单集镜像（数值/`qq_`/`bv_`/`yt_` 出项，
 * `file_`/`srv_` 等拒收）。宿主接线（callback null→非 null）与 id 形态
 * 变更是同一条渲染闸的两半，合一钉测不拆。
 */
internal fun switchSourceMenuVisible(
    onSwitchSource: (() -> Unit)?,
    trackId: String,
): Boolean = onSwitchSource != null && isUnlockManualTrackId(trackId)

/**
 * §6.13 菜单动作行：leading 20dp 像素图标 + `body` 标签，`48dp` 触控高。
 * 合并语义——图标+文字作为一个按钮节点朗读（cd = label）。
 */
@Composable
private fun MenuActionRow(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    tint: Color = PixelColors.pxText,
    iconRotation: Float = 0f,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                role = Role.Button,
                onClick = onClick,
            )
            .semantics(mergeDescendants = true) { contentDescription = label }
            .padding(horizontal = 20.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = chromeIcon(icon),
            contentDescription = null,
            tint = chromeColor(tint),
            modifier = Modifier
                .size(20.dp)
                .graphicsLayer { rotationZ = iconRotation },
        )
        Spacer(Modifier.width(16.dp))
        PixelText(
            text = label,
            style = PixelTypography.body,
            color = tint,
            maxLines = 1,
        )
    }
}
