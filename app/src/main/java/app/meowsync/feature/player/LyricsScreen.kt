package app.meowsync.feature.player

import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import app.meowsync.core.lyrics.LyricLine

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
    val lyricPos by vm.lyricPositionMs.collectAsStateWithLifecycle()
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
                lines = ui.lines,
                positionMs = lyricPos,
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
 * - 换行 → `animateScrollToItem`；顶部插 spacer 让首行也能滚到视觉中心
 * - 用户拖动列表 → 暂停跟随 USER_SCROLL_PAUSE_MS
 */
@Composable
private fun SyncedLyrics(
    lines: List<LyricLine>,
    positionMs: Long,
    offsetMs: Int,
    onLineClick: (LyricLine) -> Unit,
    modifier: Modifier = Modifier,
) {
    val listState = rememberLazyListState()
    val currentLine = currentLyricIndex(lines, positionMs, offsetMs.toLong())

    var autoScrollSuppressedUntil by remember { mutableLongStateOf(0L) }
    var programmaticScroll by remember { mutableStateOf(false) }

    // 用户手势滚动（排除程序动画）→ 暂停自动跟随
    LaunchedEffect(listState.isScrollInProgress) {
        if (listState.isScrollInProgress && !programmaticScroll) {
            autoScrollSuppressedUntil =
                System.currentTimeMillis() + USER_SCROLL_PAUSE_MS
        }
    }

    LaunchedEffect(currentLine) {
        if (currentLine >= 0 &&
            System.currentTimeMillis() >= autoScrollSuppressedUntil &&
            !listState.isScrollInProgress
        ) {
            programmaticScroll = true
            try {
                listState.animateScrollToItem(currentLine + TOP_SPACER_ITEMS)
            } finally {
                programmaticScroll = false
            }
        }
    }

    LazyColumn(state = listState, modifier = modifier.fillMaxSize()) {
        item(key = "top_spacer") { Spacer(Modifier.height(TOP_SPACER_HEIGHT_DP.dp)) }
        itemsIndexed(lines, key = { i, _ -> i }) { i, line ->
            LyricRow(
                line = line,
                highlighted = i == currentLine,
                onClick = { onLineClick(line) },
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
    onClick: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 28.dp, vertical = 10.dp),
    ) {
        Text(
            text = line.text,
            style = if (highlighted) {
                MaterialTheme.typography.titleLarge
            } else {
                MaterialTheme.typography.bodyLarge
            },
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
