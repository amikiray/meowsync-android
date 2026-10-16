package io.github.aimkiray.meowsync.ui.pixel

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.Icon
import androidx.compose.material3.SnackbarData
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImagePainter
import io.github.aimkiray.meowsync.ui.adaptive.AdaptiveWidths
import io.github.aimkiray.meowsync.ui.adaptive.centeredMaxWidth

/**
 * DESIGN.md §5.9/5.11/5.16 条栏族：TopBar / TabRow / NavBar / SnackbarHost。
 */

/**
 * §5.9 顶栏：56dp `pxSurface` 底 + 底边 `2dp pxBorder`，title 档左对齐。
 * `windowInsets` 沿用 D-9 置空约定——默认空，调用方按需注入。
 */
@Composable
fun PixelTopBar(
    title: String,
    modifier: Modifier = Modifier,
    navigationIcon: ImageVector? = PixelIcons.ArrowLeft,
    onNavigation: (() -> Unit)? = null,
    navigationContentDescription: String = "返回",
    actions: (@Composable RowScope.() -> Unit)? = null,
    windowInsets: WindowInsets = WindowInsets(0, 0, 0, 0),
) {
    Column(modifier.fillMaxWidth().background(PixelColors.pxSurface)) {
        Row(
            Modifier
                .fillMaxWidth()
                .height(56.dp)
                .windowInsetsPadding(windowInsets)
                .padding(end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (navigationIcon != null && onNavigation != null) {
                PixelIconButton(
                    icon = navigationIcon,
                    onClick = onNavigation,
                    contentDescription = navigationContentDescription,
                    boxed = false,
                )
            } else {
                Spacer(Modifier.width(16.dp))
            }
            PixelText(
                text = title,
                style = PixelTypography.title,
                color = PixelColors.pxText,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            actions?.invoke(this)
        }
        PixelDivider(thickness = 2.dp)
    }
}

/**
 * §5.11 区块内 Tab：选中 = 文字下 `3dp` `pxPrimary` 色块 + 文字 `pxPrimary`；
 * 未选 `pxTextDim`。无指示动画（瞬切）。
 */
@Composable
fun PixelTabRow(
    selectedIndex: Int,
    tabs: List<String>,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val borderColor = PixelColors.pxBorder
    val marker = PixelColors.pxPrimary
    Row(
        modifier
            .fillMaxWidth()
            .drawBehind {
                val h = 2.dp.toPx()
                drawRect(borderColor, topLeft = Offset(0f, size.height - h), size = Size(size.width, h))
            },
    ) {
        tabs.forEachIndexed { index, tab ->
            val isSel = index == selectedIndex
            Column(
                Modifier
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        role = Role.Tab,
                        onClick = { onSelect(index) },
                    )
                    .padding(horizontal = 16.dp)
                    .heightIn(min = 48.dp)
                    .semantics { this.contentDescription = tab },
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                PixelText(
                    text = tab,
                    style = PixelTypography.body,
                    color = if (isSel) PixelColors.pxPrimary else PixelColors.pxTextDim,
                    maxLines = 1,
                )
                Spacer(Modifier.height(4.dp))
                Spacer(
                    Modifier
                        .fillMaxWidth()
                        .height(3.dp)
                        .drawBehind { if (isSel) drawRect(marker, size = size) },
                )
            }
        }
    }
}

data class PixelNavItem(
    val icon: ImageVector,
    val label: String,
    val contentDescription: String? = null,
    /**
     * v2 装饰槽名（themepack-decor-v2 §5.5）——非 null 且
     * `LocalPixelDecor.tabIcons` 含此键时立绘替换像素图标（加载中/失败
     * 回落像素图标，无空帧）。槽名是 manifest decor 键族前缀
     * （`tab_library`/`tab_archive`），与 QQ 源文件名解耦。
     */
    val decorSlot: String? = null,
)

/**
 * §5.11 底导航（HomeTabBar 改造目标）：`pxSurface` 底 `2dp` 顶描边；
 * 每项 icon 20dp + caption 10sp，选中 `pxPrimary` + 图标上方 `8dp×3dp` 小色块。
 *
 * themepack-decor-v2 §5.5：`nav_bg` 在场（非 null）时本带底换
 * [Color.Transparent]——皮肤图由外层 AppScaffold bottomBar Column 铺底，
 * 本带再画 pxSurface 会盖住皮肤图；图加载中/失败时 Column 回落 pxSurface，
 * 本带透底等效兜底（回落矩阵 §8 单一判定点留在 Column）。
 */
@Composable
fun PixelNavBar(
    items: List<PixelNavItem>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val borderColor = PixelColors.pxBorder
    val marker = PixelColors.pxPrimary
    Column(
        modifier
            .fillMaxWidth()
            .background(
                if (LocalPixelDecor.current.navBgPath != null) {
                    Color.Transparent
                } else {
                    PixelColors.pxSurface
                },
            ),
    ) {
        PixelDivider(thickness = 2.dp, color = borderColor)
        Row(Modifier.centeredMaxWidth(AdaptiveWidths.NavBarItems)) {
            items.forEachIndexed { index, item ->
                val isSel = index == selectedIndex
                Column(
                    Modifier
                        .weight(1f)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            role = Role.Tab,
                            onClick = { onSelect(index) },
                        )
                        .semantics {
                            this.contentDescription = item.contentDescription ?: item.label
                        }
                        .padding(vertical = 6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Spacer(
                        Modifier
                            .size(8.dp, 3.dp)
                            .drawBehind { if (isSel) drawRect(marker, size = size) },
                    )
                    Spacer(Modifier.height(2.dp))
                    NavItemIcon(item, isSel)
                    PixelText(
                        text = item.label,
                        style = PixelTypography.caption,
                        color = if (isSel) PixelColors.pxPrimary else PixelColors.pxTextDim,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

/** tab 立绘装饰图显示尺寸——120×100 源在 28dp 可视下限（§5.5，可评审微调） */
private val DECOR_TAB_ICON_SIZE = 28.dp

/**
 * NavBar/NavRail 共用 item 图标（§5.5 三态）：
 * `decorSlot` 命中 `LocalPixelDecor.tabIcons` 且图解码成功 → 28dp 立绘
 * （双态随 `isSel` 切 selected/normal 路径——切态重组换新模型请求，coil
 * 磁盘/内存缓存命中即瞬时）；槽未配/双态缺席/加载中/解码失败 → 20dp 像素
 * 图标染 pxPrimary/pxTextDim，无空帧。
 */
@Composable
private fun NavItemIcon(item: PixelNavItem, isSel: Boolean) {
    val icons = item.decorSlot?.let { LocalPixelDecor.current.tabIcons[it] }
    val painter = icons?.let {
        rememberDecorPainter(if (isSel) it.selectedPath else it.normalPath)
    }
    if (painter != null &&
        painter.state.collectAsState().value is AsyncImagePainter.State.Success
    ) {
        Image(
            painter = painter,
            contentDescription = null,
            modifier = Modifier.size(DECOR_TAB_ICON_SIZE),
            contentScale = ContentScale.Fit,
        )
    } else {
        Icon(
            imageVector = item.icon,
            contentDescription = null,
            tint = if (isSel) PixelColors.pxPrimary else PixelColors.pxTextDim,
            modifier = Modifier.size(20.dp),
        )
    }
}

/** 侧导航栏宽（裁决稿 §B2）。 */
private val NavRailWidth = 88.dp

/**
 * §5.11 侧导航（Expanded 宽屏 home 用，PixelNavBar 同像素语言）：88dp 宽 `pxSurface` 底 +
 * 右侧 `2dp pxBorder` 竖描边；item 顶部对齐竖排 = 选中 `8dp×3dp` 小色块 + 20dp 图标 + caption，
 * 选中 `pxPrimary`。语义与 PixelNavBar 一致（Role.Tab + contentDescription），item ≥48dp 触控。
 */
@Composable
fun PixelNavRail(
    items: List<PixelNavItem>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val borderColor = PixelColors.pxBorder
    val marker = PixelColors.pxPrimary
    Column(
        modifier
            .width(NavRailWidth)
            .fillMaxHeight()
            .background(PixelColors.pxSurface)
            .drawBehind {
                val w = 2.dp.toPx()
                drawRect(borderColor, topLeft = Offset(size.width - w, 0f), size = Size(w, size.height))
            }
            .padding(top = 8.dp, end = 2.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        items.forEachIndexed { index, item ->
            val isSel = index == selectedIndex
            Column(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        role = Role.Tab,
                        onClick = { onSelect(index) },
                    )
                    .semantics { this.contentDescription = item.contentDescription ?: item.label }
                    .padding(vertical = 6.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Spacer(Modifier.size(8.dp, 3.dp).drawBehind { if (isSel) drawRect(marker, size = size) })
                Spacer(Modifier.height(2.dp))
                // §5.5：侧栏几何与 QQ 横带底图不匹配——底图不换（恒 pxSurface），
                // 仅 icon 立绘经同一 NavItemIcon 生效
                NavItemIcon(item, isSel)
                PixelText(
                    text = item.label,
                    style = PixelTypography.caption,
                    color = if (isSel) PixelColors.pxPrimary else PixelColors.pxTextDim,
                    maxLines = 1,
                )
            }
        }
    }
}

/**
 * §4.3/5.16 Snackbar 宿主：`pxSurfaceHi` 底 `2dp pxBorder` + 左侧 `4dp`
 * `pxPrimary` 竖条 + 硬投影；动作文字 `pxPrimary`。
 */
@Composable
fun PixelSnackbarHost(
    hostState: SnackbarHostState,
    modifier: Modifier = Modifier,
) {
    SnackbarHost(hostState = hostState, modifier = modifier.padding(12.dp)) { data ->
        PixelSnackbar(data)
    }
}

@Composable
private fun PixelSnackbar(data: SnackbarData) {
    val accent = PixelColors.pxPrimary
    Row(
        Modifier
            .centeredMaxWidth(AdaptiveWidths.Snackbar)
            .pixelFrame(
                shape = PixelCornerShape(steps = 2, step = 2.dp),
                backgroundColor = PixelColors.pxSurfaceHi,
                borderColor = PixelColors.pxBorder,
                borderWidth = 2.dp,
                shadowColor = PixelColors.pxShadow,
            )
            .height(IntrinsicSize.Min),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Spacer(
            Modifier
                .width(4.dp)
                .fillMaxHeight()
                .drawBehind { drawRect(accent, size = size) },
        )
        PixelText(
            text = data.visuals.message,
            style = PixelTypography.bodySm,
            color = PixelColors.pxText,
            modifier = Modifier
                .weight(1f)
                .padding(start = 10.dp, top = 10.dp, bottom = 10.dp),
        )
        data.visuals.actionLabel?.let { label ->
            // S3-9：动作热区 ≥48dp——sizeIn 撑高 + Box 居中保视觉不变
            Box(
                Modifier
                    .sizeIn(minHeight = 48.dp)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        role = Role.Button,
                        onClick = { data.performAction() },
                    )
                    .padding(horizontal = 10.dp),
                contentAlignment = Alignment.Center,
            ) {
                PixelText(
                    text = label,
                    style = PixelTypography.body,
                    color = PixelColors.pxPrimary,
                    maxLines = 1,
                )
            }
        }
        if (data.visuals.withDismissAction) {
            PixelIconButton(
                icon = PixelIcons.Close,
                onClick = { data.dismiss() },
                contentDescription = "关闭",
                boxed = false,
            )
        }
        Spacer(Modifier.width(4.dp))
    }
}
