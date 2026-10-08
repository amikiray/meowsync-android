package app.meowsync.feature.player

import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Lyrics
import androidx.compose.material.icons.filled.MusicOff
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import app.meowsync.core.lyrics.LyricLine
import kotlinx.coroutines.flow.StateFlow

/**
 * §13.4 lyrics 屏：逐行高亮滚动（`animateScrollToItem(currentLine)`）、
 * 翻译/罗马音小字、`synced=false` 居中静态文本、±0.5s offset 校准（PUT /song-meta）。
 * 行高亮数据源 = `playback.positionMs`（500ms 轮询，延迟 <<200ms 达标）。
 *
 * 用户手动滚动时暂停自动跟随 4s（避免打架），行点击跳播。
 * 路由："lyrics"。U5 NavHost 挂 `LyricsScreen(navController)`。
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
        topBar = {
            @OptIn(ExperimentalMaterial3Api::class)
            TopAppBar(
                title = {
                    Column {
                        Text(
                            ui.trackName.ifEmpty { "歌词" },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (ui.artistText.isNotEmpty()) {
                            Text(
                                ui.artistText,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                },
                navigationIcon = {
                    IconButton(onClick = { nav.navigateUp() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
                windowInsets = WindowInsets(),
            )
        },
        bottomBar = {
            Column {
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
                // 迷你播放条：细进度 + prev/play/next（看词时仍可控制）
                LinearProgressIndicator(
                    progress = { progressFraction(playback.positionMs, playback.durationMs) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(2.dp),
                    trackColor = MaterialTheme.colorScheme.surfaceVariant,
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = { vm.togglePlayPause() }) {
                        Icon(
                            if (playback.isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                            contentDescription = if (playback.isPlaying) "暂停" else "播放",
                        )
                    }
                }
            }
        },
    ) { padding ->
        when {
            queue.current == null -> LyricsPlaceholder(
                icon = { Icon(Icons.Filled.MusicOff, null, Modifier.size(64.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant) },
                message = "暂无播放",
                modifier = Modifier.padding(padding),
            )
            ui.loading -> Box(
                modifier = Modifier
                    .padding(padding)
                    .fillMaxSize(),
                contentAlignment = Alignment.Center,
            ) { CircularProgressIndicator() }
            ui.lines.isEmpty() -> LyricsPlaceholder(
                icon = { Icon(Icons.Filled.Lyrics, null, Modifier.size(64.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant) },
                message = "暂无歌词",
                modifier = Modifier.padding(padding),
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

@Composable
private fun LyricsPlaceholder(
    icon: @Composable () -> Unit,
    message: String,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        icon()
        Spacer(Modifier.height(16.dp))
        Text(message, style = MaterialTheme.typography.titleMedium)
    }
}

/** synced=false：纯文本行居中静态展示（timeMs=-1 哨兵不高亮不跳播） */
@Composable
private fun StaticLyrics(lines: List<LyricLine>, modifier: Modifier = Modifier) {
    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        itemsIndexed(lines, key = { i, _ -> i }) { _, line ->
            Text(
                text = line.text,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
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

@Composable
private fun LyricRow(
    line: LyricLine,
    highlighted: Boolean,
    onLineClick: (LyricLine) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onLineClick(line) }
            .padding(horizontal = 28.dp, vertical = 10.dp),
    ) {
        Text(
            text = line.text,
            // 高亮只改色/字重不改字号——消逐行高亮时的行高跳变
            style = MaterialTheme.typography.bodyLarge,
            fontWeight = if (highlighted) FontWeight.Bold else null,
            color = if (highlighted) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )
        line.translation?.let { trans ->
            Text(
                text = trans,
                style = MaterialTheme.typography.bodySmall,
                color = if (highlighted) {
                    MaterialTheme.colorScheme.onSurface
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
                },
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 2.dp),
            )
        }
        line.romaji?.let { roma ->
            Text(
                text = roma,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 2.dp),
            )
        }
    }
}

/**
 * §4.10 offset 校准条：−0.5s / 当前值 / +0.5s / 复位。
 * 装在 lyrics 屏的 TopAppBar 下缘（仅 synced 时挂载在校准需求侧——UI 上移交给父组）。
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
        TextButton(
            onClick = { onAdjust(-LyricsViewModel.OFFSET_STEP_MS) },
            enabled = !saving,
            modifier = Modifier.semantics { contentDescription = "减少歌词偏移 0.5 秒" },
        ) {
            Icon(Icons.Filled.Remove, contentDescription = null, modifier = Modifier.size(14.dp))
            Spacer(Modifier.width(2.dp))
            Text("0.5s")
        }
        Spacer(Modifier.width(8.dp))
        Text(
            text = formatOffsetMs(offsetMs) + if (saving) " …" else "",
            style = MaterialTheme.typography.labelMedium,
            color = if (failed) {
                MaterialTheme.colorScheme.error
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
        )
        Spacer(Modifier.width(8.dp))
        TextButton(
            onClick = { onAdjust(LyricsViewModel.OFFSET_STEP_MS) },
            enabled = !saving,
            modifier = Modifier.semantics { contentDescription = "增加歌词偏移 0.5 秒" },
        ) {
            Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(14.dp))
            Spacer(Modifier.width(2.dp))
            Text("0.5s")
        }
        if (offsetMs != 0) {
            Spacer(Modifier.width(8.dp))
            TextButton(onClick = onReset, enabled = !saving) { Text("复位") }
        }
    }
}
