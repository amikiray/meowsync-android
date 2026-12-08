package io.github.aimkiray.meowsync.feature.player

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SheetValue
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.aimkiray.meowsync.core.model.LyricCandidate
import io.github.aimkiray.meowsync.core.model.ManualLyricHit
import io.github.aimkiray.meowsync.ui.components.PixelTag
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
import io.github.aimkiray.meowsync.ui.pixel.PixelTypography
import kotlin.math.roundToInt

// ── 手选词源面板（lyric-manual.js UI 层：「级联是系统判官，错配时用户是终审」）──
// （自 LyricsScreen.kt 拆分：LyricPickerSheet 面板群 + 候选展示纯函数）

/**
 * 候选池 `PixelBottomSheet`：标题行 + 当前绑定态区 + 候选列/空态/菊花。
 * - `Loading`：居中 Spin 菊花（固定高防跳动）；
 * - `Ready`：绑定行（`bound` 非空挂「恢复自动匹配」Outline 钮，空挂灰注）
 *   + `PixelDivider` + 候选列（`weight(1f, fill=false)` 自适应内容高，
 *   上限受 sheet 自身约束）/ 空池 `PixelEmptyState`；
 * - 写口在途（`busy`）行禁点+半透——VM 侧同样闸防连点，UI 层只做反馈。
 */
@OptIn(ExperimentalMaterial3Api::class)   // PixelBottomSheet 默认 sheetState 参数在调用侧展开（TrackMenuSheet 同例）
@Composable
internal fun LyricPickerSheet(
    state: LyricsViewModel.LyricPickerState,
    trackDurationMs: Long,
    onPick: (LyricCandidate) -> Unit,
    onUnbind: () -> Unit,
    onDismiss: () -> Unit,
) {
    val ready = state as? LyricsViewModel.LyricPickerState.Ready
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
            text = "手动选择歌词",
            style = PixelTypography.title,
            color = PixelColors.pxText,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        )
        PixelDivider(thickness = 1.dp)
        when (state) {
            is LyricsViewModel.LyricPickerState.Loading -> Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(200.dp),
                contentAlignment = Alignment.Center,
            ) {
                PixelLoader(
                    label = "检索候选词源",
                    style = PixelLoaderStyle.Spin,
                    loadingLabel = "检索候选词源中",
                )
            }

            is LyricsViewModel.LyricPickerState.Ready -> {
                // 当前绑定态区：有绑挂「恢复自动匹配」钮；无绑灰注说明本列语义
                state.bound?.let { hit ->
                    BoundLyricRow(hit = hit, busy = state.busy, onUnbind = onUnbind)
                } ?: PixelText(
                    text = "未绑定手选词源，当前为自动匹配结果",
                    style = PixelTypography.caption,
                    color = PixelColors.pxTextDim,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                )
                PixelDivider(thickness = 1.dp)
                if (state.candidates.isEmpty()) {
                    PixelEmptyState(
                        icon = PixelIcons.BadgeCaptions,
                        title = "没有可选词源",
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 200.dp),
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f, fill = false),
                    ) {
                        items(state.candidates, key = { it.extId }) { candidate ->
                            LyricCandidateRow(
                                candidate = candidate,
                                trackDurationMs = trackDurationMs,
                                busy = state.busy,
                                onClick = { onPick(candidate) },
                            )
                        }
                    }
                }
            }

            else -> Unit    // Closed 由宿主不挂载本件，到不了此分支
        }
    }
}

/**
 * 当前手选绑定行：「当前手选」+ 源徽标 + extId（mono caption 截断）+
 * 尾部「恢复自动匹配」Outline 小钮（busy 禁点）。
 */
@Composable
private fun BoundLyricRow(
    hit: ManualLyricHit,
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
                LyricSourceTag(hit.source)
            }
            hit.extId?.takeIf { it.isNotBlank() }?.let { extId ->
                PixelText(
                    text = extId,
                    style = PixelTypography.caption,
                    color = PixelColors.pxTextDim,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        PixelButton(
            label = "恢复自动匹配",
            onClick = onUnbind,
            size = PixelButtonSize.Small,
            variant = PixelButtonVariant.Outline,
            enabled = !busy,
        )
    }
}

/**
 * 单条候选：`[源徽标] 标题 / 艺人·专辑 / 词稿预览` + 尾部右列
 *（时长差 mono「±Xs」+ 词型标「滚动词/纯文本/未知」）。
 * `preview` 是服务端剥戳词稿首行——同名异词曲的人眼比对料（kugou 恒空不挂）。
 */
@Composable
private fun LyricCandidateRow(
    candidate: LyricCandidate,
    trackDurationMs: Long,
    busy: Boolean,
    onClick: () -> Unit,
) {
    val title = candidate.title?.takeIf { it.isNotBlank() } ?: "未知标题"
    val diff = lyricDurationDiffLabel(trackDurationMs, candidate.durationSec)
    val syncTag = lyricSyncTag(candidate.synced, candidate.source)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .alpha(if (busy) 0.5f else 1f)
            .clickable(enabled = !busy, role = Role.Button, onClick = onClick)
            .semantics(mergeDescendants = true) {
                contentDescription = buildString {
                    append(title).append('，').append(lyricSourceLabel(candidate.source))
                    append('，').append(syncTag)
                    diff?.let { append("，时长差 ").append(it) }
                }
            }
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        LyricSourceTag(candidate.source)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            PixelText(
                text = title,
                style = PixelTypography.body,
                color = PixelColors.pxText,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val meta = listOfNotNull(candidate.artist, candidate.album)
                .filter { it.isNotBlank() }
                .joinToString(" · ")
            if (meta.isNotEmpty()) {
                PixelText(
                    text = meta,
                    style = PixelTypography.bodySm,
                    color = PixelColors.pxTextDim,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            candidate.preview?.takeIf { it.isNotBlank() }?.let { preview ->
                PixelText(
                    text = preview,
                    style = PixelTypography.caption,
                    color = PixelColors.pxTextDim.copy(alpha = 0.7f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Spacer(Modifier.width(8.dp))
        Column(horizontalAlignment = Alignment.End) {
            diff?.let {
                PixelText(
                    text = it,
                    style = PixelTypography.mono,
                    color = PixelColors.pxTextDim,
                    maxLines = 1,
                )
            }
            PixelText(
                text = syncTag,
                style = PixelTypography.caption,
                color = if (candidate.synced) PixelColors.pxPrimary else PixelColors.pxTextDim,
                maxLines = 1,
            )
        }
    }
}

/**
 * 词源徽标（共享 [PixelTag] 像素框架：1dp 同色描边 + color@12% 底 +
 * `caption` 字）：三路外源分色——lrclib=pxInfo、kugou=pxWarn、ytm=pxPrimary，
 * 未知源灰。
 */
@Composable
private fun LyricSourceTag(source: String?) {
    PixelTag(
        label = lyricSourceLabel(source),
        color = when (source?.lowercase()) {
            "lrclib" -> PixelColors.pxInfo
            "kugou" -> PixelColors.pxWarn
            "ytm" -> PixelColors.pxPrimary
            else -> PixelColors.pxTextDim
        },
    )
}

// ── 手选候选展示（纯函数，LyricPickerUiLogicTest 直测）───────────────────────

/**
 * 候选时长差人读标：候选 `durationSec` − 曲目 `durationMs`，整秒归一
 *「+3s / -12s / ±0s」。候选时长缺席/非正值或曲目时长缺席 → null（不挂标——
 * ytm 候选恒无 durationSec；durationSec≤0 是上游缺省/异常值而非真实时长，
 * 「-180s」类伪差标会误导终审；file_ 曲 durationMs 可为 0）。
 */
internal fun lyricDurationDiffLabel(trackDurationMs: Long, candidateSec: Double?): String? {
    if (candidateSec == null || candidateSec <= 0.0 || trackDurationMs <= 0L) return null
    val diff = (candidateSec - trackDurationMs / 1000.0).roundToInt()
    return when {
        diff > 0 -> "+${diff}s"
        diff < 0 -> "${diff}s"      // 负号自带
        else -> "±0s"
    }
}

/**
 * 词型标：`synced=true` →「滚动词」；`synced=false` 按源分诊——
 * kugou 上游 search 回包无词型信息恒 false，是「未知」不是「纯文本」断言
 *（LyricCandidate 模型注释/web syncTag 同口径）；其余源 →「纯文本」。
 */
internal fun lyricSyncTag(synced: Boolean, source: String?): String = when {
    synced -> "滚动词"
    source.equals("kugou", ignoreCase = true) -> "未知"
    else -> "纯文本"
}

/** 词源徽标名：裸源名大写化（lrclib/kugou/ytm → LRCLIB/KUGOU/YTM）；缺席/空白 →「未知」 */
internal fun lyricSourceLabel(source: String?): String =
    source?.takeIf { it.isNotBlank() }?.uppercase() ?: "未知"
