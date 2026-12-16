package io.github.aimkiray.meowsync.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import io.github.aimkiray.meowsync.core.data.LibraryPlaylistBrief
import io.github.aimkiray.meowsync.core.util.coverThumbUrl
import io.github.aimkiray.meowsync.feature.playlist.PLAYLIST_NAME_MAX_CODE_POINTS
import io.github.aimkiray.meowsync.feature.playlist.sliceCodePoints
import io.github.aimkiray.meowsync.ui.pixel.PixelBottomSheet
import io.github.aimkiray.meowsync.ui.pixel.PixelButton
import io.github.aimkiray.meowsync.ui.pixel.PixelButtonSize
import io.github.aimkiray.meowsync.ui.pixel.PixelColors
import io.github.aimkiray.meowsync.ui.pixel.PixelDivider
import io.github.aimkiray.meowsync.ui.pixel.PixelEmptyState
import io.github.aimkiray.meowsync.ui.pixel.PixelIcons
import io.github.aimkiray.meowsync.ui.pixel.PixelListItem
import io.github.aimkiray.meowsync.ui.pixel.PixelText
import io.github.aimkiray.meowsync.ui.pixel.PixelTextField
import io.github.aimkiray.meowsync.ui.pixel.PixelTypography

/**
 * 「添加到歌单」picker sheet（候选规格 B §D）：`PixelBottomSheet` 壳 +
 * 标题 + `LazyColumn` 候选单（`weight(1f, fill=false)` 自适应内容高——
 * LyricPickerSheet 同款）。
 *
 * 数据源 = `PlaylistCacheRepository.addablePlaylists`（synced_playlist
 * 存活集按 lib:index 序；index-only 占位与 `single_song_` 剪枝自动销毁
 * 通道已在上游滤除，`saved_queue_` 合法本地单保留）。
 *
 * 行 = `PixelListItem`：48dp `CoverImage`（`coverThumbUrl` 96px +
 * `LocalServerUrlProvider` /img-proxy 包装——SearchScreen PlaylistResultRow
 * 同件同径）+ 歌单名 marquee + 「N 首」；点行 = 单次选择即关
 * （TrackMenuSheet 行点同惯例）——写路径与成败 notice 归宿主 VM
 * （`SyncRepository.appendTrackToPlaylist` 锁内读改写+脏标回推），
 * sheet 本身不设 busy 闸（本地单事务亚秒收口，规格 §D 交互口径）。
 * 空态 = `PixelEmptyState`「暂无歌单」（新建歌单入口不在本特性范围）。
 */
@OptIn(ExperimentalMaterial3Api::class)   // PixelBottomSheet 默认 sheetState 参数在调用侧展开
@Composable
fun AddToPlaylistSheet(
    playlists: List<LibraryPlaylistBrief>,
    onPick: (LibraryPlaylistBrief) -> Unit,
    onDismiss: () -> Unit,
    onCreateAndAdd: ((String) -> Unit)? = null,
) {
    var newName by remember { mutableStateOf("") }

    fun submitNew() {
        val trimmed = newName.trim()
        if (trimmed.isEmpty() || onCreateAndAdd == null) return
        onCreateAndAdd(trimmed)
        onDismiss()
    }

    PixelBottomSheet(onDismiss = onDismiss) {
        PixelText(
            text = "添加到歌单",
            style = PixelTypography.title,
            color = PixelColors.pxText,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        )
        PixelDivider(thickness = 1.dp)
        if (playlists.isEmpty()) {
            PixelEmptyState(
                icon = PixelIcons.ListBox,
                title = "暂无歌单",
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 120.dp),
            )
        } else {
            LazyColumn(
                Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false),
            ) {
                items(playlists, key = { it.playlistId }) { brief ->
                    PixelListItem(
                        headline = brief.name.ifBlank { "(未命名歌单)" },
                        supporting = "${brief.trackCount} 首",
                        leading = {
                            CoverImage(
                                // base 喂白名单图床 /img-proxy 包装（PlaylistResultRow 同径）
                                url = coverThumbUrl(
                                    brief.coverImgUrl,
                                    96,
                                    LocalServerUrlProvider.current,
                                ),
                                modifier = Modifier.size(48.dp),
                                contentDescription = null,
                            )
                        },
                        onClick = { onPick(brief); onDismiss() },
                    )
                }
                if (onCreateAndAdd == null) {
                    // 壳底尾距：TrackMenuSheet `Spacer(height=12)` 同惯例
                    item { Spacer(Modifier.height(12.dp)) }
                }
            }
        }
        if (onCreateAndAdd != null) {
            PixelDivider(thickness = 1.dp)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                PixelTextField(
                    value = newName,
                    onValueChange = { newName = sliceCodePoints(it, PLAYLIST_NAME_MAX_CODE_POINTS) },
                    placeholder = "输入新歌单名并加入",
                    singleLine = true,
                    dense = true,
                    modifier = Modifier.weight(1f),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { submitNew() }),
                )
                PixelButton(
                    label = "新建并加入",
                    onClick = ::submitNew,
                    size = PixelButtonSize.Small,
                    enabled = newName.isNotBlank(),
                )
            }
            Spacer(Modifier.height(8.dp))
        }
    }
}
