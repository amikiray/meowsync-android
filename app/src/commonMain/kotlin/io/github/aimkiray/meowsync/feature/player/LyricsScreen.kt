package io.github.aimkiray.meowsync.feature.player

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.backhandler.BackHandler
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import io.github.aimkiray.meowsync.core.data.SettingsRepository
import io.github.aimkiray.meowsync.core.lyrics.LyricLine
import io.github.aimkiray.meowsync.core.model.LyricCandidate
import io.github.aimkiray.meowsync.core.model.ManualLyricHit
import io.github.aimkiray.meowsync.core.playback.buffering
import io.github.aimkiray.meowsync.core.playback.playingIntent
import io.github.aimkiray.meowsync.feature.onboarding.popOrHome
import io.github.aimkiray.meowsync.ui.adaptive.AdaptiveWidths
import io.github.aimkiray.meowsync.ui.adaptive.centeredMaxWidth
import io.github.aimkiray.meowsync.ui.components.SuppressSheetChrome
import io.github.aimkiray.meowsync.ui.pixel.LocalPixelDecor
import io.github.aimkiray.meowsync.ui.pixel.PixelBottomSheet
import io.github.aimkiray.meowsync.ui.pixel.PixelButton
import io.github.aimkiray.meowsync.ui.pixel.PixelButtonSize
import io.github.aimkiray.meowsync.ui.pixel.PixelButtonVariant
import io.github.aimkiray.meowsync.ui.pixel.PixelColors
import io.github.aimkiray.meowsync.ui.pixel.PixelCornerShape
import io.github.aimkiray.meowsync.ui.pixel.PixelDivider
import io.github.aimkiray.meowsync.ui.pixel.PixelEmptyState
import io.github.aimkiray.meowsync.ui.pixel.PixelIconButton
import io.github.aimkiray.meowsync.ui.pixel.PixelIcons
import io.github.aimkiray.meowsync.ui.pixel.PixelLoader
import io.github.aimkiray.meowsync.ui.pixel.PixelLoaderStyle
import io.github.aimkiray.meowsync.ui.pixel.PixelMarquee
import io.github.aimkiray.meowsync.ui.pixel.PixelProgressBar
import io.github.aimkiray.meowsync.ui.pixel.PixelSnackbarHost
import io.github.aimkiray.meowsync.ui.pixel.PixelStepper
import io.github.aimkiray.meowsync.ui.pixel.PixelText
import io.github.aimkiray.meowsync.ui.pixel.PixelTypography
import io.github.aimkiray.meowsync.ui.pixel.pixelFrame
import io.github.aimkiray.meowsync.ui.pixel.rememberBlink
import io.github.aimkiray.meowsync.ui.pixel.rememberDecorPainter
import io.github.aimkiray.meowsync.ui.pixel.rememberSpinDegrees
import coil3.compose.AsyncImagePainter
import kotlin.math.abs
import kotlin.math.round
import kotlin.math.roundToInt
import kotlin.time.Clock
import kotlinx.coroutines.flow.StateFlow
import org.koin.compose.viewmodel.koinViewModel

/**
 * §13.4 lyrics 屏：逐行高亮滚动（当前行滚到视口垂直居中）、
 * 翻译/罗马音小字、`synced=false` 居中静态文本、±0.5s offset 校准（PUT /song-meta）。
 * 顶栏显示模式钮三态循环（双语→仅原文→仅译文，SettingsRepository 持久化），
 * 词内无译文/罗马音时隐藏；切换经 [visibleLines] 变换行集，lines 入键直跳重居中。
 * 行高亮数据源 = `playback.positionMs`（500ms 轮询，延迟 <<200ms 达标）。
 *
 * 用户手动滚动时暂停自动跟随 4s（避免打架），行点击跳播。
 * 路由："lyrics"。U5 NavHost 挂 `LyricsScreen(navController)`。
 *
 * §6.10 像素换皮（Finamp `lyrics_screen.dart` 对应）：
 * - 顶栏 = `pxSurface` 底 + `2dp` 下线，两行标题（曲名 marquee + 艺人 caption）；
 * - 当前行 = `pxPrimary` 字 + 左 `4dp` 实心指针块（530ms 闪烁）+
 *   `pxPrimary@10%` 行底 + 内容微缩放（graphicsLayer，不改行高——消
 *   逐行高亮行高跳变，pixel 字体不放大字号同理）；
 * - 底部 = LyricAdjustBar（offset 校准 `PixelStepper`——仅 synced 词挂载；
 *   字号 `PixelStepper`——恒挂，整词块四档样式等比缩放；28dp 单框步进器
 *   单行恒在，无宽窄分档）+ `3dp` 分段进度 + play 钮；
 * - 顶栏右端模式钮 = `PixelButton(Small, Ghost)`，label 示当前态（双语/原文/译文）；
 * - 无扫描线叠文本区（§5.15——小字文本区不叠效果层）。
 */
@OptIn(ExperimentalComposeUiApi::class)   // CMP BackHandler 实验面（原 androidx.activity BackHandler 平移）
@Composable
fun LyricsScreen(
    nav: NavController,
    vm: LyricsViewModel = koinViewModel(),
) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val playback by vm.playback.collectAsStateWithLifecycle()
    val queue by vm.queueState.collectAsStateWithLifecycle()
    val pickerState by vm.candidateState.collectAsStateWithLifecycle()
    val snackbarHost = remember { SnackbarHostState() }

    // 手选词源 pick/unbind 成败 toast（QueueScreen 同款收口）
    LaunchedEffect(vm) {
        vm.notice.collect { msg -> snackbarHost.showSnackbar(msg) }
    }

    // 系统返回键与顶栏返回同语义——pop 得动就 pop，栈空回 home
    //（防御性兜底：routeFor 不映射 lyrics，不会真作通知落地 startDestination）
    BackHandler { nav.popOrHome() }

    // v5 C-4/§0#3：在场即登记 sheet chrome 抑制令牌——player 上压 lyrics 时
    // 底槽不空裸（无歌单 TabBar/MiniPlayer 槽），队列/歌词页壁纸铺满手势区
    SuppressSheetChrome()

    // 词内无译文/罗马音时三态无义可切 → 顶栏切换钮隐藏（§13.4）
    val showModeToggle = ui.lines.any { it.translation != null || it.romaji != null }

    val pxBg = PixelColors.pxBg
    // themepack-visual-v3 §0#11/§2：`lyrics_bg` 底图（链 player_theme_lyric_bg
    // → player_theme_bg）——painter Success 才进树（无半成品空帧）
    val lyricsBg = LocalPixelDecor.current.lyricsBgPath
        ?.let { rememberDecorPainter(it) }
        ?.takeIf {
            it.state.collectAsState().value is AsyncImagePainter.State.Success
        }

    // §0#11 评审增补：镜像 PlayerScreen——壁纸满幅垫在 Scaffold 之下
    //（顶栏/内容/底栏全部区域），透明 LyricsTopBar 透出的是壁纸而非
    // pxBg 色带（旧法 Image 挂内容根 Box，顶栏区透出 containerColor
    // 色带与壁纸成水平接缝）；非 Success → Box 空 + pxBg 实底回落
    Box(Modifier.fillMaxSize()) {
        if (lyricsBg != null) {
            Image(
                painter = lyricsBg,
                contentDescription = null,   // 纯装饰底衬
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
            )
            // 染层同 PlayerScreen luma 规则：暗包 0.55 / 亮包 0.50
            //（v4 §0#4 降档仅亮包生效——暗包 0.45 时壁纸 luma>0.28 即破
            // pxText≥4.5 对比底线，回调 v3 值 0.55）
            Box(
                Modifier.fillMaxSize().background(
                    pxBg.copy(alpha = if (pxBg.luminance() < 0.35f) 0.55f else 0.50f),
                ),
            )
        }
        Scaffold(
            // §0#11：壁纸在场才透明容器透出底图；非 Success/无槽 pxBg 兜底
            containerColor = if (lyricsBg != null) Color.Transparent else PixelColors.pxBg,
            snackbarHost = { PixelSnackbarHost(snackbarHost) },
            topBar = {
                LyricsTopBar(
                    trackName = ui.trackName,
                    artistText = ui.artistText,
                    displayMode = ui.displayMode,
                    showModeToggle = showModeToggle,
                    // 手选词源入口：暂无播放空态藏钮（面板依赖 queue.current 属主）
                    showPickerEntry = queue.current != null,
                    manualBound = ui.manualBound,
                    onCycleMode = vm::cycleDisplayMode,
                    onOpenPicker = vm::openPicker,
                    // 防御性兜底：栈空回 home（routeFor 不映射 lyrics——不会真作落地页）
                    onBack = { nav.popOrHome() },
                )
            },
            bottomBar = {
                // 空队列（queue.current == null → 暂无播放空态）不挂底部播放条——无曲可控
                if (queue.current != null) {
                    // pxSurface 实底 + 2dp 顶线（QueueFooter 同口径）——调整条/迷你播放
                    // 条背后不再透出滚动歌词行。
                    // themepack-visual-v4 §0#9：壁纸在场（lyricsBg painter Success）
                    // → 透明底 + 藏两条 PixelDivider——pxSurface 实块 + 硬线会切碎
                    // 壁纸；控件浮于壁纸（染层保对比底线）。非壁纸态原样。
                    val chromeless = lyricsBg != null
                    Column(
                        Modifier.fillMaxWidth().background(
                            if (chromeless) Color.Transparent else PixelColors.pxSurface,
                        ).navigationBarsPadding(),   // v5 C-3：底栏自持 navBars，bg 覆盖手势区
                    ) {
                        if (!chromeless) {
                            PixelDivider(thickness = 2.dp)
                        }
                        // §4.10/§13.4 底部调整条：左 offset 校准组（仅 synced 词——
                        // 非同步词无时间轴可校）+ 右字号组（恒挂——纯文本词同样可调）
                        if (ui.lines.isNotEmpty()) {
                            LyricAdjustBar(
                                synced = ui.synced,
                                offsetMs = ui.offsetMs,
                                saving = ui.savingOffset,
                                failed = ui.offsetSaveFailed,
                                onAdjust = vm::adjustOffset,
                                onReset = vm::resetOffset,
                                fontScale = ui.fontScale,
                                onAdjustFontScale = vm::adjustFontScale,
                                modifier = Modifier.centeredMaxWidth(AdaptiveWidths.List),
                            )
                        }
                        if (!chromeless) {
                            PixelDivider(thickness = 1.dp)
                        }
                        // 迷你播放条：3dp 分段进度 + prev/play/next 运输行（看词时仍可控制）
                        PixelProgressBar(
                            progress = { progressFraction(playback.positionMs, playback.durationMs) },
                            height = 3.dp,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        // 迷你运输行：prev/play/next 三钮居中 + 右侧 mono「位置 / 总长」。
                        // 右格等权镜像槽兜住时间标签预算——标签超宽椭圆化截断而非叠压
                        // SkipNext（360dp+≥1h 时长场景）
                        Row(
                            modifier = Modifier
                                .centeredMaxWidth(AdaptiveWidths.List)
                                .padding(horizontal = 8.dp)
                                .fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Spacer(Modifier.weight(1f))
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(16.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                PixelIconButton(
                                    icon = PixelIcons.SkipPrevious,
                                    onClick = { vm.previous() },
                                    contentDescription = "上一首",
                                    boxed = false,
                                )
                                // P1/P3：意图位图标（缓冲期消死窗）+ 缓冲菊花——
                                // 菊花仅在「缓冲中且有播放意图」才挂，pWR=false+
                                // BUFFERING 按意图显钮不挂菊花
                                val bufferingSpinner = playback.buffering && playback.playingIntent
                                PixelIconButton(
                                    icon = when {
                                        bufferingSpinner -> PixelIcons.Loader
                                        playback.playingIntent -> PixelIcons.Pause
                                        else -> PixelIcons.Play
                                    },
                                    iconModifier = if (bufferingSpinner) {
                                        val degrees = rememberSpinDegrees()
                                        Modifier.graphicsLayer { rotationZ = degrees }
                                    } else {
                                        Modifier
                                    },
                                    onClick = { vm.togglePlayPause() },
                                    contentDescription = when {
                                        bufferingSpinner -> "缓冲中"
                                        playback.playingIntent -> "暂停"
                                        else -> "播放"
                                    },
                                    boxed = false,
                                )
                                PixelIconButton(
                                    icon = PixelIcons.SkipNext,
                                    onClick = { vm.next() },
                                    contentDescription = "下一首",
                                    boxed = false,
                                )
                            }
                            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
                                PixelText(
                                    text = lyricsTimeLabel(playback.positionMs, playback.durationMs),
                                    style = PixelTypography.mono,
                                    color = PixelColors.pxTextDim,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.padding(end = 8.dp),
                                )
                            }
                        }
                    }
                }
            },
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
        ) { padding ->
            // §13.4 显示模式过滤：行数恒不变（copy 保 timeMs/seek 语义）；行高变化
            // 经 SyncedLyrics 的 lines 入键 effect 直跳重居中（同 AI 译文 attach 路径）
            // §0#11 评审增补：壁纸 Image/染层已上移至 Scaffold 外层 Box 满幅
            // 垫底（顶栏区透出壁纸而非色带），内容区只留词面/空态分支
            val shownLines = remember(ui.lines, ui.displayMode) {
                visibleLines(ui.lines, ui.displayMode)
            }
            // 内容区统一外框（padding 自各分支上收，几何不变）。
            // v5 §0#4：顶 36dp / 底 24dp 边缘渐隐改挂词列表自身（lyricsEdgeFade：
            // Offscreen 合成 + DstIn alpha 遮罩）——v4 的 pxBg@85% 渐变带在深色
            // 壁纸上呈刺眼亮紫横幅，删除；歌词滚进顶/底缘前仍柔化湮灭，
            // pxBg 平底下 alpha 渐隐同效隐形
            Box(Modifier.padding(padding).fillMaxSize()) {
                when {
                    queue.current == null -> PixelEmptyState(
                        icon = PixelIcons.Music,
                        title = "暂无播放",
                        modifier = Modifier.fillMaxSize(),
                    )
                    ui.loading -> Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center,
                    ) { PixelLoader(label = "加载歌词") }
                    ui.lines.isEmpty() -> PixelEmptyState(
                        icon = PixelIcons.BadgeCaptions,
                        title = "暂无歌词",
                        modifier = Modifier.fillMaxSize(),
                    )
                    !ui.synced -> StaticLyrics(shownLines, ui.fontScale)
                    else -> SyncedLyrics(
                        trackId = ui.trackId,
                        lines = shownLines,
                        positionFlow = vm.lyricPositionMs,
                        offsetMs = ui.offsetMs,
                        fontScale = ui.fontScale,
                        onLineClick = vm::seekToLine,
                    )
                }
            }
        }
    }

    // 手选词源候选池面板（lyric-manual.js UI 层）——Closed 不挂载，scrim 都省；
    // pick 成功/换曲由 VM 收回 Closed 自然下屏，词面热重载走 repo bindingEvents
    if (pickerState !is LyricsViewModel.LyricPickerState.Closed) {
        LyricPickerSheet(
            state = pickerState,
            trackDurationMs = queue.current?.track?.durationMs ?: 0L,
            onPick = vm::pick,
            onUnbind = vm::unbind,
            onDismiss = vm::dismissPicker,
        )
    }
}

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
private fun LyricsTopBar(
    trackName: String,
    artistText: String,
    displayMode: String,
    showModeToggle: Boolean,
    showPickerEntry: Boolean,
    manualBound: Boolean,
    onCycleMode: () -> Unit,
    onOpenPicker: () -> Unit,
    onBack: () -> Unit,
) {
    val decorActive = LocalPixelDecor.current.lyricsBgPath != null
    Column(
        Modifier
            .fillMaxWidth()
            .background(if (decorActive) Color.Transparent else PixelColors.pxSurface)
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
                        color = PixelColors.pxTextDim,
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
 * v5 §0#4 词表边缘渐隐：顶 36dp / 底 24dp——对词列表**自身**做 alpha 渐隐
 * （替代 v4 的 pxBg@85% 叠加色带——深色壁纸上那是刺眼亮紫横幅）。
 * `CompositingStrategy.Offscreen` 把列表烘到离屏层，`BlendMode.DstIn` 用
 * 渐变矩形 alpha 乘歌词内容（透明→黑=乘 0→1）：词行滚入顶/底缘渐隐湮灭，
 * 壁纸/pxBg 底下皆自适应（遮罩不携色，零测量参与）。
 */
private fun Modifier.lyricsEdgeFade(): Modifier =
    graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
        .drawWithContent {
            drawContent()
            val topFadePx = LYRICS_EDGE_FADE_TOP.toPx()
            val bottomFadePx = LYRICS_EDGE_FADE_BOTTOM.toPx()
            // 顶缘：透明→黑（DstIn 下词行 alpha 由 0 渐升）
            drawRect(
                brush = Brush.verticalGradient(
                    0f to Color.Transparent,
                    1f to Color.Black,
                    startY = 0f,
                    endY = topFadePx,
                ),
                size = Size(size.width, topFadePx),
                blendMode = BlendMode.DstIn,
            )
            // 底缘：黑→透明（对称渐隐）
            drawRect(
                brush = Brush.verticalGradient(
                    0f to Color.Black,
                    1f to Color.Transparent,
                    startY = size.height - bottomFadePx,
                    endY = size.height,
                ),
                topLeft = Offset(0f, size.height - bottomFadePx),
                size = Size(size.width, bottomFadePx),
                blendMode = BlendMode.DstIn,
            )
        }

/** 词表顶缘渐隐带高（v5 §0#4，沿用 v4 §0#8 的 36dp 口径） */
private val LYRICS_EDGE_FADE_TOP = 36.dp
/** 词表底缘渐隐带高（对称口径 24dp） */
private val LYRICS_EDGE_FADE_BOTTOM = 24.dp

/** synced=false：纯文本行居中静态展示（timeMs=-1 哨兵不高亮不跳播；fontScale 同样生效） */
@Composable
private fun StaticLyrics(
    lines: List<LyricLine>,
    fontScale: Float,
    modifier: Modifier = Modifier,
) {
    LazyColumn(
        modifier = modifier.fillMaxSize().lyricsEdgeFade(),
        // 顶部 36dp = lyricsEdgeFade 顶缘渐隐带高（LYRICS_EDGE_FADE_TOP
        // 同口径）——非同步词首行静置时上半不恒蒙纱；其余向保 24dp
        contentPadding = PaddingValues(start = 24.dp, top = 36.dp, end = 24.dp, bottom = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        itemsIndexed(lines, key = { i, _ -> i }) { _, line ->
            PixelText(
                text = line.text,
                style = scaledLyricStyle(PixelTypography.lyric, fontScale),
                color = PixelColors.pxText,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .widthIn(max = AdaptiveWidths.Text)
                    .padding(vertical = 8.dp),
            )
        }
    }
}

/**
 * synced=true 滚动词表：
 * - `currentLine = lines.lastIndexWhere { timeMs <= pos+offsetMs }`（§13.4）
 * - 位置流在本层 collect + `derivedStateOf` 计算高亮行——8.3Hz 内插发射只失效
 *   高亮判等行，不再重组整屏
 * - 换行 → 高亮行滚到视口垂直居中（NetEase/Finamp 惯例）；`contentPadding =
 *   vertical vpH/2` 让首行/末行也能居中（替代原固定 spacer item）
 * - 列表态按曲目键控（换曲丢弃残留滚动态）；首次组合直跳落位
 * - 用户拖动列表 → 自**滚动结束**起暂停跟随 USER_SCROLL_PAUSE_MS
 */
@Composable
private fun SyncedLyrics(
    trackId: String?,
    lines: List<LyricLine>,
    positionFlow: StateFlow<Long>,
    offsetMs: Int,
    fontScale: Float,
    onLineClick: (LyricLine) -> Unit,
    modifier: Modifier = Modifier,
) {
    val listState = remember(trackId) { LazyListState() }
    val positionMs by positionFlow.collectAsStateWithLifecycle()
    // lines/offsetMs 变化须重建 derived（remember 无键会闭包住首帧参数）；
    // positionMs 经 State 读取，120ms 内插发射只重算不重排
    val currentLine by remember(lines, offsetMs) {
        derivedStateOf { currentLyricIndex(lines, positionMs, offsetMs.toLong()) }
    }

    var autoScrollSuppressedUntil by remember { mutableLongStateOf(0L) }
    var programmaticScroll by remember { mutableStateOf(false) }
    var userScrollSeen by remember { mutableStateOf(false) }
    var firstPositioned by remember(trackId) { mutableStateOf(false) }
    // 居中滚动的世代令牌：新一趟滚动取消旧协程后，旧 finally 凭 gen 失配
    // 不再清 programmaticScroll（避免把进行中的新滚动误判成用户手势）
    var scrollGeneration by remember { mutableIntStateOf(0) }
    // 上次已居中的 lines 引用：AI 译文 attach 等重建 lines（新实例）那一趟
    // 须直跳重居中——行高已变，从漂移位做动画会出现二次跳感
    var prevLines by remember(trackId) { mutableStateOf(lines) }

    // 用户手势滚动（排除程序动画）：窗口自滚动结束起计——长拖/长惯性期不恢复跟随
    LaunchedEffect(listState) {
        snapshotFlow { listState.isScrollInProgress }.collect { inProgress ->
            if (inProgress && !programmaticScroll) {
                userScrollSeen = true
            } else if (!inProgress && userScrollSeen) {
                userScrollSeen = false
                autoScrollSuppressedUntil =
                    Clock.System.now().toEpochMilliseconds() + USER_SCROLL_PAUSE_MS
            }
        }
    }

    // BoxWithConstraints 取歌词视口高 vpH(px)：LazyColumn 上下
    // contentPadding=vpH/2——首行/末行也能滚到视口中央（居中余量由 padding 提供）
    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val vpH = constraints.maxHeight
        val density = LocalDensity.current
        val vpHalf = with(density) { (vpH / 2).toDp() }
        // 冷启行高估算随字号缩放（真实行高由四档 scaledLyricStyle 决定）
        val fallbackRowPx = with(density) { (AVG_ROW_HEIGHT_DP * fontScale).dp.roundToPx() }

        // 跟随高亮行滚到视口中央：首次命中直跳（进屏即落位，无滚动残影），之后动画；
        // 用户滚动结束起 USER_SCROLL_PAUSE_MS 内不抢滚。vpH 入键——折叠屏形态切换
        // 视口变高时按新视口高重新居中；lines 入键——译文 attach 重建行列表后
        // 按新行高重居中（该趟直跳，见 prevLines）；fontScale 入键——字号变化后
        // 行高整体变化，当前行走 animate 分支平滑重居中
        LaunchedEffect(currentLine, vpH, lines, fontScale) {
            if (vpH <= 0 || currentLine < 0 ||
                Clock.System.now().toEpochMilliseconds() < autoScrollSuppressedUntil ||
                listState.isScrollInProgress
            ) {
                return@LaunchedEffect
            }
            val linesRebuilt = prevLines !== lines
            prevLines = lines
            // seek 跨行：目标距首可见行过远时直跳，不逐行滚过中间行
            val farJump = abs(currentLine - listState.firstVisibleItemIndex) > FAR_JUMP_LINES
            programmaticScroll = true
            val gen = ++scrollGeneration
            try {
                listState.centerLyricLine(
                    index = currentLine,
                    viewportH = vpH,
                    fallbackRowPx = fallbackRowPx,
                    animate = firstPositioned && !linesRebuilt && !farJump,
                )
                firstPositioned = true
            } finally {
                if (scrollGeneration == gen) programmaticScroll = false
            }
        }

        LazyColumn(
            state = listState,
            // v5 §0#4：边缘渐隐挂列表自身（DstIn alpha 遮罩，非叠加色带）
            modifier = Modifier.fillMaxSize().lyricsEdgeFade(),
            contentPadding = PaddingValues(vertical = vpHalf),
        ) {
            itemsIndexed(lines, key = { i, _ -> i }) { i, line ->
                LyricRow(
                    line = line,
                    highlighted = i == currentLine,
                    fontScale = fontScale,
                    onLineClick = onLineClick,
                )
            }
        }
    }
}

/**
 * 两阶段把第 [index] 行滚到视口垂直居中（animate/直跳共用）：
 * 1. 以估算行高发首次滚动：目标行已可见直接用其实测行高，否则取可见行均高，
 *    冷启动（无可见行）用 [fallbackRowPx]；scrollOffset 取实测
 *    `layoutInfo.beforeContentPadding` 的通用式（[centerScrollOffset]）；
 * 2. 落位后读 `layoutInfo.visibleItemsInfo` 实测 offset/size 做增量修正
 *    （[centerError]）：offset 原点 = 内容区起点（beforeContentPadding 处
 *    offset=0，非视口顶缘），行顶视口 y = beforePad + offset；
 *    scrollToItem(i, s) 落位后 offset = -s，与 scrollOffset 反向线性，故
 *    `applied += error` 单趟即精确落位；`|error| <= 8px` 收，最多两趟防
 *    奇异残差。
 */
private suspend fun LazyListState.centerLyricLine(
    index: Int,
    viewportH: Int,
    fallbackRowPx: Int,
    animate: Boolean,
) {
    if (viewportH <= 0) return
    val visible = layoutInfo.visibleItemsInfo
    val estRowPx = visible.firstOrNull { it.index == index }?.size
        ?: if (visible.isEmpty()) {
            fallbackRowPx
        } else {
            visible.sumOf { it.size } / visible.size
        }
    var applied = centerScrollOffset(estRowPx, viewportH, layoutInfo.beforeContentPadding)
    if (animate) {
        animateScrollToItem(index, applied)
    } else {
        scrollToItem(index, applied)
    }
    repeat(CENTER_FIX_PASSES) {
        // scrollToItem 不保证返回时 layoutInfo 已反映新位置（未布过时挂起等帧）——
        // 先等一帧再量，确保读到落位后的实测 offset
        withFrameNanos { }
        val info = layoutInfo.visibleItemsInfo.firstOrNull { it.index == index } ?: return
        val error = centerError(
            offset = info.offset,
            size = info.size,
            vpH = viewportH,
            beforePad = layoutInfo.beforeContentPadding,
        )
        if (abs(error) <= CENTER_FIX_THRESHOLD_PX) return
        applied += error
        scrollToItem(index, applied)
    }
}

private const val AVG_ROW_HEIGHT_DP = 96
private const val CENTER_FIX_THRESHOLD_PX = 8
private const val CENTER_FIX_PASSES = 2
private const val USER_SCROLL_PAUSE_MS = 4_000L
private const val FAR_JUMP_LINES = 10

/** §6.10 当前行强调：左 `4dp` 闪烁指针 + `pxPrimary` 字 + `@10%` 行底 + 1.04 微缩放（仅渲染层）。 */
private const val LYRIC_CURRENT_SCALE = 1.04f

@Composable
private fun LyricRow(
    line: LyricLine,
    highlighted: Boolean,
    fontScale: Float,
    onLineClick: (LyricLine) -> Unit,
) {
    val accent = PixelColors.pxPrimary
    val accentBlock = PixelColors.pxPrimary.copy(
        alpha = if (highlighted && rememberBlink()) 1f else 0.25f,
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onLineClick(line) }
            .drawBehind {
                if (highlighted) {
                    // 行底 pxPrimary@10% + 左 4dp 实心指针块
                    drawRect(accent.copy(alpha = 0.10f), size = size)
                    drawRect(
                        accentBlock,
                        size = Size(4.dp.toPx(), size.height),
                    )
                }
            }
            .padding(horizontal = 28.dp, vertical = 10.dp),
    ) {
        // 文字列限宽 640 居中（高亮行底/指针由外层 Row 画，仍通栏）
        Column(
            modifier = Modifier
                .centeredMaxWidth(AdaptiveWidths.Text)
                .scale(if (highlighted) LYRIC_CURRENT_SCALE else 1f),
        ) {
            PixelText(
                text = line.text,
                // 高亮只改色/轻缩放不改字号——消逐行高亮时的行高跳变；
                // fontScale 是用户级整词块缩放，与高亮态正交（四档同乘）
                style = scaledLyricStyle(
                    if (highlighted) PixelTypography.lyricCurrent else PixelTypography.lyric,
                    fontScale,
                ),
                color = if (highlighted) {
                    PixelColors.pxPrimary
                } else {
                    PixelColors.pxTextDim
                },
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
            line.translation?.let { trans ->
                PixelText(
                    text = trans,
                    style = scaledLyricStyle(PixelTypography.bodySm, fontScale),
                    color = if (highlighted) {
                        PixelColors.pxText
                    } else {
                        PixelColors.pxTextDim.copy(alpha = 0.7f)
                    },
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 2.dp),
                )
            }
            line.romaji?.let { roma ->
                PixelText(
                    text = roma,
                    style = scaledLyricStyle(PixelTypography.caption, fontScale),
                    color = PixelColors.pxTextDim.copy(alpha = 0.6f),
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 2.dp),
                )
            }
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
private fun LyricAdjustBar(
    synced: Boolean,
    offsetMs: Int,
    saving: Boolean,
    failed: Boolean,
    onAdjust: (Int) -> Unit,
    onReset: () -> Unit,
    fontScale: Float,
    onAdjustFontScale: (Float) -> Unit,
    modifier: Modifier = Modifier,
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
                valueColor = if (failed) PixelColors.pxError else PixelColors.pxTextDim,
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
        )
    }
}

// ── 手选词源面板（lyric-manual.js UI 层：「级联是系统判官，错配时用户是终审」）──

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
private fun LyricPickerSheet(
    state: LyricsViewModel.LyricPickerState,
    trackDurationMs: Long,
    onPick: (LyricCandidate) -> Unit,
    onUnbind: () -> Unit,
    onDismiss: () -> Unit,
) {
    PixelBottomSheet(onDismiss = onDismiss) {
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
 * 词源徽标（ArchivesTab `ProvenanceTag`/TrackRow `SourceTag` 同像素框架：
 * 1dp 同色描边 + color@12% 底 + `caption` 字）：三路外源分色——
 * lrclib=pxInfo、kugou=pxWarn、ytm=pxPrimary，未知源灰。
 */
@Composable
private fun LyricSourceTag(source: String?) {
    val color = when (source?.lowercase()) {
        "lrclib" -> PixelColors.pxInfo
        "kugou" -> PixelColors.pxWarn
        "ytm" -> PixelColors.pxPrimary
        else -> PixelColors.pxTextDim
    }
    Box(
        Modifier.pixelFrame(
            shape = PixelCornerShape(steps = 2, step = 1.dp),
            backgroundColor = color.copy(alpha = 0.12f),
            borderColor = color,
            borderWidth = 1.dp,
        ),
    ) {
        PixelText(
            text = lyricSourceLabel(source),
            style = PixelTypography.caption,
            color = color,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
        )
    }
}

// ── 居中数学（纯函数，PlayerUiLogicTest 直测）─────────────────────────────
// LazyListItemInfo.offset 原点 = 内容区起点：行顶视口 y = beforePad + offset；
// scrollToItem(i, s) 落位后 info.offset = -s。居中目标 = 行中点贴视口中点，即
// 行顶 y* = (vpH - itemH)/2 → offset* = (vpH - itemH)/2 - beforePad。

/** scrollToItem 居中偏移 s* = -offset*；contentPadding(top = vpH/2) 时退化为 itemH/2。 */
internal fun centerScrollOffset(itemH: Int, vpH: Int, beforePad: Int): Int =
    beforePad - (vpH - itemH) / 2

/**
 * 实测偏移误差 = 行顶当前视口 y − 居中目标 y。>0 行偏低，因 offset = −s 线性，
 * `scrollOffset += error` 使其减小 error → 单趟精确落位；<0 行偏高反向同理。
 */
internal fun centerError(offset: Int, size: Int, vpH: Int, beforePad: Int): Int =
    (offset + beforePad) - (vpH - size) / 2

// ── 显示模式（纯函数，LyricsDisplayModeTest 直测）─────────────────────────────

/**
 * §13.4 按显示模式变换行集（行数恒不变，`copy` 保留 `timeMs` → 点行 seek 不动）：
 * - `dual`（含未知值兜底）：原样返回——引用不变，不触发 SyncedLyrics 重居中；
 * - `original`：剥掉译文/罗马音，仅原文行；
 * - `translation`：译文顶上主行（空/缺译文回落 `text`），罗马音不显示——
 *   译文行即主行，高亮自动走 lyricCurrent/pxPrimary 配色，LyricRow 零改动。
 */
internal fun visibleLines(lines: List<LyricLine>, mode: String): List<LyricLine> =
    when (mode) {
        SettingsRepository.LYRIC_MODE_ORIGINAL -> lines.map {
            it.copy(translation = null, romaji = null)
        }

        SettingsRepository.LYRIC_MODE_TRANSLATION -> lines.map {
            it.copy(
                text = it.translation?.takeIf(String::isNotBlank) ?: it.text,
                translation = null,
                romaji = null,
            )
        }

        else -> lines
    }

/** 顶栏模式钮 label = 当前态文案（双语/原文/译文）；未知值按 dual 显示 */
internal fun lyricDisplayModeLabel(mode: String): String = when (mode) {
    SettingsRepository.LYRIC_MODE_ORIGINAL -> "原文"
    SettingsRepository.LYRIC_MODE_TRANSLATION -> "译文"
    else -> "双语"
}

// ── 字号缩放（纯函数，LyricsFontScaleTest 直测）─────────────────────────────

/**
 * §13.4 歌词字号缩放：fontSize/lineHeight 等比缩放，其余属性原样保留。
 * 整词块四档（lyric/lyricCurrent/bodySm/caption）共用——字号调整是整词块
 * 增强而非仅主行放大。
 */
internal fun scaledLyricStyle(base: TextStyle, scale: Float): TextStyle =
    base.copy(fontSize = base.fontSize * scale, lineHeight = base.lineHeight * scale)

/** 字号组 mono 值：1.0→"100%"、0.8→"80%"、1.6→"160%" */
internal fun fontScaleLabel(scale: Float): String = "${(scale * 100).roundToInt()}%"

/**
 * §13.4 字号步进：`(cur + delta)` 十分位归一（消 Float 累加尾差——0.7f+0.1f
 * 类路径保证回读对账 `==` 成立）后钳入 `LYRIC_FONT_SCALE_RANGE`。
 * `LyricsViewModel.adjustFontScale` 唯一步进入口。
 */
internal fun nextFontScale(cur: Float, delta: Float): Float =
    (round((cur + delta) * 10f) / 10f).coerceIn(SettingsRepository.LYRIC_FONT_SCALE_RANGE)

// ── 迷你运输行（纯函数，PlayerLayoutLogicTest 直测）────────────────────────

/** 歌词页迷你运输行时间：总长已知→「m:ss/m:ss」（v4 §0#9 分隔符省宽），未知→仅位置 */
internal fun lyricsTimeLabel(positionMs: Long, durationMs: Long): String =
    if (durationMs > 0L) "${formatDurationMs(positionMs)}/${formatDurationMs(durationMs)}"
    else formatDurationMs(positionMs)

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
