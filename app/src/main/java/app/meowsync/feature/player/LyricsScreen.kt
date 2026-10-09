package app.meowsync.feature.player

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import app.meowsync.core.lyrics.LyricLine
import app.meowsync.ui.pixel.PixelButton
import app.meowsync.ui.pixel.PixelButtonSize
import app.meowsync.ui.pixel.PixelButtonVariant
import app.meowsync.ui.pixel.PixelColors
import app.meowsync.ui.pixel.PixelDivider
import app.meowsync.ui.pixel.PixelEmptyState
import app.meowsync.ui.pixel.PixelIconButton
import app.meowsync.ui.pixel.PixelIcons
import app.meowsync.ui.pixel.PixelLoader
import app.meowsync.ui.pixel.PixelMarquee
import app.meowsync.ui.pixel.PixelProgressBar
import app.meowsync.ui.pixel.PixelText
import app.meowsync.ui.pixel.PixelTypography
import app.meowsync.ui.pixel.rememberBlink
import kotlinx.coroutines.flow.StateFlow

/**
 * §13.4 lyrics 屏：逐行高亮滚动（`animateScrollToItem(currentLine)`）、
 * 翻译/罗马音小字、`synced=false` 居中静态文本、±0.5s offset 校准（PUT /song-meta）。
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
 * - 底部 = OffsetBar（PixelButton Small + mono 值）+ `3dp` 分段进度 + play 钮；
 * - 无扫描线叠文本区（§5.15——小字文本区不叠效果层）。
 */
@Composable
fun LyricsScreen(
    nav: NavController,
    vm: LyricsViewModel = hiltViewModel(),
) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val playback by vm.playback.collectAsStateWithLifecycle()
    val queue by vm.queueState.collectAsStateWithLifecycle()

    Scaffold(
        containerColor = PixelColors.pxBg,
        topBar = {
            LyricsTopBar(
                trackName = ui.trackName,
                artistText = ui.artistText,
                onBack = { nav.navigateUp() },
            )
        },
        bottomBar = {
            // 空队列（queue.current == null → 暂无播放空态）不挂底部播放条——无曲可控
            if (queue.current != null) {
                Column(Modifier.fillMaxWidth()) {
                    // §4.10 ±0.5s 校准（仅 synced 词——非同步词无时间轴可校）
                    if (ui.synced && ui.lines.isNotEmpty()) {
                        OffsetBar(
                            offsetMs = ui.offsetMs,
                            saving = ui.savingOffset,
                            failed = ui.offsetSaveFailed,
                            onAdjust = vm::adjustOffset,
                            onReset = vm::resetOffset,
                        )
                    }
                    PixelDivider(thickness = 1.dp)
                    // 迷你播放条：3dp 分段进度 + play/pause（看词时仍可控制）
                    PixelProgressBar(
                        progress = { progressFraction(playback.positionMs, playback.durationMs) },
                        height = 3.dp,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 8.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        PixelIconButton(
                            icon = if (playback.isPlaying) PixelIcons.Pause else PixelIcons.Play,
                            onClick = { vm.togglePlayPause() },
                            contentDescription = if (playback.isPlaying) "暂停" else "播放",
                            boxed = false,
                        )
                    }
                }
            }
        },
    ) { padding ->
        when {
            queue.current == null -> PixelEmptyState(
                icon = PixelIcons.Music,
                title = "暂无播放",
                modifier = Modifier
                    .padding(padding)
                    .fillMaxSize(),
            )
            ui.loading -> Box(
                modifier = Modifier
                    .padding(padding)
                    .fillMaxSize(),
                contentAlignment = Alignment.Center,
            ) { PixelLoader(label = "加载歌词") }
            ui.lines.isEmpty() -> PixelEmptyState(
                icon = PixelIcons.BadgeCaptions,
                title = "暂无歌词",
                modifier = Modifier
                    .padding(padding)
                    .fillMaxSize(),
            )
            !ui.synced -> StaticLyrics(ui.lines, Modifier.padding(padding))
            else -> SyncedLyrics(
                trackId = ui.trackId,
                lines = ui.lines,
                positionFlow = vm.lyricPositionMs,
                offsetMs = ui.offsetMs,
                onLineClick = vm::seekToLine,
                modifier = Modifier.padding(padding),
            )
        }
    }
}

/**
 * 像素顶栏：`pxSurface` 底 + `2dp` 底边线（同 `PixelTopBar` 外壳），
 * 标题区两行——曲名（title 档单行）+ 艺人（caption `pxTextDim`）。
 */
@Composable
private fun LyricsTopBar(
    trackName: String,
    artistText: String,
    onBack: () -> Unit,
) {
    Column(Modifier.fillMaxWidth().background(PixelColors.pxSurface)) {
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
                    PixelText(
                        text = artistText,
                        style = PixelTypography.caption,
                        color = PixelColors.pxTextDim,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        PixelDivider(thickness = 2.dp)
    }
}

/** synced=false：纯文本行居中静态展示（timeMs=-1 哨兵不高亮不跳播） */
@Composable
private fun StaticLyrics(lines: List<LyricLine>, modifier: Modifier = Modifier) {
    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        itemsIndexed(lines, key = { i, _ -> i }) { _, line ->
            PixelText(
                text = line.text,
                style = PixelTypography.lyric,
                color = PixelColors.pxText,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(vertical = 8.dp),
            )
        }
    }
}

/**
 * synced=true 滚动词表：
 * - `currentLine = lines.lastIndexWhere { timeMs <= pos+offsetMs }`（§13.4）
 * - 位置流在本层 collect + `derivedStateOf` 计算高亮行——8.3Hz 内插发射只失效
 *   高亮判等行，不再重组整屏
 * - 换行 → `animateScrollToItem`；顶部插 spacer 让首行也能滚到视觉中心
 * - 列表态按曲目键控（换曲丢弃残留滚动态）；首次组合 `scrollToItem` 直跳
 * - 用户拖动列表 → 自**滚动结束**起暂停跟随 USER_SCROLL_PAUSE_MS
 */
@Composable
private fun SyncedLyrics(
    trackId: String?,
    lines: List<LyricLine>,
    positionFlow: StateFlow<Long>,
    offsetMs: Int,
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

    // 用户手势滚动（排除程序动画）：窗口自滚动结束起计——长拖/长惯性期不恢复跟随
    LaunchedEffect(listState) {
        snapshotFlow { listState.isScrollInProgress }.collect { inProgress ->
            if (inProgress && !programmaticScroll) {
                userScrollSeen = true
            } else if (!inProgress && userScrollSeen) {
                userScrollSeen = false
                autoScrollSuppressedUntil =
                    System.currentTimeMillis() + USER_SCROLL_PAUSE_MS
            }
        }
    }

    // 跟随高亮行滚动：首次命中 `scrollToItem` 直跳（进屏即落位，无滚动残影），
    // 之后 `animateScrollToItem`；用户滚动结束起 USER_SCROLL_PAUSE_MS 内不抢滚
    LaunchedEffect(currentLine) {
        if (currentLine < 0 ||
            System.currentTimeMillis() < autoScrollSuppressedUntil ||
            listState.isScrollInProgress
        ) {
            return@LaunchedEffect
        }
        programmaticScroll = true
        try {
            if (firstPositioned) {
                listState.animateScrollToItem(currentLine + TOP_SPACER_ITEMS)
            } else {
                listState.scrollToItem(currentLine + TOP_SPACER_ITEMS)
                firstPositioned = true
            }
        } finally {
            programmaticScroll = false
        }
    }

    LazyColumn(state = listState, modifier = modifier.fillMaxSize()) {
        item(key = "top_spacer") { Spacer(Modifier.height(TOP_SPACER_HEIGHT_DP.dp)) }
        itemsIndexed(lines, key = { i, _ -> i }) { i, line ->
            LyricRow(
                line = line,
                highlighted = i == currentLine,
                onLineClick = onLineClick,
            )
        }
        item(key = "bottom_spacer") { Spacer(Modifier.height(BOTTOM_SPACER_HEIGHT_DP.dp)) }
    }
}

private const val TOP_SPACER_ITEMS = 1
private const val TOP_SPACER_HEIGHT_DP = 160
private const val BOTTOM_SPACER_HEIGHT_DP = 240
private const val USER_SCROLL_PAUSE_MS = 4_000L

/** §6.10 当前行强调：左 `4dp` 闪烁指针 + `pxPrimary` 字 + `@10%` 行底 + 1.04 微缩放（仅渲染层）。 */
private const val LYRIC_CURRENT_SCALE = 1.04f

@Composable
private fun LyricRow(
    line: LyricLine,
    highlighted: Boolean,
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
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .scale(if (highlighted) LYRIC_CURRENT_SCALE else 1f),
        ) {
            PixelText(
                text = line.text,
                // 高亮只改色/轻缩放不改字号——消逐行高亮时的行高跳变
                style = if (highlighted) PixelTypography.lyricCurrent else PixelTypography.lyric,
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
                    style = PixelTypography.bodySm,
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
                    style = PixelTypography.caption,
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
 * §4.10/§6.10 offset 校准条：`PixelButton(Small, Outline)` ±0.5s + `mono` 值
 * + Ghost 复位（原 semantics 文案逐字保留——「减少/增加歌词偏移 0.5 秒」）。
 */
@Composable
fun OffsetBar(
    offsetMs: Int,
    saving: Boolean,
    failed: Boolean,
    onAdjust: (Int) -> Unit,
    onReset: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        PixelButton(
            label = "-0.5s",
            onClick = { onAdjust(-LyricsViewModel.OFFSET_STEP_MS) },
            size = PixelButtonSize.Small,
            variant = PixelButtonVariant.Outline,
            enabled = !saving,
            contentDescription = "减少歌词偏移 0.5 秒",
        )
        Spacer(Modifier.width(8.dp))
        PixelText(
            text = formatOffsetMs(offsetMs) + if (saving) " …" else "",
            style = PixelTypography.mono,
            color = if (failed) {
                PixelColors.pxError
            } else {
                PixelColors.pxTextDim
            },
        )
        Spacer(Modifier.width(8.dp))
        PixelButton(
            label = "+0.5s",
            onClick = { onAdjust(LyricsViewModel.OFFSET_STEP_MS) },
            size = PixelButtonSize.Small,
            variant = PixelButtonVariant.Outline,
            enabled = !saving,
            contentDescription = "增加歌词偏移 0.5 秒",
        )
        if (offsetMs != 0) {
            Spacer(Modifier.width(8.dp))
            PixelButton(
                label = "复位",
                onClick = onReset,
                size = PixelButtonSize.Small,
                variant = PixelButtonVariant.Ghost,
                enabled = !saving,
            )
        }
    }
}
