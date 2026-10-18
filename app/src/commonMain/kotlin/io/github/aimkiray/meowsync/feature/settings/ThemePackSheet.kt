package io.github.aimkiray.meowsync.feature.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.aimkiray.meowsync.core.data.SettingsRepository
import io.github.aimkiray.meowsync.core.themepack.ThemePackManifest
import io.github.aimkiray.meowsync.ui.pixel.PixelBadge
import io.github.aimkiray.meowsync.ui.pixel.PixelBottomSheet
import io.github.aimkiray.meowsync.ui.pixel.PixelButton
import io.github.aimkiray.meowsync.ui.pixel.PixelButtonSize
import io.github.aimkiray.meowsync.ui.pixel.PixelButtonVariant
import io.github.aimkiray.meowsync.ui.pixel.PixelColors
import io.github.aimkiray.meowsync.ui.pixel.PixelDivider
import io.github.aimkiray.meowsync.ui.pixel.PixelIconButton
import io.github.aimkiray.meowsync.ui.pixel.PixelIcons
import io.github.aimkiray.meowsync.ui.pixel.PixelRadio
import io.github.aimkiray.meowsync.ui.pixel.PixelText
import io.github.aimkiray.meowsync.ui.pixel.PixelTypography

/**
 * 主题包管理面板（themepack-A §5.5）：`PixelBottomSheet` 承载——
 * 「使用像素主题」行（回 `pixel` 内置色板）+ 已导包列表
 * （displayName + `qqPackId` 徽标 + `matchedKeyCount`<5 「近似配色」提示 +
 * 选中态 `themeId == "pack:<id>"` + 行内删除）+ 「导入主题包」入口按钮。
 *
 * 仅 Android 可达：入口行由 `themePackImportSupported` 门控渲染；
 * `onPick == null`（iOS/无 picker 能力）时导入按钮不渲染作兜底。
 */
@OptIn(ExperimentalMaterial3Api::class) // PixelBottomSheet 签名含 SheetState（行为壳仍 M3）
@Composable
internal fun ThemePackSheet(
    packs: List<ThemePackManifest>,
    themeId: String,
    importing: Boolean,
    onPick: (() -> Unit)?,
    onSelect: (String) -> Unit,
    onDelete: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    PixelBottomSheet(onDismiss = onDismiss) {
        Column(
            modifier = Modifier
                .verticalScroll(rememberScrollState())
                .padding(bottom = 16.dp),
        ) {
            PixelText(
                text = "主题包",
                style = PixelTypography.title,
                color = PixelColors.pxPrimary,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
            PixelText(
                // themepack-visual-v3 §3：decor 不随快照迁移——旧包重导可补齐
                // 全部装饰件（文案如实告知）；「应用配色与皮肤装饰」替旧「全屏换色」
                text = "导入 QQ 音乐皮肤包（.zip）；选中即应用配色与皮肤装饰，切回「像素主题」恢复内置样式；旧包重导可获得全部装饰",
                style = PixelTypography.bodySm,
                color = PixelColors.pxTextDim,
                modifier = Modifier.padding(horizontal = 16.dp),
            )
            PixelDivider(modifier = Modifier.padding(vertical = 12.dp))

            // 内置色板行——回 pixel（§5.5「使用像素主题」行）
            ThemePackRow(
                title = "像素主题",
                supporting = "内置配色",
                selected = themeId == SettingsRepository.THEME_ID_PIXEL,
                onClick = { onSelect(SettingsRepository.THEME_ID_PIXEL) },
            )

            packs.forEach { m ->
                ThemePackRow(
                    title = m.displayName,
                    selected = themeId ==
                        SettingsRepository.THEME_ID_PACK_PREFIX + m.packId,
                    badge = m.qqPackId?.let { "QQ $it" },
                    approx = m.matchedKeyCount < APPROX_MATCH_THRESHOLD,
                    onClick = {
                        onSelect(SettingsRepository.THEME_ID_PACK_PREFIX + m.packId)
                    },
                    onDelete = { onDelete(m.packId) },
                )
            }
            if (packs.isEmpty()) {
                PixelText(
                    text = "暂无导入的主题包",
                    style = PixelTypography.bodySm,
                    color = PixelColors.pxTextDim,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }

            if (onPick != null) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                ) {
                    PixelButton(
                        label = if (importing) "导入中…" else "导入主题包",
                        onClick = onPick,
                        size = PixelButtonSize.Medium,
                        variant = PixelButtonVariant.Filled,
                        icon = PixelIcons.Download,
                        // M1 导入单飞——PixelButton 无 busy 形（SPEC 否决 loading 参数），
                        // 屏侧 loading 语义由 enabled=false + 文案承担
                        enabled = !importing,
                    )
                }
            }
        }
    }
}

/**
 * 单选行：`PixelRadio` + 名称/徽标/提示 + 可选行内删除钮。
 * 行体 `Role.RadioButton` 整行可点（OptionDialog 同构交互）。
 */
@Composable
private fun ThemePackRow(
    title: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    supporting: String? = null,
    badge: String? = null,
    approx: Boolean = false,
    onDelete: (() -> Unit)? = null,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .fillMaxWidth()
            .selectable(selected = selected, onClick = onClick, role = Role.RadioButton)
            // v5 §0#15.4：48dp 触控盒贴屏缘内侧（start=1），盒内居中 18dp
            // 单选字形左缘落 16dp = 本 sheet 标题/说明/按钮的 16dp 约定
            .padding(start = 1.dp, end = 12.dp),
    ) {
        PixelRadio(selected = selected, onClick = onClick)
        Column(Modifier.weight(1f).padding(vertical = 6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                PixelText(
                    text = title,
                    style = PixelTypography.body,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                badge?.let {
                    Spacer(Modifier.width(6.dp))
                    PixelBadge(label = it, color = PixelColors.pxInfo)
                }
                if (approx) {
                    Spacer(Modifier.width(6.dp))
                    PixelBadge(label = "近似配色", color = PixelColors.pxWarn)
                }
            }
            supporting?.let {
                // v6 E-2：主/副标题缝补 2dp（对齐 PixelListItem 主副行节奏）
                Spacer(Modifier.height(2.dp))
                PixelText(
                    text = it,
                    style = PixelTypography.bodySm,
                    color = PixelColors.pxTextDim,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        onDelete?.let {
            PixelIconButton(
                icon = PixelIcons.Trash,
                onClick = it,
                contentDescription = "删除 $title",
                boxed = false,
            )
        }
    }
}

/** §5.5 「近似配色」阈值——matchedKeyCount 低于此数提示映射覆盖不全（§8.4 质量兜底） */
private const val APPROX_MATCH_THRESHOLD = 5

/** 「主题包」tile 值文案：pixel → 内置名；pack → manifest 名；
 * 格式合法但包已删的 `pack:x`（幽灵 themeId）→ `x（已失效）`——
 * 不裸显 packId 冒充在架包（评审 L3） */
internal fun themePackLabel(themeId: String, packs: List<ThemePackManifest>): String =
    if (themeId == SettingsRepository.THEME_ID_PIXEL) {
        "像素主题"
    } else {
        packs.firstOrNull {
            SettingsRepository.THEME_ID_PACK_PREFIX + it.packId == themeId
        }?.displayName
            ?: themeId.removePrefix(SettingsRepository.THEME_ID_PACK_PREFIX) + "（已失效）"
    }
