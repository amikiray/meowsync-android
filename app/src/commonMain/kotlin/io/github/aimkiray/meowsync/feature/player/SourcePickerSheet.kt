package io.github.aimkiray.meowsync.feature.player

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SheetValue
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.aimkiray.meowsync.core.model.UnlockCandidate
import io.github.aimkiray.meowsync.core.model.UnlockManualHit
import io.github.aimkiray.meowsync.core.util.isNeteaseManualUnlockableId
import io.github.aimkiray.meowsync.core.util.isUnlockManualTrackId
import io.github.aimkiray.meowsync.ui.components.CoverImage
import io.github.aimkiray.meowsync.ui.components.PixelTag
import io.github.aimkiray.meowsync.ui.ipod.isIpodChrome
import io.github.aimkiray.meowsync.ui.pixel.PixelBottomSheet
import io.github.aimkiray.meowsync.ui.pixel.PixelButton
import io.github.aimkiray.meowsync.ui.pixel.PixelButtonSize
import io.github.aimkiray.meowsync.ui.pixel.PixelButtonVariant
import io.github.aimkiray.meowsync.ui.pixel.PixelColors
import io.github.aimkiray.meowsync.ui.pixel.PixelDivider
import io.github.aimkiray.meowsync.ui.pixel.PixelEmptyState
import io.github.aimkiray.meowsync.ui.pixel.PixelIcons
import io.github.aimkiray.meowsync.ui.pixel.PixelLoader
import io.github.aimkiray.meowsync.ui.pixel.PixelLoaderStyle
import io.github.aimkiray.meowsync.ui.pixel.PixelText
import io.github.aimkiray.meowsync.ui.pixel.PixelTextField
import io.github.aimkiray.meowsync.ui.pixel.PixelTypography
import kotlin.math.abs
import kotlin.math.roundToInt

// ── 手选媒体源面板（unlock-manual.js UI 层——镜像 LyricPickerSheet 骨架 +
//    SourcePicker.vue 内容面：「级联是系统判官，错配时用户是终审」）──

/**
 * 候选池 `PixelBottomSheet`：标题行 + 绑定态区 + 检索行 + 部源失败横幅 +
 * 候选列/空态/失败态 + 直绑行 + 内联错槽。
 * - `Loading`：居中 Spin 菊花（固定高 200dp 防跳动）；
 * - `Ready`：`busy`（写在途）全表禁点+半透，`refreshing`（改词重检）检索行
 *   菊花+列降透不切 Loading；关窗闸挂**过渡源** `confirmValueChange`
 *  （busy 期 `Hidden` 过渡否决——规格 §6.2 的 `onDismiss` 回调闸在 m3
 *   「先 `hide()` 落 `Hidden` 再回调」契约下拦不住视觉关闭，R-E RE-01）
 *   + `onDismiss` 语义层闸双保险（绑定提交在飞关了也没有结果落点——
 *   web `requestClose` 同律）；
 * - `coverUrl`：候选封面解析口——宿主传 `vm.candidateCoverUrl`（白名单
 *   图床 /img-proxy 包装口径与曲封一致）。
 */
@OptIn(ExperimentalMaterial3Api::class)   // 自注 sheetState（confirmValueChange 关窗闸）+ PixelBottomSheet m3 壳
@Composable
internal fun SourcePickerSheet(
    state: SourcePickerViewModel.SourcePickerState,
    coverUrl: (String?) -> String?,
    onQueryChange: (String) -> Unit,
    onSearch: () -> Unit,
    onRestoreDefault: () -> Unit,
    onPick: (UnlockCandidate) -> Unit,
    onBindDirect: (String) -> Unit,
    onUnbind: () -> Unit,
    onRetry: () -> Unit,
    onDismiss: () -> Unit,
) {
    // 关窗闸双保险（R-E RE-01——规格 §6.2「onDismiss 挂 !busy」按字面实现
    // 会被 m3 契约幽灵化：scrim 点/返回键/拖拽三条通道先 `hide()` 动画落
    // `Hidden`、完成后才回调 `onDismissRequest`——回调层闸被吞时 sheet 已
    // 视觉关闭而 Ready 保活，MediaDead/RateLimited/Failed 支 busy=false 后
    // 无任何路径 re-expand=软锁）：
    // ① 过渡源闸——busy 期 `Hidden` 过渡本身被 `confirmValueChange` 否决，
    //    三条通道在源头全灭；非 `Hidden` 过渡恒放行（busy 解除后的正常关窗
    //    与 `Closed` 宿主卸载路径均不涉 `Hidden` 否决——卸载不走过渡）。
    // ② `onDismiss` 语义层闸保留（规格 §6.2 字面 + 双保险）。
    // `confirmValueChange` 闭包在 remember 时冻结——经 `rememberUpdatedState`
    // 读最新 busy（QueueScreen 行禁滑同例）；Loading 态 `ready==null` →
    // busy=false，与旧闸同口径放行。
    val ready = state as? SourcePickerViewModel.SourcePickerState.Ready
    val latestBusy by rememberUpdatedState(ready?.busy == true)
    val sheetState = rememberModalBottomSheetState(
        skipPartiallyExpanded = true,
        confirmValueChange = { v -> v != SheetValue.Hidden || !latestBusy },
    )
    val dismissible = ready?.busy != true
    PixelBottomSheet(
        onDismiss = { if (dismissible) onDismiss() },
        sheetState = sheetState,
    ) {
        PixelText(
            text = "更换媒体源",
            style = PixelTypography.title,
            color = PixelColors.pxText,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        )
        ready?.let {
            PixelText(
                text = "${it.trackName} — ${it.trackArtistsText}",
                style = PixelTypography.caption,
                color = PixelColors.pxTextDim,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 6.dp),
            )
        }
        PixelDivider(thickness = 1.dp)
        when (state) {
            is SourcePickerViewModel.SourcePickerState.Loading -> Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(200.dp),
                contentAlignment = Alignment.Center,
            ) {
                PixelLoader(
                    label = "检索媒体源",
                    style = PixelLoaderStyle.Spin,
                    loadingLabel = "检索媒体源中",
                )
            }

            is SourcePickerViewModel.SourcePickerState.Ready -> {
                SourcePickerReadyBody(
                    state = state,
                    coverUrl = coverUrl,
                    onQueryChange = onQueryChange,
                    onSearch = onSearch,
                    onRestoreDefault = onRestoreDefault,
                    onPick = onPick,
                    onBindDirect = onBindDirect,
                    onUnbind = onUnbind,
                    onRetry = onRetry,
                )
            }

            else -> Unit    // Closed 由宿主不挂载本件，到不了此分支
        }
    }
}

/** Ready 落地态分区体——拆出仅为 `when` 分支可读性（逻辑全在 state 参数面）；
 *  `ColumnScope` 挂名是候选列 `weight(1f)` 的接收域来源（PixelBottomSheet
 *  内容槽即 ColumnScope，直调隐式传收）。 */
@Composable
private fun ColumnScope.SourcePickerReadyBody(
    state: SourcePickerViewModel.SourcePickerState.Ready,
    coverUrl: (String?) -> String?,
    onQueryChange: (String) -> Unit,
    onSearch: () -> Unit,
    onRestoreDefault: () -> Unit,
    onPick: (UnlockCandidate) -> Unit,
    onBindDirect: (String) -> Unit,
    onUnbind: () -> Unit,
    onRetry: () -> Unit,
) {
    val isExtTrack = isUnlockManualTrackId(state.trackId) && !isNeteaseManualUnlockableId(state.trackId)
    val unboundHint = if (isExtTrack) {
        "未绑定手选媒体源，当前为默认音源"
    } else {
        "未绑定手选媒体源，当前为自动匹配结果"
    }
    if (isIpodChrome()) {
        // iPod LCD height (~227 dp at 90% of <= 252 dp) cannot fit fixed siblings
        // above/below a weighted LazyColumn without collapsing candidates to 0 dp
        // and clipping the direct-bind form. Render the entire ready body in one
        // unified LazyColumn so every section scrolls cleanly inside the LCD.
        var directText by remember { mutableStateOf("") }
        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f, fill = false),
        ) {
            item(key = "bound_status") {
                state.bound?.let { hit ->
                    BoundSourceRow(hit = hit, isExtTrack = isExtTrack, busy = state.busy, onUnbind = onUnbind)
                } ?: PixelText(
                    text = unboundHint,
                    style = PixelTypography.caption,
                    color = PixelColors.pxTextDim,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                )
                PixelDivider(thickness = 1.dp)
            }
            item(key = "search_row") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    PixelTextField(
                        value = state.query,
                        onValueChange = onQueryChange,
                        modifier = Modifier.weight(1f),
                        placeholder = "检索词",
                        dense = true,
                        enabled = !state.busy,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { onSearch() }),
                    )
                    if (state.refreshing) {
                        PixelLoader(
                            style = PixelLoaderStyle.Spin,
                            loadingLabel = "检索中",
                        )
                    } else {
                        Spacer(Modifier.width(8.dp))
                    }
                    PixelButton(
                        label = "检索",
                        onClick = onSearch,
                        size = PixelButtonSize.Small,
                        enabled = !state.busy && !state.refreshing,
                    )
                }
            }
            if (state.query != state.defaultKeyword) {
                item(key = "restore_default") {
                    PixelButton(
                        label = "恢复默认",
                        onClick = onRestoreDefault,
                        size = PixelButtonSize.Small,
                        variant = PixelButtonVariant.Ghost,
                        enabled = !state.busy,
                        modifier = Modifier.padding(horizontal = 16.dp),
                    )
                }
            }
            if (state.errors.isNotEmpty()) {
                item(key = "partial_errors") {
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                        PixelText(
                            text = "部分源检索失败：" +
                                state.errors.mapNotNull { it.source }.joinToString("、"),
                            style = PixelTypography.caption,
                            color = PixelColors.pxWarn,
                        )
                        state.errors.forEach { e ->
                            PixelText(
                                text = "${e.source ?: "未知"}：${e.msg ?: ""}",
                                style = PixelTypography.caption,
                                color = PixelColors.pxWarn,
                            )
                        }
                    }
                }
            }
            when {
                state.loadFailed != null -> item(key = "load_failed") {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        PixelEmptyState(
                            icon = PixelIcons.SquareAlert,
                            title = state.loadFailed,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 120.dp),
                        )
                        PixelButton(
                            label = "重试",
                            onClick = onRetry,
                            size = PixelButtonSize.Small,
                            variant = PixelButtonVariant.Outline,
                            enabled = !state.busy,
                        )
                    }
                }
                state.candidates.isEmpty() -> item(key = "empty_candidates") {
                    PixelEmptyState(
                        icon = PixelIcons.Waveform,
                        title = "\"${state.keyword}\"没有候选媒体源",
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 160.dp),
                    )
                }
                else -> items(
                    state.candidates,
                    key = { it.source to it.mediaId },
                ) { candidate ->
                    Box(Modifier.alpha(if (state.refreshing) 0.6f else 1f)) {
                        UnlockCandidateRow(
                            candidate = candidate,
                            trackDurationMs = state.trackDurationMs,
                            bound = state.bound,
                            coverUrl = coverUrl(candidate.cover),
                            busy = state.busy,
                            onClick = { onPick(candidate) },
                        )
                    }
                }
            }
            item(key = "direct_divider") {
                PixelDivider(thickness = 1.dp)
            }
            item(key = "direct_bind") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    PixelTextField(
                        value = directText,
                        onValueChange = { directText = it },
                        modifier = Modifier.weight(1f),
                        placeholder = "粘贴 BV 号 / bilibili / YouTube 链接 / 视频 ID",
                        dense = true,
                        enabled = !state.busy,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(
                            onDone = { if (directText.isNotBlank()) onBindDirect(directText) },
                        ),
                    )
                    Spacer(Modifier.width(8.dp))
                    PixelButton(
                        label = "直绑",
                        onClick = { onBindDirect(directText) },
                        size = PixelButtonSize.Small,
                        variant = PixelButtonVariant.Outline,
                        enabled = !state.busy && directText.isNotBlank(),
                    )
                }
            }
            item(key = "direct_hint") {
                PixelText(
                    text = "支持 BV 号、bilibili.com 视频链接、youtube.com/youtu.be 链接、" +
                        "11 位 YouTube 视频 ID；av 号与 b23.tv 短链经服务端解析",
                    style = PixelTypography.caption,
                    color = PixelColors.pxTextDim,
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
            }
            state.pickError?.let { err ->
                item(key = "pick_error") {
                    PixelText(
                        text = err,
                        style = PixelTypography.caption,
                        color = PixelColors.pxError,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                    )
                }
            }
            item(key = "bottom_spacer") {
                Spacer(Modifier.height(8.dp))
            }
        }
        return
    }

    // 绑定态区：有绑挂解绑钮（数值曲恢复自动匹配 / 外源曲解除手动绑定）；无绑灰注说明本列语义
    state.bound?.let { hit ->
        BoundSourceRow(hit = hit, isExtTrack = isExtTrack, busy = state.busy, onUnbind = onUnbind)
    } ?: PixelText(
        text = unboundHint,
        style = PixelTypography.caption,
        color = PixelColors.pxTextDim,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
    )
    PixelDivider(thickness = 1.dp)

    // 检索行：词框 + 检索钮（busy/refreshing 双闸）+「恢复默认」次钮 +
    // 行尾 refreshing 小菊花（列保显降透——不切 Loading）
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PixelTextField(
            value = state.query,
            onValueChange = onQueryChange,
            modifier = Modifier.weight(1f),
            placeholder = "检索词",
            dense = true,
            enabled = !state.busy,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { onSearch() }),
        )
        if (state.refreshing) {
            // 规格 §6.2 字面件 PixelLoader(Spin, small)——Spin 即行内小菊花
            // 款；裸 Icon 版视觉等价但丢 PixelLoader 自带
            // stateDescription/progressBarRangeInfo a11y 面（R-E RE-03）
            PixelLoader(
                style = PixelLoaderStyle.Spin,
                loadingLabel = "检索中",
            )
        } else {
            Spacer(Modifier.width(8.dp))
        }
        PixelButton(
            label = "检索",
            onClick = onSearch,
            size = PixelButtonSize.Small,
            enabled = !state.busy && !state.refreshing,
        )
    }
    if (state.query != state.defaultKeyword) {
        PixelButton(
            label = "恢复默认",
            onClick = onRestoreDefault,
            size = PixelButtonSize.Small,
            variant = PixelButtonVariant.Ghost,
            enabled = !state.busy,
            modifier = Modifier.padding(horizontal = 16.dp),
        )
    }

    // 单源故障部行横幅：源名列 + 逐条 `source：msg`（pxWarn；移动端无
    // title 属性——详情直接铺行内）
    if (state.errors.isNotEmpty()) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
            PixelText(
                text = "部分源检索失败：" +
                    state.errors.mapNotNull { it.source }.joinToString("、"),
                style = PixelTypography.caption,
                color = PixelColors.pxWarn,
            )
            state.errors.forEach { e ->
                PixelText(
                    text = "${e.source ?: "未知"}：${e.msg ?: ""}",
                    style = PixelTypography.caption,
                    color = PixelColors.pxWarn,
                )
            }
        }
    }

    // 候选列 / 空态 / 失败态三选一
    when {
        state.loadFailed != null -> Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            PixelEmptyState(
                icon = PixelIcons.SquareAlert,
                title = state.loadFailed,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 120.dp),
            )
            PixelButton(
                label = "重试",
                onClick = onRetry,
                size = PixelButtonSize.Small,
                variant = PixelButtonVariant.Outline,
                enabled = !state.busy,
            )
        }
        state.candidates.isEmpty() -> PixelEmptyState(
            icon = PixelIcons.Waveform,
            // 空态文案锚「上次实际提交口径」（web emptyText=lastFeed.keyword 同口径）
            title = "\"${state.keyword}\"没有候选媒体源",
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 160.dp),
        )
        else -> LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f, fill = false)
                // refreshing 期列保显降透——不重排不闪 Loading
                .alpha(if (state.refreshing) 0.6f else 1f),
        ) {
            items(
                state.candidates,
                // Pair 键——`:` 拼接对「source 含冒号」的非单射残口一并封死；
                // 唯一性前提由 sortUnlockCandidates 前置 distinctBy 保证
                key = { it.source to it.mediaId },
            ) { candidate ->
                UnlockCandidateRow(
                    candidate = candidate,
                    trackDurationMs = state.trackDurationMs,
                    bound = state.bound,
                    coverUrl = coverUrl(candidate.cover),
                    busy = state.busy,
                    onClick = { onPick(candidate) },
                )
            }
        }
    }
    PixelDivider(thickness = 1.dp)

    // 直绑行：本地解析（mediaLinkParse）先行——命中则零出站直 POST
    // {source, mediaId}；本地不识的 B 站形态（av/b23.tv/包裹文本）交
    // 服务端 /unlock/resolve-media 远端归一（U1 D7 二级流程）。
    // 输入文本是 UI 局部态（不落 VM state——重启即弃的瞬态料）
    var directText by remember { mutableStateOf("") }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PixelTextField(
            value = directText,
            onValueChange = { directText = it },
            modifier = Modifier.weight(1f),
            placeholder = "粘贴 BV 号 / bilibili / YouTube 链接 / 视频 ID",
            dense = true,
            enabled = !state.busy,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(
                onDone = { if (directText.isNotBlank()) onBindDirect(directText) },
            ),
        )
        Spacer(Modifier.width(8.dp))
        PixelButton(
            label = "直绑",
            onClick = { onBindDirect(directText) },
            size = PixelButtonSize.Small,
            variant = PixelButtonVariant.Outline,
            enabled = !state.busy && directText.isNotBlank(),
        )
    }
    PixelText(
        text = "支持 BV 号、bilibili.com 视频链接、youtube.com/youtu.be 链接、" +
            "11 位 YouTube 视频 ID；av 号与 b23.tv 短链经服务端解析",
        style = PixelTypography.caption,
        color = PixelColors.pxTextDim,
        modifier = Modifier.padding(horizontal = 16.dp),
    )

    // 内联错槽（直绑/候选共用——web pickError 同位）：404 媒体失效/
    // 直绑不识/未知源类型，留窗重挑
    state.pickError?.let { err ->
        PixelText(
            text = err,
            style = PixelTypography.caption,
            color = PixelColors.pxError,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
        )
    }
    Spacer(Modifier.height(8.dp))
}

/**
 * 当前手选绑定行：「当前手选」+ 源徽标 + mediaId（mono caption 截断）+
 * 尾「恢复自动匹配」Outline 小钮（busy 禁点）。title/owner 服务端可能以
 * 空串落库——展示回落 mediaId 指针串。
 */
@Composable
private fun BoundSourceRow(
    hit: UnlockManualHit,
    isExtTrack: Boolean,
    busy: Boolean,
    onUnbind: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                PixelText(
                    text = "当前手选",
                    style = PixelTypography.bodySm,
                    color = PixelColors.pxText,
                )
                Spacer(Modifier.width(8.dp))
                UnlockSourceTag(hit.source)
            }
            // 展示快照 title/owner 为空时回 mediaId——绑定指针本体
            val label = listOfNotNull(
                hit.title?.takeIf { it.isNotBlank() },
                hit.owner?.takeIf { it.isNotBlank() },
            ).joinToString(" — ").takeIf { it.isNotBlank() } ?: hit.mediaId.orEmpty()
            if (label.isNotBlank()) {
                PixelText(
                    text = label,
                    style = PixelTypography.bodySm,
                    color = PixelColors.pxTextDim,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            hit.mediaId?.takeIf { it.isNotBlank() }?.let { mid ->
                PixelText(
                    text = mid,
                    style = PixelTypography.mono,
                    color = PixelColors.pxTextDim,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        PixelButton(
            label = if (isExtTrack) "解除手动绑定" else "恢复自动匹配",
            onClick = onUnbind,
            size = PixelButtonSize.Small,
            variant = PixelButtonVariant.Outline,
            enabled = !busy,
        )
    }
}

/**
 * 单条候选：`[封面 44dp] [源徽标] 标题/UP主 两行截断` + 右列（mono 时长 +
 * 时长差「±Xs」+「当前绑定」小标——`bound.source==c.source &&
 * bound.mediaId==c.mediaId` 双键全中才亮，web `isCurrent` 同口径：
 * 同 mediaId 异源不亮）。
 */
@Composable
private fun UnlockCandidateRow(
    candidate: UnlockCandidate,
    trackDurationMs: Long,
    bound: UnlockManualHit?,
    coverUrl: String?,
    busy: Boolean,
    onClick: () -> Unit,
) {
    val title = candidate.title?.takeIf { it.isNotBlank() } ?: "未知标题"
    val owner = candidate.owner?.takeIf { it.isNotBlank() }
    val diff = unlockDurationDiffLabel(trackDurationMs, candidate.durationSec)
    val durationText = candidate.durationSec
        ?.takeIf { it > 0 }
        ?.let { formatDurationMs((it * 1000).toLong()) }
    val isBound = bound != null &&
        bound.source == candidate.source &&
        bound.mediaId == candidate.mediaId
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .alpha(if (busy) 0.5f else 1f)
            .clickable(enabled = !busy, role = Role.Button, onClick = onClick)
            .semantics(mergeDescendants = true) {
                contentDescription = buildString {
                    append(unlockSourceName(candidate.source)).append(" 候选：").append(title)
                    owner?.let { append(" — ").append(it) }
                    diff?.let { append("，时长差 ").append(it) }
                    if (isBound) append("（当前绑定）")
                }
            }
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CoverImage(
            url = coverUrl,
            modifier = Modifier.size(44.dp),
            corner = 4.dp,
            contentDescription = null,
        )
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                UnlockSourceTag(candidate.source)
                Spacer(Modifier.width(8.dp))
                PixelText(
                    text = title,
                    style = PixelTypography.body,
                    color = PixelColors.pxText,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            owner?.let {
                Spacer(Modifier.height(2.dp))
                PixelText(
                    text = it,
                    style = PixelTypography.caption,
                    color = PixelColors.pxTextDim,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Spacer(Modifier.width(8.dp))
        Column(horizontalAlignment = Alignment.End) {
            durationText?.let {
                PixelText(
                    text = it,
                    style = PixelTypography.mono,
                    color = PixelColors.pxTextDim,
                    maxLines = 1,
                )
            }
            diff?.let {
                PixelText(
                    text = it,
                    style = PixelTypography.mono,
                    color = PixelColors.pxTextDim,
                    maxLines = 1,
                )
            }
            if (isBound) {
                PixelTag(label = "当前绑定", color = PixelColors.pxPrimary)
            }
        }
    }
}

/**
 * 媒体源徽标（共享 [PixelTag] 像素框架）：youtube→pxPrimary、bilibili→
 * pxInfo、未知源→pxTextDim（与 lyric 三路分色同构）。
 */
@Composable
private fun UnlockSourceTag(source: String?) {
    PixelTag(
        label = unlockSourceBadge(source),
        color = when (source?.lowercase()) {
            "youtube" -> PixelColors.pxPrimary
            "bilibili" -> PixelColors.pxInfo
            else -> PixelColors.pxTextDim
        },
    )
}

// ── §3.4 候选展示纯函数（本文件 internal——与 lyricDurationDiffLabel 同文件惯例）──

/**
 * 候选展示序：|c.durationSec − track.dt/1000| 升序——durationSec/trackDurationMs
 * 缺席殿后；平手保源组序（sortBy 稳定，服务端 youtube→bilibili 块序即输入序）。
 * 时长贴近排序是客户端展示职责（服务端不收 duration 参）。
 * 同源同 mediaId 重复行先现者留折叠（去重在排序前，保服务端源组序）——
 * 写口 POST 只带 {source,mediaId}，重复行是服务端冗余；同时是 LazyColumn
 * `items` key=`source to mediaId` 的唯一性前提（撞键量测期 ISE）。
 */
internal fun sortUnlockCandidates(
    candidates: List<UnlockCandidate>,
    trackDurationMs: Long,
): List<UnlockCandidate> {
    val deduped = candidates.distinctBy { it.source to it.mediaId }
    if (trackDurationMs <= 0L) return deduped
    val baseSec = trackDurationMs / 1000.0
    return deduped.sortedBy { c ->
        c.durationSec?.takeIf { it > 0 }?.let { abs(it - baseSec) } ?: Double.MAX_VALUE
    }
}

/**
 * 时长差人读标「+3s / -12s / ±0s」：候选 durationSec 缺席/非正或曲目时长
 * 缺席 → null（不挂标——「-180s」类伪差标会误导终审；file_ 曲 durationMs
 * 可为 0）。整秒归一与 `lyricDurationDiffLabel` 同口径。
 */
internal fun unlockDurationDiffLabel(trackDurationMs: Long, candidateSec: Double?): String? {
    if (candidateSec == null || candidateSec <= 0.0 || trackDurationMs <= 0L) return null
    val diff = (candidateSec - trackDurationMs / 1000.0).roundToInt()
    return when {
        diff > 0 -> "+${diff}s"
        diff < 0 -> "${diff}s"      // 负号自带
        else -> "±0s"
    }
}

/** 源徽标（视觉缩写）：youtube→YT、bilibili→B站、未知源取前 3 位大写兜底 */
internal fun unlockSourceBadge(source: String?): String = when (source) {
    "youtube" -> "YT"
    "bilibili" -> "B站"
    else -> source?.take(3)?.uppercase()?.ifBlank { null } ?: "SRC"
}

/** 源显示名（无障碍/文本语境全名）：youtube→YouTube、bilibili→B站、未知回落徽标口径 */
internal fun unlockSourceName(source: String?): String = when (source) {
    "youtube" -> "YouTube"
    "bilibili" -> "B站"
    else -> unlockSourceBadge(source)
}
