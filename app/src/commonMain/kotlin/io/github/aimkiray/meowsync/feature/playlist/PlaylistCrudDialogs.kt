package io.github.aimkiray.meowsync.feature.playlist

import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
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
import io.github.aimkiray.meowsync.core.model.Track
import io.github.aimkiray.meowsync.core.util.coverThumbUrl
import io.github.aimkiray.meowsync.ui.components.CoverImage
import io.github.aimkiray.meowsync.ui.components.LocalServerUrlProvider
import io.github.aimkiray.meowsync.ui.components.PixelTag
import io.github.aimkiray.meowsync.ui.components.TrackCover
import io.github.aimkiray.meowsync.ui.components.formatDurationMs
import io.github.aimkiray.meowsync.ui.pixel.PixelBottomSheet
import io.github.aimkiray.meowsync.ui.pixel.PixelButton
import io.github.aimkiray.meowsync.ui.pixel.PixelButtonSize
import io.github.aimkiray.meowsync.ui.pixel.PixelButtonVariant
import io.github.aimkiray.meowsync.ui.pixel.PixelColors
import io.github.aimkiray.meowsync.ui.pixel.PixelDialog
import io.github.aimkiray.meowsync.ui.pixel.PixelDivider
import io.github.aimkiray.meowsync.ui.pixel.PixelEmptyState
import io.github.aimkiray.meowsync.ui.pixel.PixelIcons
import io.github.aimkiray.meowsync.ui.pixel.PixelListItem
import io.github.aimkiray.meowsync.ui.pixel.PixelText
import io.github.aimkiray.meowsync.ui.pixel.PixelTextField
import io.github.aimkiray.meowsync.ui.pixel.PixelTypography

/** 新建空白本地歌单对话框 */
@Composable
fun CreatePlaylistDialog(
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var name by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }

    fun submit() {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) {
            error = "请输入歌单名称"
            return
        }
        onConfirm(trimmed)
    }

    PixelDialog(
        title = "新建歌单",
        icon = PixelIcons.Plus,
        onDismiss = onDismiss,
        confirmLabel = "创建",
        onConfirm = ::submit,
        dismissLabel = "取消",
    ) {
        PixelTextField(
            value = name,
            onValueChange = {
                name = sliceCodePoints(it, PLAYLIST_NAME_MAX_CODE_POINTS)
                error = null
            },
            label = "歌单名称",
            placeholder = "例如：深夜单曲循环",
            isError = error != null,
            supporting = error ?: "最多 $PLAYLIST_NAME_MAX_CODE_POINTS 字，重名会自动编号",
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { submit() }),
        )
    }
}

/** 编辑已同步歌单对话框（歌单名称 + 封面模式 KEEP/CLEAR/URL + 曲目封面快选） */
@Composable
fun EditPlaylistDialog(
    initialName: String,
    initialCoverUrl: String?,
    isBlankLocal: Boolean,
    hasCustomCover: Boolean,
    originName: String?,
    coverCandidates: List<PlaylistCoverCandidate>,
    onDismiss: () -> Unit,
    onConfirm: (PlaylistEditInput) -> Unit,
) {
    var name by remember { mutableStateOf(initialName) }
    var coverMode by remember { mutableStateOf(PlaylistCoverMode.KEEP) }
    var coverUrl by remember { mutableStateOf(initialCoverUrl.orEmpty()) }
    var error by remember { mutableStateOf<String?>(null) }

    val serverUrl = LocalServerUrlProvider.current
    val previewRawUrl = when (coverMode) {
        PlaylistCoverMode.KEEP -> initialCoverUrl
        PlaylistCoverMode.CLEAR -> null
        PlaylistCoverMode.URL -> acceptCoverUrl(coverUrl)
    }

    fun submit() {
        if (name.trim().isEmpty()) {
            error = "请输入歌单名称"
            return
        }
        if (coverMode == PlaylistCoverMode.URL && acceptCoverUrl(coverUrl) == null) {
            error = "请输入受支持图床的 http(s) 封面链接，或点选下方曲目封面"
            return
        }
        onConfirm(
            PlaylistEditInput(
                name = name,
                coverMode = coverMode,
                coverUrl = if (coverMode == PlaylistCoverMode.URL) coverUrl.trim() else "",
            ),
        )
    }

    PixelDialog(
        title = "编辑歌单",
        icon = PixelIcons.Pencil,
        onDismiss = onDismiss,
        confirmLabel = "保存",
        onConfirm = ::submit,
        dismissLabel = "取消",
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 420.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            PixelTextField(
                value = name,
                onValueChange = {
                    name = it
                    error = null
                },
                label = "歌单名称",
                placeholder = "输入歌单名称",
                isError = error != null && name.trim().isEmpty(),
                supporting = if (name.trim() != initialName.trim()) {
                    "最多 $PLAYLIST_NAME_MAX_CODE_POINTS 字"
                } else {
                    null
                },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { submit() }),
            )
            if (!originName.isNullOrBlank() && name.trim() != originName.trim()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    PixelText(
                        text = "原名：$originName",
                        style = PixelTypography.caption,
                        color = PixelColors.pxTextDim,
                        maxLines = 1,
                        modifier = Modifier.weight(1f),
                    )
                    PixelButton(
                        label = "恢复原名",
                        onClick = {
                            name = originName
                            error = null
                        },
                        size = PixelButtonSize.Small,
                        variant = PixelButtonVariant.Ghost,
                    )
                }
            }

            PixelDivider(thickness = 1.dp)

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                CoverImage(
                    url = coverThumbUrl(previewRawUrl, 160, serverUrl),
                    modifier = Modifier.size(64.dp),
                    contentDescription = "封面预览",
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    PixelText(
                        text = "歌单封面",
                        style = PixelTypography.caption,
                        color = PixelColors.pxTextDim,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        PixelButton(
                            label = "保持",
                            onClick = {
                                coverMode = PlaylistCoverMode.KEEP
                                error = null
                            },
                            size = PixelButtonSize.Small,
                            variant = PixelButtonVariant.Outline,
                            active = coverMode == PlaylistCoverMode.KEEP,
                        )
                        PixelButton(
                            label = "链接",
                            onClick = {
                                coverMode = PlaylistCoverMode.URL
                                error = null
                            },
                            size = PixelButtonSize.Small,
                            variant = PixelButtonVariant.Outline,
                            active = coverMode == PlaylistCoverMode.URL,
                        )
                        if (hasCustomCover || !isBlankLocal) {
                            PixelButton(
                                label = if (isBlankLocal) "自动" else "恢复",
                                onClick = {
                                    coverMode = PlaylistCoverMode.CLEAR
                                    error = null
                                },
                                size = PixelButtonSize.Small,
                                variant = PixelButtonVariant.Outline,
                                active = coverMode == PlaylistCoverMode.CLEAR,
                            )
                        }
                    }
                }
            }

            if (coverMode == PlaylistCoverMode.CLEAR) {
                PixelText(
                    text = if (isBlankLocal) {
                        "将清除自定义封面，自动跟随第一首歌的封面"
                    } else {
                        "将恢复歌单原始默认封面"
                    },
                    style = PixelTypography.caption,
                    color = PixelColors.pxTextDim,
                )
            }

            if (coverMode == PlaylistCoverMode.URL) {
                PixelTextField(
                    value = coverUrl,
                    onValueChange = {
                        coverUrl = it
                        error = null
                    },
                    label = "封面图片 URL",
                    placeholder = "粘贴网易云/QQ/B站/YouTube 封面链接",
                    isError = error != null && acceptCoverUrl(coverUrl) == null,
                    singleLine = true,
                    dense = true,
                )
            }

            if (coverCandidates.isNotEmpty()) {
                PixelText(
                    text = "从歌单曲目挑选封面",
                    style = PixelTypography.caption,
                    color = PixelColors.pxTextDim,
                )
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(coverCandidates, key = { it.url }) { candidate ->
                        val selected = coverMode == PlaylistCoverMode.URL &&
                            acceptCoverUrl(coverUrl) == candidate.url
                        Box(
                            modifier = Modifier
                                .size(48.dp)
                                .border(
                                    width = 2.dp,
                                    color = if (selected) PixelColors.pxPrimary else PixelColors.pxBorder,
                                )
                                .clickable {
                                    coverMode = PlaylistCoverMode.URL
                                    coverUrl = candidate.url
                                    error = null
                                }
                                .padding(2.dp),
                        ) {
                            CoverImage(
                                url = coverThumbUrl(candidate.url, 96, serverUrl),
                                modifier = Modifier.size(44.dp),
                                contentDescription = candidate.label,
                            )
                        }
                    }
                }
            }

            error?.let {
                PixelText(
                    text = it,
                    style = PixelTypography.caption,
                    color = PixelColors.pxError,
                )
            }
        }
    }
}

/** 编辑歌单内单首歌曲元数据（歌名 / 歌手 / 专辑 / 时长，对齐 Web SongFormDialog） */
@Composable
fun EditTrackDialog(
    track: Track,
    onDismiss: () -> Unit,
    onConfirm: (TrackMetaPatch) -> Unit,
) {
    var name by remember(track.id) { mutableStateOf(track.name) }
    var artist by remember(track.id) { mutableStateOf(track.artistsText) }
    var album by remember(track.id) { mutableStateOf(track.albumName.orEmpty()) }
    var durationText by remember(track.id) {
        mutableStateOf(if (track.durationMs > 0L) formatDurationMs(track.durationMs) else "")
    }
    var error by remember { mutableStateOf<String?>(null) }

    fun submit() {
        val trimmedName = name.trim()
        if (trimmedName.isEmpty()) {
            error = "请输入歌曲名称"
            return
        }
        val parsedMs = parseDurationMsInput(durationText)
        if (parsedMs == null) {
            error = "时长格式无效，请输入如 3:45 或纯秒数"
            return
        }
        onConfirm(
            TrackMetaPatch(
                name = trimmedName,
                artist = artist.trim(),
                album = album.trim(),
                durationMs = parsedMs,
            ),
        )
    }

    PixelDialog(
        title = "编辑歌曲信息",
        icon = PixelIcons.Pencil,
        onDismiss = onDismiss,
        confirmLabel = "保存",
        onConfirm = ::submit,
        dismissLabel = "取消",
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 380.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            PixelTextField(
                value = name,
                onValueChange = {
                    name = it
                    error = null
                },
                label = "歌名 *",
                placeholder = "歌曲名称",
                isError = error != null && name.trim().isEmpty(),
                singleLine = true,
                dense = true,
            )
            PixelTextField(
                value = artist,
                onValueChange = {
                    artist = it
                    error = null
                },
                label = "歌手",
                placeholder = "留空则显示未知",
                singleLine = true,
                dense = true,
            )
            PixelTextField(
                value = album,
                onValueChange = {
                    album = it
                    error = null
                },
                label = "专辑",
                placeholder = "可选",
                singleLine = true,
                dense = true,
            )
            PixelTextField(
                value = durationText,
                onValueChange = {
                    durationText = it
                    error = null
                },
                label = "时长（分:秒 或 秒数）",
                placeholder = "例如 3:45（留空为自动）",
                isError = error != null && parseDurationMsInput(durationText) == null,
                singleLine = true,
                dense = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { submit() }),
            )
            error?.let {
                PixelText(
                    text = it,
                    style = PixelTypography.caption,
                    color = PixelColors.pxError,
                )
            }
        }
    }
}

/** 点歌台弹层：搜索网易云歌曲或粘贴歌曲 ID，连续添加到当前 lib_ 歌单 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SongPickerSheet(
    playlistTitle: String,
    existingTrackIds: Set<String>,
    state: SongPickerUiState,
    onQueryChange: (String) -> Unit,
    onSearch: () -> Unit,
    onAdd: (Track) -> Unit,
    onDismiss: () -> Unit,
) {
    PixelBottomSheet(onDismiss = onDismiss) {
        PixelText(
            text = "添加歌曲到《$playlistTitle》",
            style = PixelTypography.title,
            color = PixelColors.pxText,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PixelTextField(
                value = state.query,
                onValueChange = onQueryChange,
                placeholder = "搜歌名/歌手，或粘贴网易云歌曲 ID",
                singleLine = true,
                dense = true,
                modifier = Modifier.weight(1f),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { onSearch() }),
            )
            PixelButton(
                label = if (state.searching) "搜索中" else "搜索",
                onClick = onSearch,
                size = PixelButtonSize.Small,
                enabled = !state.searching && state.query.isNotBlank(),
            )
        }
        PixelDivider(thickness = 1.dp)
        when {
            state.searching -> {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 180.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    PixelText(
                        text = "正在搜索...",
                        style = PixelTypography.body,
                        color = PixelColors.pxTextDim,
                    )
                }
            }
            state.error != null -> {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    PixelText(
                        text = state.error,
                        style = PixelTypography.body,
                        color = PixelColors.pxError,
                    )
                    PixelButton(
                        label = "重试",
                        onClick = onSearch,
                        size = PixelButtonSize.Small,
                        variant = PixelButtonVariant.Outline,
                    )
                }
            }
            state.results.isEmpty() -> {
                PixelEmptyState(
                    icon = PixelIcons.Search,
                    title = if (state.searched) "未找到匹配的歌曲" else "输入关键词或网易云歌曲 ID",
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 180.dp),
                )
            }
            else -> {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 380.dp),
                ) {
                    itemsIndexed(state.results, key = { i, t -> "$i:${t.id}" }) { _, track ->
                        val added = track.id in existingTrackIds
                        PixelListItem(
                            headline = track.name.ifBlank { "(未命名)" },
                            supporting = listOfNotNull(
                                track.artistsText,
                                track.albumName?.takeIf { it.isNotBlank() },
                            ).joinToString(" · "),
                            leading = {
                                TrackCover(
                                    track = track,
                                    sizePx = 96,
                                    modifier = Modifier.size(40.dp),
                                    contentDescription = null,
                                    steps = 2,
                                )
                            },
                            trailing = {
                                if (added) {
                                    PixelTag("已加入", color = PixelColors.pxPrimary)
                                } else {
                                    PixelButton(
                                        label = "添加",
                                        onClick = { onAdd(track) },
                                        size = PixelButtonSize.Small,
                                        variant = PixelButtonVariant.Outline,
                                    )
                                }
                            },
                            onClick = if (added) null else ({ onAdd(track) }),
                        )
                    }
                    item { Spacer(Modifier.height(12.dp)) }
                }
            }
        }
    }
}
