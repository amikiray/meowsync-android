package io.github.aimkiray.meowsync.ui.pixel

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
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
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImagePainter
import io.github.aimkiray.meowsync.ui.adaptive.AdaptiveWidths
import io.github.aimkiray.meowsync.ui.adaptive.centeredMaxWidth
import io.github.aimkiray.meowsync.ui.ipod.IpodText
import io.github.aimkiray.meowsync.ui.ipod.IpodTypography
import io.github.aimkiray.meowsync.ui.ipod.LocalIpodColors
import io.github.aimkiray.meowsync.ui.ipod.chromeIcon
import io.github.aimkiray.meowsync.ui.ipod.isIpodChrome

/**
 * DESIGN.md §5.9/5.11/5.16 条栏族：TopBar / TabRow / NavBar / SnackbarHost。
 */

/**
 * §5.9 顶栏：`pxSurface` 底 + 底边 `2dp pxBorder`，title 档左对齐；
 * 总高 = 状态栏 inset + 56dp 内容区（`windowInsetsPadding` 先于
 * `height(56)` 上链——inset 垫在 56dp 之外，内容区恒足 56dp、
 * PixelIconButton 触控不缩水）。
 * `windowInsets` 默认 `WindowInsets.statusBars`（v5 C-2：壳层常驻
 * 0-inset，「谁的底图谁垫」——本栏自持状态区内边距，调用方可注入覆盖）；
 * `windowInsetsPadding` 在 Row 上——bg/透明底在 Column，状态区仍被覆盖。
 *
 * themepack-visual-v3 §0#10：`mainBgPath` 在场（主题包壁纸已配置）→
 * **透明底 + 藏底部分割线**（QQ `skin_topbar_bg_color=#00000000` 语义：
 * 透明顶栏直通壁纸/地板色——子页地板色底上透明栏与主页壁纸同调）；
 * 无壁纸维持 `pxSurface` 底 + 分割线原样。
 */
@Composable
fun PixelTopBar(
    title: String,
    modifier: Modifier = Modifier,
    navigationIcon: ImageVector? = PixelIcons.ArrowLeft,
    onNavigation: (() -> Unit)? = null,
    navigationContentDescription: String = "返回",
    actions: (@Composable RowScope.() -> Unit)? = null,
    windowInsets: WindowInsets = WindowInsets.statusBars,
) {
    if (isIpodChrome()) {
        val lcd = LocalIpodColors.current
        Column(
            modifier
                .fillMaxWidth()
                .background(lcd.headerBrush),
        ) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .windowInsetsPadding(windowInsets)
                    .height(48.dp)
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
                IpodText(
                    text = title,
                    style = IpodTypography.title,
                    color = lcd.text,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                actions?.invoke(this)
            }
            Spacer(
                Modifier
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(lcd.divider),
            )
        }
        return
    }
    val transparentBar = LocalPixelDecor.current.mainBgPath != null
    Column(
        modifier
            .fillMaxWidth()
            .background(if (transparentBar) Color.Transparent else PixelColors.pxSurface),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .windowInsetsPadding(windowInsets)
                .height(56.dp)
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
        if (!transparentBar) {
            PixelDivider(thickness = 2.dp)
        }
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
                    .weight(1f)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        role = Role.Tab,
                        onClick = { onSelect(index) },
                    )
                    .padding(horizontal = 16.dp)
                    .heightIn(min = 48.dp)
                    .semantics {
                        this.contentDescription = tab
                        this.selected = isSel
                    },
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                PixelText(
                    text = tab,
                    style = PixelTypography.body,
                    color = if (isSel) PixelColors.pxPrimary else PixelColors.pxTextDim,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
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
 *
 * themepack-visual-v3 §0#9 装饰态修饰去重：`nav_bg` 在场 → 顶部 `2dp`
 * 分割线不画（蕾丝带自带缘，硬线切带）；item 装饰槽命中（icons!=null）
 * → `8×3` 选中 marker 与其下 `2dp` 间隔不挂（立绘双态已表选中态），
 * 标签色换深紫族 `pxText`/`pxTextDim`（pxPrimary 浅紫在浅蕾丝上对比不足）。
 * item 级门控取 `icons != null && painter.state !is Error`——Loading/Empty
 * 仍按装饰态（藏 marker 不抖高）；Error（永久解码失败）→ 完整像素回落
 * （marker 回、pxPrimary 选中标签、像素 Icon 一套自洽——避免混合态：
 * marker 没了、标签走装饰色、图标却回落像素件，选中只剩文字深浅差）。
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
    val decor = LocalPixelDecor.current
    val navDecor = decor.navBgPath != null
    Column(
        modifier
            .fillMaxWidth()
            .background(if (navDecor) Color.Transparent else PixelColors.pxSurface),
    ) {
        if (!navDecor) {
            PixelDivider(thickness = 2.dp, color = borderColor)
        }
        Row(Modifier.centeredMaxWidth(AdaptiveWidths.NavBarItems)) {
            items.forEachIndexed { index, item ->
                val isSel = index == selectedIndex
                // NIT-2：per-item decor painter 上提到本作用域——isSel 已知 →
                // 双态路径即定，marker/label/icon 三方共用同一次 state 判定
                // 与同一 painter 实例（NavItemIcon 不二次创建）
                val icons = item.decorTabIcons(decor)
                val decorPainter = icons?.let {
                    rememberDecorPainter(if (isSel) it.selectedPath else it.normalPath)
                }
                val decorState = decorPainter?.state?.collectAsState()?.value
                // Error = 永久解码失败 → 完整像素回落（一套自洽）；Loading/Empty
                // 仍按装饰态（藏 marker 不抖高），Success 装饰态不变
                val decorated = icons != null && decorState !is AsyncImagePainter.State.Error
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
                            this.selected = isSel
                        }
                        // 装饰态收窄垂直垫：栏高刚够 40dp 立绘+标签；
                        // 像素回落态保持 6.dp（marker 组视觉不变）
                        .padding(vertical = if (decorated) 3.dp else 6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    if (!decorated) {
                        Spacer(
                            Modifier
                                .size(8.dp, 3.dp)
                                .drawBehind { if (isSel) drawRect(marker, size = size) },
                        )
                        Spacer(Modifier.height(2.dp))
                    }
                    NavItemIcon(item, isSel, decorPainter, decorState)
                    PixelText(
                        text = item.label,
                        style = PixelTypography.caption,
                        color = navItemLabelColor(decorated, isSel),
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

/**
 * tab 立绘装饰图显示**高度**——宽按立绘内禀宽高比导出（[decorTabIconWidthDp]，
 * Success 分支 `height(H).width(H·w/h)`），整格立绘不再被正方 Fit 压缩。
 * v3 §0#9 曾 28→36dp（120×100 源在浅蕾丝带上要够看）、后回缩 28dp 方格——
 * 但方格 Fit 把 120×100 整格缩成 28×23.3dp，角色不可读；现定高 40dp
 * （60×50dp 设计尺寸的立绘按 48×40dp 落槽），高度仍是整栏降高量。
 */
private val DECOR_TAB_ICON_HEIGHT = 40.dp

/**
 * 立绘落槽宽（dp）：定高 [DECOR_TAB_ICON_HEIGHT] 乘内禀宽高比。
 * 内禀尺寸退化（Unspecified=NaN、0、负、非有限）回落 40dp 正方保底，
 * 不炸布局。NavItemIcon Success 分支与钉测共用本式。
 */
internal fun decorTabIconWidthDp(intrinsicW: Float, intrinsicH: Float): Float {
    val ratio = intrinsicW / intrinsicH
    val w = DECOR_TAB_ICON_HEIGHT.value * ratio
    return if (intrinsicW > 0f && intrinsicH > 0f && w.isFinite() && w > 0f) {
        w.coerceAtMost(MAX_DECOR_TAB_ICON_WIDTH_DP)
    } else {
        DECOR_TAB_ICON_HEIGHT.value
    }
}

private const val MAX_DECOR_TAB_ICON_WIDTH_DP = 120f

/** 装饰槽查表：非 null = 槽位已配置（双态成对由装配层保证，decor-v2 §3.4） */
private fun PixelNavItem.decorTabIcons(decor: PixelDecor): PixelTabIcons? =
    decorSlot?.let { decor.tabIcons[it] }

/**
 * v3 §0#9 NavBar/NavRail item 标签色：装饰槽在场 → selected `pxText` /
 * unselected `pxTextDim`；像素回落态维持 `pxPrimary`/`pxTextDim`。
 */
@Composable
private fun navItemLabelColor(decorated: Boolean, isSel: Boolean): Color = when {
    decorated -> if (isSel) PixelColors.pxText else PixelColors.pxTextDim
    else -> if (isSel) PixelColors.pxPrimary else PixelColors.pxTextDim
}

/**
 * NavBar/NavRail 共用 item 图标（§5.5 三态）：
 * [decorPainter] 非 null（装饰槽命中）且 [decorState] Success → 40dp 高立绘，
 * 宽按内禀宽高比导出（双态随 `isSel` 切 selected/normal 路径——切态重组换
 * 新模型请求，coil 磁盘/内存缓存命中即瞬时）；槽未配/双态缺席/解码失败 →
 * 20dp 像素图标染 pxPrimary/pxTextDim，无空帧。
 *
 * 装饰待定态（槽命中、Loading/Empty 未 Success 未 Error）：20dp 像素图标外
 * 包 `DECOR_TAB_ICON_HEIGHT` 方槽——视觉仍是 20dp 但占位高 40dp，
 * Loading→Success 整项高度恒定不跳（装饰态 item 无 marker，高 = 图标+标签+垫；
 * 宽立绘落槽后槽宽随比例张开，横向跳动属预期）。
 *
 * NIT-2：painter 由 item 作用域上提创建（该处 isSel 已知、双态路径已定），
 * 连同已订阅的 state 一并传入复用——本函数不二次 `rememberDecorPainter`、
 * 不二次 `collectAsState`，与 marker/标签门控共用同一次判定。
 */
@Composable
private fun NavItemIcon(
    item: PixelNavItem,
    isSel: Boolean,
    decorPainter: AsyncImagePainter?,
    decorState: AsyncImagePainter.State?,
) {
    if (decorPainter != null && decorState is AsyncImagePainter.State.Success) {
        // 整格立绘按内禀宽高比落槽：定高 DECOR_TAB_ICON_HEIGHT、宽随比例，
        // 退化内禀尺寸回正方（decorTabIconWidthDp 保底）
        val intrinsic = decorState.painter.intrinsicSize
        Image(
            painter = decorPainter,
            contentDescription = null,
            modifier = Modifier
                .height(DECOR_TAB_ICON_HEIGHT)
                .width(decorTabIconWidthDp(intrinsic.width, intrinsic.height).dp),
            contentScale = ContentScale.Fit,
        )
    } else if (decorPainter != null && decorState !is AsyncImagePainter.State.Error) {
        // 装饰待定态（Success 支已先行返回，剩余即 Loading/Empty）：20dp 像素
        // 图标外包 40dp 方槽——像素件视觉尺寸不变但高度占位与立绘一致，
        // Loading→Success 不抖高（decorated 门控已藏 marker，本槽补齐最后一处
        // 高度差；宽立绘落槽后槽宽张开，横向跳动属预期）
        Box(Modifier.size(DECOR_TAB_ICON_HEIGHT), contentAlignment = Alignment.Center) {
            Icon(
                imageVector = chromeIcon(item.icon),
                contentDescription = null,
                tint = chromeColor(if (isSel) PixelColors.pxPrimary else PixelColors.pxTextDim),
                modifier = Modifier.size(20.dp),
            )
        }
    } else {
        // 槽未配（decorPainter == null）/永久解码失败（Error）：完整像素回落，
        // 20dp 裸 Icon——marker 随 !decorated 回归，整项按像素态度量
        Icon(
            imageVector = chromeIcon(item.icon),
            contentDescription = null,
            tint = chromeColor(if (isSel) PixelColors.pxPrimary else PixelColors.pxTextDim),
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
 *
 * v3 §0#9 同 PixelNavBar item 级口径：装饰槽命中且未永久失败
 * （`icons != null && painter.state !is Error`）→ 藏 `8×3` marker 与其下
 * `2dp` 间隔、标签色换 `pxText`/`pxTextDim`；Error → 完整像素回落；
 * rail 底色/边框不动——侧栏不换底图是 v2 既定裁定（几何与 QQ 横带不匹配）。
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
    val decor = LocalPixelDecor.current
    Column(
        modifier
            .width(NavRailWidth)
            .fillMaxHeight()
            .background(PixelColors.pxSurface)
            .drawBehind {
                val w = 2.dp.toPx()
                drawRect(borderColor, topLeft = Offset(size.width - w, 0f), size = Size(w, size.height))
            }
            .statusBarsPadding() // v5 C-2：壳层常驻 0-inset，侧栏自持状态区垫
            .padding(top = 8.dp, end = 2.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        items.forEachIndexed { index, item ->
            val isSel = index == selectedIndex
            // NIT-2：与 PixelNavBar 同规则——painter 上提（isSel 定双态路径），
            // Error 完整像素回落，Loading/Empty 仍装饰态不抖高
            val icons = item.decorTabIcons(decor)
            val decorPainter = icons?.let {
                rememberDecorPainter(if (isSel) it.selectedPath else it.normalPath)
            }
            val decorState = decorPainter?.state?.collectAsState()?.value
            val decorated = icons != null && decorState !is AsyncImagePainter.State.Error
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
                    .semantics {
                        this.contentDescription = item.contentDescription ?: item.label
                        this.selected = isSel
                    }
                    // 与 PixelNavBar 同口径：装饰态收窄垂直垫，
                    // 像素回落态保持 6.dp
                    .padding(vertical = if (decorated) 3.dp else 6.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                if (!decorated) {
                    Spacer(
                        Modifier
                            .size(8.dp, 3.dp)
                            .drawBehind { if (isSel) drawRect(marker, size = size) },
                    )
                    Spacer(Modifier.height(2.dp))
                }
                // §5.5：侧栏几何与 QQ 横带底图不匹配——底图不换（恒 pxSurface），
                // 仅 icon 立绘经同一 NavItemIcon 生效
                NavItemIcon(item, isSel, decorPainter, decorState)
                PixelText(
                    text = item.label,
                    style = PixelTypography.caption,
                    color = navItemLabelColor(decorated, isSel),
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
    bottomNavPadding: Boolean = true,
) {
    SnackbarHost(
        hostState = hostState,
        // v5 C-3：默认自持 navigationBars 垫（独立屏/sheet 路由浮上手势区）；
        // 外层 AppScaffold 有 bottomBar 占底时传 bottomNavPadding=false 避免双垫
        modifier = modifier
            .then(if (bottomNavPadding) Modifier.platformNavBottomPadding() else Modifier)
            .padding(12.dp),
    ) { data ->
        PixelSnackbar(data)
    }
}

@Composable
private fun PixelSnackbar(data: SnackbarData) {
    if (isIpodChrome()) {
        val lcd = LocalIpodColors.current
        Row(
            Modifier
                .centeredMaxWidth(AdaptiveWidths.Snackbar)
                .background(lcd.surface)
                .border(1.dp, lcd.divider)
                .height(IntrinsicSize.Min),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Spacer(
                Modifier
                    .width(4.dp)
                    .fillMaxHeight()
                    .drawBehind { drawRect(lcd.selectedBottom, size = size) },
            )
            PixelText(
                text = data.visuals.message,
                style = IpodTypography.bodySm,
                color = lcd.text,
                modifier = Modifier
                    .weight(1f)
                    .padding(start = 10.dp, top = 10.dp, bottom = 10.dp),
            )
            data.visuals.actionLabel?.let { label ->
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
                        style = IpodTypography.body,
                        color = lcd.selectedBottom,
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
        return
    }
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
