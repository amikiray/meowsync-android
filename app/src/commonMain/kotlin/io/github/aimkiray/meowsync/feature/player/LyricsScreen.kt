package io.github.aimkiray.meowsync.feature.player

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.backhandler.BackHandler
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import androidx.navigation.compose.currentBackStackEntryAsState
import io.github.aimkiray.meowsync.ui.nav.routeBase
import io.github.aimkiray.meowsync.core.playback.PlaybackUiState
import io.github.aimkiray.meowsync.core.playback.buffering
import io.github.aimkiray.meowsync.core.playback.playingIntent
import io.github.aimkiray.meowsync.feature.onboarding.LocalNavEntryId
import io.github.aimkiray.meowsync.feature.onboarding.popOrHome
import io.github.aimkiray.meowsync.ui.adaptive.AdaptiveWidths
import io.github.aimkiray.meowsync.ui.adaptive.centeredMaxWidth
import io.github.aimkiray.meowsync.ui.components.SuppressSheetChrome
import io.github.aimkiray.meowsync.ui.ipod.isIpodChrome
import io.github.aimkiray.meowsync.ui.pixel.LocalPixelDecor
import io.github.aimkiray.meowsync.ui.pixel.PixelColors
import io.github.aimkiray.meowsync.ui.pixel.PixelDivider
import io.github.aimkiray.meowsync.ui.pixel.chromeColor
import io.github.aimkiray.meowsync.ui.pixel.PixelEmptyState
import io.github.aimkiray.meowsync.ui.pixel.PixelIconButton
import io.github.aimkiray.meowsync.ui.pixel.PixelIcons
import io.github.aimkiray.meowsync.ui.pixel.PixelLoader
import io.github.aimkiray.meowsync.ui.pixel.PixelProgressBar
import io.github.aimkiray.meowsync.ui.pixel.PixelSnackbarHost
import io.github.aimkiray.meowsync.ui.pixel.PixelText
import io.github.aimkiray.meowsync.ui.pixel.PixelTypography
import io.github.aimkiray.meowsync.ui.pixel.adaptiveDecorWash
import io.github.aimkiray.meowsync.ui.pixel.platformNavBottomPadding
import io.github.aimkiray.meowsync.ui.pixel.rememberDecorImgAvg
import io.github.aimkiray.meowsync.ui.pixel.rememberReadyDecorPainter
import io.github.aimkiray.meowsync.ui.pixel.rememberSpinDegrees
import coil3.compose.AsyncImagePainter
import org.koin.compose.viewmodel.koinViewModel

// ── §13.4 歌词屏入口（p2 拆分后仅保入口 composable + 主接线）：─────────────
// 顶栏/底栏 chrome → LyricsChrome.kt；滚动跟随引擎 → LyricsScrollEngine.kt；
// 词表渲染件 → LyricListItems.kt；手选词源面板 → LyricPickerSheet.kt；
// 纯显示逻辑 → LyricsViewLogic.kt。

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
    // iPod chrome gets the native LCD lyrics page instead of the Pixel screen;
    // the shared LyricsViewModel data layer is consumed verbatim either way.
    if (isIpodChrome()) {
        IpodLyricsPage(nav = nav, vm = vm)
        return
    }
    val ui by vm.ui.collectAsStateWithLifecycle()
    // 拆分低频控制态与高频 positionMs/bufferedMs 进度流：500ms 心跳只刷新底栏进度条与时间叶节点，不整屏重组 LyricsScreen
    val playbackState = vm.playback.collectAsStateWithLifecycle()
    val playbackControls by remember(vm) {
        vm.playback.map { it.copy(positionMs = 0L, bufferedMs = 0L) }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = vm.playback.value.copy(positionMs = 0L, bufferedMs = 0L))
    val queue by vm.queueState.collectAsStateWithLifecycle()
    val pickerState by vm.candidateState.collectAsStateWithLifecycle()
    val snackbarHost = remember { SnackbarHostState() }

    // 手选词源 pick/unbind 成败 toast（QueueScreen 同款收口）
    LaunchedEffect(vm) {
        vm.notice.collect { msg -> snackbarHost.showSnackbar(msg) }
    }

    // 系统返回键与顶栏返回同语义——栈可弹时交还 NavHost（支持预测性返回）；
    // 仅栈顶且无法 pop 时兜底回 home
    val entryId = LocalNavEntryId.current
    val currentEntry by nav.currentBackStackEntryAsState()
    val isLyricsTop = routeBase(currentEntry?.destination?.route) == "lyrics"
    val canPop = isLyricsTop && nav.previousBackStackEntry != null
    BackHandler(enabled = isLyricsTop && !canPop) { nav.popOrHome(entryId) }

    // v5 C-4/§0#3：在场即登记 sheet chrome 抑制令牌——player 上压 lyrics 时
    // 底槽不空裸（无歌单 TabBar/MiniPlayer 槽），队列/歌词页壁纸铺满手势区
    SuppressSheetChrome()

    // 词内无译文/罗马音时三态无义可切 → 顶栏切换钮隐藏（§13.4）
    val showModeToggle = remember(ui.lines) {
        ui.lines.any { it.translation != null || it.romaji != null }
    }

    val pxBg = PixelColors.pxBg
    // themepack-visual-v3 §0#11/§2：`lyrics_bg` 底图（链 player_theme_lyric_bg
    // → player_theme_bg）——painter Success 才进树（无半成品空帧）
    val lyricsBgPath = LocalPixelDecor.current.lyricsBgPath
    val lyricsBg = rememberReadyDecorPainter(lyricsBgPath)

    // themepack-lyrics 自适应染层：按 decor 图实测均值亮度解 α——亮包+暗图
    // 时 floor 0.50 亮纱把深图洗成中调、暗字亮字双杀（QQ 紫包 10006048：
    // 浅紫底深灰图，pxText 对比实算 ~2.9）。effBg=染后有效底，经 legibleRef
    // 透传给词文色地板；无图/未 Success → wash=旧规则、effBg=pxBg 零行为差。
    // 采样链独立于展示链——rememberDecorImgAvg 收路径自起 64px 软件位图
    // 解码（展示 painter 的 HARDWARE 位图重绘软件 canvas 即抛，release
    // 实机崩溃锚），不复用展示 painter、不二次订阅其 state
    val pxText = PixelColors.pxText
    val decorImgAvg = rememberDecorImgAvg(lyricsBgPath)
    val decorWash = remember(decorImgAvg, pxBg, pxText) {
        adaptiveDecorWash(decorImgAvg, pxBg, pxText)
    }
    // legibleRef 与染层展示门控对齐：染层只在 lyricsBg（展示 painter
    // Success）在场时绘制——词文色地板参考底同样只在壁纸在场时取 effBg，
    // 否则 pxBg（采样链先行 Success、展示链未就位的窗口期，参考底不致与
    // 实屏底分叉；imgAvg=null 时 effBg==pxBg 本就等价，此闸只对齐门控语义）
    val legibleRef = if (lyricsBg != null) decorWash.effBg else PixelColors.pxBg
    // 评审记录（themepack-lyrics 收口）：
    // - 高亮行色地板（LyricRow 高亮态 pxPrimary→3.0 档）向 opaque pxText
    //   收敛会弱化色相强调——当前行区别改由行底 tint+左指针块+微缩放承担，
    //   已评审接受；
    // - 坐同一有效底的 chrome 次级字（pxTextDim 槽：顶栏艺人 caption、
    //   步进器值格/禁点±格、底部时间标签）过同口径 2.4 地板——染后实算
    //   ~2.05 欠线，向 opaque pxText 微收敛逼近 QQ 原生 2.3 语义；
    //   非 decor 态（ref=pxBg）对 6048 类 dim 色同规则生效（~2.3→过 2.4
    //   微收敛），评审认可此一致性；pxText 主色槽不动。
    //   PixelProgressBar 的 pxPrimary 进度条刻意不过地板——非文字槽，
    //   收敛会改填充色观感（进度条色相=主强调语义），评审取舍记录。
    val chromeTextDim = lyricLegibleColor(
        PixelColors.pxTextDim, legibleRef, pxText.copy(alpha = 1f), 2.4f,
    )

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
            // 染层同 PlayerScreen 口径改自适应求解（floor 仍=旧 luma 规则：
            // 暗包 0.55 / 亮包 0.50；亮包+暗图时按图亮度升 α 至有效底达标，
            // 暗包不弱化 floor、cap 0.88 保纹理——themepack-lyrics）
            Box(
                Modifier.fillMaxSize().background(decorWash.washColor),
            )
        }
        Scaffold(
            // §0#11：壁纸在场才透明容器透出底图；非 Success/无槽 pxBg 兜底
            containerColor = if (lyricsBg != null) {
                Color.Transparent
            } else {
                chromeColor(PixelColors.pxBg)
            },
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
                    onBack = { nav.popOrHome(entryId) },
                    dimColor = chromeTextDim,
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
                        ).platformNavBottomPadding(),   // v5 C-3：底栏自持 navBars（iOS 截顶），bg 覆盖手势区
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
                                dimColor = chromeTextDim,
                            )
                        }
                        if (!chromeless) {
                            PixelDivider(thickness = 1.dp)
                        }
                        // 迷你播放条：3dp 分段进度 + prev/play/next 运输行（看词时仍可控制）。
                        // 进度条在绘制期读取 playbackState.value，零组合开销
                        PixelProgressBar(
                            progress = {
                                val p = playbackState.value
                                progressFraction(progressOwnerPosition(p, ui.queueId), p.durationMs)
                            },
                            height = 3.dp,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Spacer(Modifier.height(8.dp))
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
                                val bufferingSpinner = playbackControls.buffering && playbackControls.playingIntent
                                PixelIconButton(
                                    icon = when {
                                        bufferingSpinner -> PixelIcons.Loader
                                        playbackControls.playingIntent -> PixelIcons.Pause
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
                                        playbackControls.playingIntent -> "暂停"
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
                                LyricsTimeLabel(
                                    playbackState = playbackState,
                                    ownerQueueId = ui.queueId,
                                    color = chromeTextDim,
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
                    !ui.synced -> StaticLyrics(
                        shownLines,
                        ui.fontScale,
                        legibleRef = legibleRef,
                    )
                    else -> {
                        // R7-01：`ui` 是 `by collectAsStateWithLifecycle()` 委托
                        // 属性——lambda 内读 `ui.queueId` 在**点击时刻**求值
                        // 取到新帧（残行携 B 戳+B 偏移过校验寻 B）。本帧非委托
                        // 快照实例：行数据/属主戳/点击回调同源——残行旧 lambda
                        // 闭包持旧实例 → 携旧条目戳+旧偏移（命令内不回读 _ui），
                        // QM 锁内变异点校验拒动新条目；null 属主 fail-closed
                        val uiState = ui
                        val onLineClick = remember(uiState.queueId, uiState.offsetMs) {
                            vm.lyricLineClick(uiState)
                        }
                        SyncedLyrics(
                            trackId = uiState.trackId,
                            lines = shownLines,
                            positionFlow = vm.lyricPositionMs,
                            linesOwnerQueueId = uiState.queueId,
                            offsetMs = uiState.offsetMs,
                            fontScale = uiState.fontScale,
                            onLineClick = onLineClick,
                            legibleRef = legibleRef,
                        )
                    }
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

@Composable
private fun LyricsTimeLabel(
    playbackState: State<PlaybackUiState>,
    ownerQueueId: Long?,
    color: Color,
    modifier: Modifier = Modifier,
) {
    val p = playbackState.value
    PixelText(
        text = lyricsTimeLabel(progressOwnerPosition(p, ownerQueueId), p.durationMs),
        style = PixelTypography.mono,
        color = color,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier,
    )
}
