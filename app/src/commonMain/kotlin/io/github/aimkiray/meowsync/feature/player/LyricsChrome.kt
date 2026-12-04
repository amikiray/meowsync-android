package io.github.aimkiray.meowsync.feature.player

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.aimkiray.meowsync.ui.pixel.LocalPixelDecor
import io.github.aimkiray.meowsync.ui.pixel.PixelButton
import io.github.aimkiray.meowsync.ui.pixel.chromeColor
import io.github.aimkiray.meowsync.ui.pixel.PixelButtonSize
import io.github.aimkiray.meowsync.ui.pixel.PixelButtonVariant
import io.github.aimkiray.meowsync.ui.pixel.PixelColors
import io.github.aimkiray.meowsync.ui.pixel.PixelDivider
import io.github.aimkiray.meowsync.ui.pixel.PixelIconButton
import io.github.aimkiray.meowsync.ui.pixel.PixelIcons
import io.github.aimkiray.meowsync.ui.pixel.PixelMarquee
import io.github.aimkiray.meowsync.ui.pixel.PixelStepper
import io.github.aimkiray.meowsync.ui.pixel.PixelText
import io.github.aimkiray.meowsync.ui.pixel.PixelTypography

// ── §13.4/§6.10 屏幕 chrome（自 LyricsScreen.kt 拆分）：LyricsTopBar 顶栏 ──
// + LyricAdjustBar 底部调整条——Scaffold topBar/bottomBar 挂载的渲染件。

/**
 * 像素顶栏：`pxSurface` 底 + `2dp` 底边线（同 `PixelTopBar` 外壳），
 * 标题区两行——曲名（title 档单行）+ 艺人（caption `pxTextDim`）。
 * 右端动作组 = 显示模式三态钮（可选挂载）+ 手选词源「换词」钮（有曲才挂，
 * 已手选绑定时 `active` 着 `pxPrimary`）。
 *
 * themepack-visual-v3 §0#10 同款/`§0#11`：`lyrics_bg` 槽在场（path 非 null）
 * → 透明底 + 藏底线（PixelNavBar `nav_bg` 透底同口径——判定点=槽位存在性；
 * 壁纸 Image 已垫在 Scaffold 之下满幅铺，图加载中/失败时 Scaffold 条件式
 * `containerColor = pxBg` 实底兜底，透明栏透地板色不透黑缝）。
 */
@Composable
internal fun LyricsTopBar(
    trackName: String,
    artistText: String,
    displayMode: String,
    showModeToggle: Boolean,
    showPickerEntry: Boolean,
    manualBound: Boolean,
    onCycleMode: () -> Unit,
    onOpenPicker: () -> Unit,
    onBack: () -> Unit,
    /** 艺人 caption 字色——坐染层有效底时传词文色地板解后色（默认 `pxTextDim` 零行为差） */
    dimColor: Color = PixelColors.pxTextDim,
) {
    val decorActive = LocalPixelDecor.current.lyricsBgPath != null
    Column(
        Modifier
            .fillMaxWidth()
            .background(
                if (decorActive) Color.Transparent else chromeColor(PixelColors.pxSurface),
            )
            .statusBarsPadding(),   // v5 C-2：壳层常驻 0-inset，顶栏自持 statusBars
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .height(56.dp)
                .padding(end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PixelIconButton(
                icon = PixelIcons.ArrowLeft,
                onClick = onBack,
                contentDescription = "返回",
                boxed = false,
            )
            Column(Modifier.weight(1f)) {
                PixelMarquee(
                    text = trackName.ifEmpty { "歌词" },
                    style = PixelTypography.titleSm,
                    color = PixelColors.pxText,
                )
                if (artistText.isNotEmpty()) {
                    Spacer(Modifier.height(2.dp))   // v5 C-11 双行 2dp 行距
                    PixelText(
                        text = artistText,
                        style = PixelTypography.caption,
                        color = dimColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            // §13.4 显示模式三态切换：label = 当前态；无译文/罗马音时不挂钮
            if (showModeToggle) {
                PixelButton(
                    label = lyricDisplayModeLabel(displayMode),
                    onClick = onCycleMode,
                    size = PixelButtonSize.Small,
                    variant = PixelButtonVariant.Ghost,
                    contentDescription =
                        "歌词显示：${lyricDisplayModeLabel(displayMode)}，点击切换",
                )
            }
            // 手选词源入口：「换词」Ghost Small 与同排模式钮同形（Small 档不渲
            // icon）；已手选绑定时 active 着 pxPrimary + stateDescription 报绑定态
            if (showPickerEntry) {
                PixelButton(
                    label = "换词",
                    onClick = onOpenPicker,
                    size = PixelButtonSize.Small,
                    variant = PixelButtonVariant.Ghost,
                    active = manualBound,
                    modifier = Modifier.semantics {
                        stateDescription =
                            if (manualBound) "已手动选定词源" else "自动匹配词源"
                    },
                )
            }
        }
        // 装饰激活态藏底线——皮肤底图透到顶栏下缘，2dp 硬线会切成两段
        if (!decorActive) {
            PixelDivider(thickness = 2.dp)
        }
    }
}

/**
 * §4.10/§6.10/§13.4 底部调整条：单行恒在——左 offset 校准 `PixelStepper`
 * （仅 synced 挂载——非同步词无时间轴可校）+ `weight` 间隔 + 右字号
 * `PixelStepper`（恒挂——纯文本词同样可调字号）。
 * - 校准器：`-0.5s` / `mono` 值（saving 追加「 …」、failed 值格转 `pxError`、
 *   全段禁点）/ `+0.5s`；offset≠0 加格后再挂「复位」段；
 * - 字号器：`A-` / `mono` 百分比 / `A+`，±0.1 步进持久化 `lyric_font_scale`；
 * - 28dp 合并式单框（次级调校控件放宽 48dp 触控惯例——`PixelChip minHeight`
 *   同款先例，§5.17），单元 28dp 高（较原 48dp 触控行缩约 42%），窄屏无需双行档。
 * 原 semantics 文案保留（「减少/增加歌词偏移 0.5 秒」「减小/增大歌词字号」），
 * mono 值格补当前值朗读。
 */
@Composable
internal fun LyricAdjustBar(
    synced: Boolean,
    offsetMs: Int,
    saving: Boolean,
    failed: Boolean,
    onAdjust: (Int) -> Unit,
    onReset: () -> Unit,
    fontScale: Float,
    onAdjustFontScale: (Float) -> Unit,
    modifier: Modifier = Modifier,
    /** 步进器次级字色（值格缺省 + 禁点±格回落）——坐染层有效底时传地板解后色 */
    dimColor: Color = PixelColors.pxTextDim,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // 左器：offset 校准（仅 synced 词——非同步词无时间轴可校）；
        // 缺席时 weight Spacer 顶字号器靠右，同原口径
        if (synced) {
            PixelStepper(
                valueLabel = formatOffsetMs(offsetMs) + if (saving) " …" else "",
                onDecrease = { onAdjust(-LyricsViewModel.OFFSET_STEP_MS) },
                onIncrease = { onAdjust(LyricsViewModel.OFFSET_STEP_MS) },
                decreaseLabel = "-0.5s",
                increaseLabel = "+0.5s",
                decreaseDesc = "减少歌词偏移 0.5 秒",
                increaseDesc = "增加歌词偏移 0.5 秒",
                valueDesc = "当前歌词偏移 ${formatOffsetMs(offsetMs)}",
                valueColor = if (failed) PixelColors.pxError else dimColor,
                dimColor = dimColor,
                enabled = !saving,
                resetLabel = if (offsetMs != 0) "复位" else null,
                onReset = onReset,
                resetDesc = "复位歌词偏移",
            )
        }
        Spacer(Modifier.weight(1f))
        // 右器：字号调整（恒挂——静态词/无时间轴时只出本器）
        PixelStepper(
            valueLabel = fontScaleLabel(fontScale),
            onDecrease = { onAdjustFontScale(-LyricsViewModel.FONT_SCALE_STEP) },
            onIncrease = { onAdjustFontScale(LyricsViewModel.FONT_SCALE_STEP) },
            decreaseLabel = "A-",
            increaseLabel = "A+",
            decreaseDesc = "减小歌词字号",
            increaseDesc = "增大歌词字号",
            valueDesc = "当前歌词字号 ${fontScaleLabel(fontScale)}",
            dimColor = dimColor,
        )
    }
}
