package io.github.aimkiray.meowsync.ui.pixel

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import io.github.aimkiray.meowsync.ui.theme.MeowSyncTheme

/**
 * W0 出口验收页（临时 debug 预览面）——渲染全组件+状态。
 * 正式屏换肤完成后可删除。
 */

@Composable
fun PixelGallery(modifier: Modifier = Modifier) {
    Column(
        modifier
            .fillMaxSize()
            .background(PixelColors.pxBg)
            .verticalScroll(rememberScrollState()),
    ) {
        PixelTopBar(
            title = "PIXEL GALLERY",
            onNavigation = {},
            actions = {
                PixelIconButton(PixelIcons.Search, {}, contentDescription = "搜索", boxed = false)
                PixelIconButton(PixelIcons.Sliders, {}, contentDescription = "设置", boxed = false)
            },
        )
        Column(
            Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            GallerySection("TYPE") {
                PixelText("DISPLAY 24 — SCORE 9800", style = PixelTypography.display, color = PixelColors.pxPrimary)
                PixelText("title 16 — 歌单标题", style = PixelTypography.title)
                PixelText("titleSm 12 — TRACK NAME", style = PixelTypography.titleSm)
                PixelText("body 12 — 正文示例：像素字体渲染测试 ABC123", style = PixelTypography.body)
                PixelText("bodySm 11 — 次级说明文字", style = PixelTypography.bodySm, color = PixelColors.pxTextDim)
                PixelText("caption 10 — 徽标·时间戳", style = PixelTypography.caption, color = PixelColors.pxTextDim)
                PixelText("mono 10 — 0:00/3:45 · 320kbps", style = PixelTypography.mono, color = PixelColors.pxInfo)
                PixelText("chip 8 — VIP HQ 1.0x", style = PixelTypography.chip, color = PixelColors.pxWarn)
                PixelMarquee(
                    "marquee — 一条很长很长很长很长很长的曲目名称会从这里滚过",
                    color = PixelColors.pxPrimary,
                )
            }

            GallerySection("BUTTONS") {
                PixelButton("HUGE 连接并继续", {}, size = PixelButtonSize.Huge, variant = PixelButtonVariant.Filled, icon = PixelIcons.Play)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PixelButton("Large", {}, size = PixelButtonSize.Large, variant = PixelButtonVariant.Outline)
                    PixelButton("Medium", {}, size = PixelButtonSize.Medium, variant = PixelButtonVariant.Filled)
                    PixelButton("Small", {}, size = PixelButtonSize.Small, variant = PixelButtonVariant.Ghost)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PixelButton("Disabled", {}, enabled = false)
                    PixelButton("Ghost", {}, variant = PixelButtonVariant.Ghost)
                }
            }

            GallerySection("ICON BUTTONS") {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PixelIconButton(PixelIcons.SkipPrevious, {}, contentDescription = "上一首", size = 56.dp)
                    PixelIconButton(PixelIcons.Play, {}, contentDescription = "播放", size = 72.dp)
                    PixelIconButton(PixelIcons.SkipNext, {}, contentDescription = "下一首", size = 56.dp)
                    PixelIconButton(PixelIcons.Shuffle, {}, contentDescription = "乱序", size = 40.dp)
                    PixelIconButton(PixelIcons.Repeat, {}, contentDescription = "循环", size = 40.dp, active = true)
                    PixelIconButton(PixelIcons.Heart, {}, contentDescription = "收藏", size = 40.dp, boxed = false)
                }
            }

            GallerySection("CHIPS / BADGES / SEGMENTED") {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PixelChip("VIP")
                    PixelChip("HQ", selected = true)
                    PixelChip("1.0x", onClick = {})
                    PixelChip("chip", icon = PixelIcons.Music, onClick = {})
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PixelBadge("VIP")
                    PixelBadge("HTTP", color = PixelColors.pxWarn)
                    PixelBadge("已下载", color = PixelColors.pxPrimary)
                    PixelBadge("失败", color = PixelColors.pxError)
                }
                var seg by remember { mutableIntStateOf(0) }
                PixelSegmented(listOf("单曲", "歌单"), seg, onSelect = { seg = it })
            }

            GallerySection("SURFACES") {
                PixelCard(elevated = true) {
                    PixelListItem(
                        headline = "当前播放曲目 — Now Playing",
                        supporting = "艺术家 · 专辑",
                        leading = { GallerySwatch(PixelColors.pxPrimary) },
                        trailing = { PixelText("3:45", style = PixelTypography.mono, color = PixelColors.pxTextDim) },
                        selected = true,
                        onClick = {},
                    )
                    PixelDivider()
                    PixelListItem(
                        headline = "普通曲目行",
                        supporting = "supporting 行",
                        leading = { GallerySwatch(PixelColors.pxSurfaceHi) },
                        trailing = { PixelBadge("VIP") },
                        onClick = {},
                    )
                    PixelDivider(dashed = true)
                    PixelListItem(headline = "不可点行", supporting = "无 onClick")
                }
            }

            GallerySection("FIELDS / CONTROLS") {
                var text by remember { mutableStateOf("") }
                PixelTextField(
                    value = text,
                    onValueChange = { text = it },
                    label = "服务器地址",
                    placeholder = "http://192.168.1.10:3101",
                )
                var err by remember { mutableStateOf("bad") }
                PixelTextField(
                    value = err,
                    onValueChange = { err = it },
                    label = "错误态",
                    isError = true,
                    supporting = "连接失败：无法解析主机",
                )
                var check by remember { mutableStateOf(true) }
                var switch by remember { mutableStateOf(true) }
                var radio by remember { mutableIntStateOf(0) }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    PixelCheckbox(check, { check = it })
                    PixelText("仅 Wi-Fi 下载", style = PixelTypography.body)
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    PixelSwitch(switch, { switch = it })
                    PixelText("CRT 扫描线", style = PixelTypography.body)
                }
                Row {
                    PixelRadio(radio == 0, { radio = 0 })
                    PixelRadio(radio == 1, { radio = 1 })
                    PixelText("单选项 A / B", style = PixelTypography.body, modifier = Modifier.align(Alignment.CenterVertically))
                }
            }

            GallerySection("PROGRESS / SLIDER") {
                PixelProgressBar(progress = { 0.62f })
                PixelProgressBar(progress = { 0.62f }, quantized = false, color = PixelColors.pxInfo)
                PixelProgressBar(progress = { -1f })
                var pos by remember { mutableFloatStateOf(0.35f) }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    PixelText("0:00", style = PixelTypography.mono, color = PixelColors.pxTextDim)
                    PixelSlider(
                        value = pos,
                        onValueChange = { pos = it },
                        modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
                    )
                    PixelText("3:45", style = PixelTypography.mono, color = PixelColors.pxTextDim)
                }
            }

            GallerySection("LOADERS / EMPTY") {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    PixelLoader(style = PixelLoaderStyle.Blink, label = "BLINK")
                    PixelLoader(style = PixelLoaderStyle.Scan, label = "加载中…")
                }
                PixelEmptyState(
                    icon = PixelIcons.Music,
                    title = "暂无曲目",
                    supporting = "从歌单导入后显示在这里",
                    actionLabel = "去搜索",
                    onAction = {},
                )
            }

            GallerySection("TABS / NAV / DIALOG") {
                var tab by remember { mutableIntStateOf(0) }
                PixelTabRow(tab, listOf("单曲", "歌单", "专辑"), onSelect = { tab = it })
                var nav by remember { mutableIntStateOf(0) }
                PixelNavBar(
                    items = listOf(
                        PixelNavItem(PixelIcons.ListBox, "歌单库"),
                        PixelNavItem(PixelIcons.Archive, "服务端"),
                        PixelNavItem(PixelIcons.Home, "首页"),
                    ),
                    selectedIndex = nav,
                    onSelect = { nav = it },
                )
                // dialog 面板内联预览（运行时经 PixelDialog 走 Dialog）
                PixelDialogPanel(
                    title = "确认删除",
                    icon = PixelIcons.WarningDiamond,
                    actions = {
                        PixelButton("取消", {}, size = PixelButtonSize.Medium, variant = PixelButtonVariant.Ghost)
                        Spacer(Modifier.width(8.dp))
                        PixelButton("删除", {}, size = PixelButtonSize.Medium, variant = PixelButtonVariant.Filled)
                    },
                ) {
                    PixelText(
                        "将删除 12 首已下载曲目，无法恢复。",
                        style = PixelTypography.body,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                    )
                }
            }

            GallerySection("SETTING TILES / SCANLINE") {
                PixelSettingTile("服务器", supporting = "http://192.168.1.10:3101", value = "已连接", onClick = {})
                PixelSettingTile(
                    headline = "仅 Wi-Fi 下载",
                    trailing = { PixelSwitch(true, {}) },
                    onClick = {},
                )
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(64.dp)
                        .background(PixelColors.pxPrimary)
                        .pixelScanline(),
                )
            }
        }
    }
}

@Composable
private fun GallerySection(title: String, content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        PixelText("▮ $title", style = PixelTypography.title, color = PixelColors.pxPrimary)
        content()
    }
}

@Composable
private fun GallerySwatch(color: androidx.compose.ui.graphics.Color) {
    Box(
        Modifier
            .size(44.dp)
            .pixelFrame(
                shape = PixelCornerShape(2, 2.dp),
                backgroundColor = color,
                borderColor = PixelColors.pxBorder,
                borderWidth = 1.dp,
            ),
    )
}

@Preview(name = "PixelGallery-Dark", showBackground = true, widthDp = 380, heightDp = 1600)
@Composable
private fun PixelGalleryDarkPreview() {
    MeowSyncTheme(themeMode = "dark") { PixelGallery() }
}

@Preview(name = "PixelGallery-Light", showBackground = true, widthDp = 380, heightDp = 1600)
@Composable
private fun PixelGalleryLightPreview() {
    MeowSyncTheme(themeMode = "light") { PixelGallery() }
}
