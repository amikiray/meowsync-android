package app.meowsync.feature.player

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Lyrics
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.MusicOff
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.RepeatOne
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import app.meowsync.core.playback.LoopMode
import app.meowsync.core.playback.PlaybackOrder
import app.meowsync.core.playback.PlaybackUiState
import app.meowsync.core.playback.QueueItem
import app.meowsync.core.playback.QueueState
import app.meowsync.core.util.SourceKind
import app.meowsync.core.util.sourceKind
import coil3.compose.AsyncImagePainter
import coil3.compose.SubcomposeAsyncImage
import coil3.compose.SubcomposeAsyncImageContent
import kotlinx.coroutines.launch

/**
 * §13.4 player 屏：封面大图（十字交叉渐隐）、可拖进度条、prev/play/next 主控、
 * shuffle/loop/speed 模式控、queue/lyrics/download 副控、下拉关闭（navigateUp）。
 *
 * 路由："player"（§13.1），由 U5 NavHost 挂 `PlayerScreen(navController)`。
 * 播放错误（§8.8）经 `playback.error` → snackbar 兜底展示。
 */
@Composable
fun PlayerScreen(
    nav: NavController,
    vm: PlayerViewModel = hiltViewModel(),
) {
    val queue by vm.queueState.collectAsStateWithLifecycle()
    val playback by vm.playback.collectAsStateWithLifecycle()
    val quality by vm.audioQuality.collectAsStateWithLifecycle()
    val downloadStates by vm.downloadStates.collectAsStateWithLifecycle()
    val snackbarHost = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    // §8.8 播放错误统一出口在 AppScaffold（全局 snackbar + clearError 双清源），
    // 本屏不再本地消费——消双弹
    LaunchedEffect(vm) {
        vm.notice.collect { msg -> snackbarHost.showSnackbar(msg) }
    }

    // 下拉关闭手势：全屏内容上拖出位移，过阈值 → navigateUp，否则回弹
    val dismissOffset = remember { Animatable(0f) }
    val dismissThresholdPx = with(LocalDensity.current) { DISMISS_THRESHOLD_DP.dp.toPx() }

    var showSpeedSheet by remember { mutableStateOf(false) }
    var showQualitySheet by remember { mutableStateOf(false) }
    var showMenu by remember { mutableStateOf(false) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .pointerInput(Unit) {
                detectVerticalDragGestures(
                    onVerticalDrag = { change, dragAmount ->
                        change.consume()
                        scope.launch {
                            dismissOffset.snapTo((dismissOffset.value + dragAmount).coerceAtLeast(0f))
                        }
                    },
                    onDragEnd = {
                        scope.launch {
                            if (dismissOffset.value > dismissThresholdPx) {
                                nav.navigateUp()
                            } else {
                                dismissOffset.animateTo(0f, spring())
                            }
                        }
                    },
                    onDragCancel = { scope.launch { dismissOffset.animateTo(0f, spring()) } },
                )
            }
            .graphicsLayer {
                translationY = dismissOffset.value
                alpha = (1f - dismissOffset.value / (dismissThresholdPx * 3f)).coerceIn(0.3f, 1f)
            },
    ) {
        Scaffold(
            snackbarHost = { SnackbarHost(snackbarHost) },
            topBar = {
                PlayerTopBar(
                    onClose = { nav.navigateUp() },
                    onMenu = { showMenu = true },
                )
            },
            containerColor = MaterialTheme.colorScheme.surface,
        ) { padding ->
            val item = queue.current
            if (item == null) {
                // 无当前曲（队列空）：空态 + 返回提示
                Column(
                    modifier = Modifier
                        .padding(padding)
                        .fillMaxSize(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Icon(
                        Icons.Filled.MusicOff,
                        contentDescription = null,
                        modifier = Modifier.size(64.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(16.dp))
                    Text("暂无播放", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(8.dp))
                    TextButton(onClick = { nav.navigateUp() }) { Text("返回") }
                }
            } else {
                PlayerContent(
                    item = item,
                    playback = playback,
                    queue = queue,
                    quality = quality,
                    downloadState = downloadStates[item.track.id],
                    coverUrl = vm.coverUrl(item.track, PLAYER_COVER_PX),
                    onTogglePlayPause = vm::togglePlayPause,
                    onPrev = vm::previous,
                    onNext = vm::next,
                    onSeek = vm::seekTo,
                    onToggleShuffle = vm::toggleShuffle,
                    onToggleLoop = vm::toggleLoop,
                    onSpeedClick = { showSpeedSheet = true },
                    onQualityClick = { showQualitySheet = true },
                    onQueueClick = { nav.navigate("queue") { launchSingleTop = true } },
                    onLyricsClick = { nav.navigate("lyrics") { launchSingleTop = true } },
                    onDownloadClick = { vm.download(item.track) },
                    modifier = Modifier.padding(padding),
                )
            }
        }
    }

    if (showSpeedSheet) {
        SpeedSheet(
            current = playback.speed,
            onSelect = vm::setSpeed,
            onDismiss = { showSpeedSheet = false },
        )
    }
    if (showQualitySheet) {
        QualitySheet(
            currentBr = quality,
            onSelect = vm::setAudioQuality,
            onDismiss = { showQualitySheet = false },
        )
    }
    if (showMenu) {
        queue.current?.track?.let { track ->
            TrackMenuSheet(
                track = track,
                isCurrent = true,
                onPlayNext = { vm.addNext(track) },
                onAddToQueue = { vm.addToQueue(track) },
                onDownload = { vm.download(track) },
                onRemove = null,
                onDismiss = { showMenu = false },
            )
        }
    }
}

private const val DISMISS_THRESHOLD_DP = 160
private const val PLAYER_COVER_PX = 720

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PlayerTopBar(onClose: () -> Unit, onMenu: () -> Unit) {
    TopAppBar(
        title = { Text("正在播放") },
        navigationIcon = {
            IconButton(onClick = onClose) {
                Icon(Icons.Filled.KeyboardArrowDown, contentDescription = "关闭")
            }
        },
        actions = {
            IconButton(onClick = onMenu) {
                Icon(Icons.Filled.MoreVert, contentDescription = "更多")
            }
        },
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = MaterialTheme.colorScheme.surface,
        ),
        windowInsets = WindowInsets(),
    )
}

@Composable
private fun PlayerContent(
    item: QueueItem,
    playback: PlaybackUiState,
    queue: QueueState,
    quality: Int,
    downloadState: String?,
    coverUrl: String?,
    onTogglePlayPause: () -> Unit,
    onPrev: () -> Unit,
    onNext: () -> Unit,
    onSeek: (Long) -> Unit,
    onToggleShuffle: () -> Unit,
    onToggleLoop: () -> Unit,
    onSpeedClick: () -> Unit,
    onQualityClick: () -> Unit,
    onQueueClick: () -> Unit,
    onLyricsClick: () -> Unit,
    onDownloadClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val track = item.track
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Spacer(Modifier.height(8.dp))

        // §13.4 封面大图（十字交叉渐隐换曲）——targetState 携带曲目 id+url，
        // 渐隐旧帧渲染旧封面、新帧渲染新封面（lambda 读外层 coverUrl 会两帧同图）
        Crossfade(targetState = track.id to coverUrl, label = "cover") { (_, frameUrl) ->
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(1f)
                    .clip(RoundedCornerShape(16.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant),
                contentAlignment = Alignment.Center,
            ) {
                if (frameUrl == null) {
                    Icon(
                        Icons.Filled.MusicNote,
                        contentDescription = null,
                        modifier = Modifier.size(96.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    SubcomposeAsyncImage(
                        model = frameUrl,
                        contentDescription = null,   // 标题文本紧邻其下，图片仅装饰
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop,
                    ) {
                        val state by painter.state.collectAsState()
                        if (state is AsyncImagePainter.State.Success) {
                            SubcomposeAsyncImageContent()
                        } else {
                            Icon(
                                Icons.Filled.MusicNote,
                                contentDescription = null,
                                modifier = Modifier.size(96.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(24.dp))

        // 标题 / 艺人 / 专辑 + 来源徽标 + 失败归因
        Text(
            text = track.name,
            style = MaterialTheme.typography.headlineSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(4.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = track.artistsText + (track.albumName?.let { " · $it" } ?: ""),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            if (track.isVip) SourceBadge("VIP")
            when (track.sourceKind()) {
                SourceKind.BILIBILI -> SourceBadge("B站")
                SourceKind.YOUTUBE -> SourceBadge("YouTube")
                SourceKind.QQ -> SourceBadge("QQ")
                SourceKind.FILE -> SourceBadge("本地")
                SourceKind.NETEASE -> Unit
            }
        }
        item.failedReason?.let { reason ->
            Spacer(Modifier.height(4.dp))
            Text(
                text = "播放失败：$reason",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }

        Spacer(Modifier.height(16.dp))

        // §13.4 可拖进度条：拖动中本地值，松手 seekTo
        SeekBar(
            trackId = track.id,
            positionMs = playback.positionMs,
            durationMs = playback.durationMs,
            onSeek = onSeek,
        )

        Spacer(Modifier.height(8.dp))

        // 主控：prev / play / next（§17.6 链路对齐 QueueManager.skipByOffset 语义）
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onPrev, modifier = Modifier.size(64.dp)) {
                Icon(
                    Icons.Filled.SkipPrevious,
                    contentDescription = "上一首",
                    modifier = Modifier.size(40.dp),
                )
            }
            FilledIconButton(
                onClick = onTogglePlayPause,
                modifier = Modifier.size(72.dp),
                colors = IconButtonDefaults.filledIconButtonColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                ),
            ) {
                Icon(
                    if (playback.isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                    contentDescription = if (playback.isPlaying) "暂停" else "播放",
                    modifier = Modifier.size(44.dp),
                )
            }
            IconButton(onClick = onNext, modifier = Modifier.size(64.dp)) {
                Icon(
                    Icons.Filled.SkipNext,
                    contentDescription = "下一首",
                    modifier = Modifier.size(40.dp),
                )
            }
        }

        Spacer(Modifier.height(12.dp))

        // 模式控：shuffle / loop / speed / quality
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val activeTint = MaterialTheme.colorScheme.primary
            val idleTint = MaterialTheme.colorScheme.onSurfaceVariant
            IconButton(onClick = onToggleShuffle) {
                Icon(
                    Icons.Filled.Shuffle,
                    contentDescription = "乱序",
                    tint = if (queue.order == PlaybackOrder.SHUFFLED) activeTint else idleTint,
                )
            }
            IconButton(onClick = onToggleLoop) {
                Icon(
                    when (queue.loopMode) {
                        LoopMode.ONE -> Icons.Filled.RepeatOne
                        else -> Icons.Filled.Repeat
                    },
                    contentDescription = when (queue.loopMode) {
                        LoopMode.NONE -> "循环：关"
                        LoopMode.ALL -> "循环：全部"
                        LoopMode.ONE -> "循环：单曲"
                    },
                    tint = if (queue.loopMode == LoopMode.NONE) idleTint else activeTint,
                )
            }
            TextButton(onClick = onSpeedClick) {
                Icon(
                    Icons.Filled.Speed,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.size(4.dp))
                Text(speedLabel(playback.speed))
            }
            TextButton(onClick = onQualityClick) {
                Text(qualityLabel(quality))
            }
        }

        Spacer(Modifier.height(4.dp))

        // 副控：queue / lyrics / download（§13.4）
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onQueueClick) {
                Icon(Icons.AutoMirrored.Filled.QueueMusic, contentDescription = "播放队列")
            }
            IconButton(onClick = onLyricsClick) {
                Icon(Icons.Filled.Lyrics, contentDescription = "歌词")
            }
            IconButton(onClick = onDownloadClick, enabled = !isDownloading(downloadState)) {
                when {
                    isDownloading(downloadState) ->
                        CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                    isDownloaded(downloadState) ->
                        Icon(
                            Icons.Filled.DownloadDone,
                            contentDescription = "已下载",
                            tint = MaterialTheme.colorScheme.primary,
                        )
                    else ->
                        Icon(Icons.Filled.Download, contentDescription = "下载")
                }
            }
        }

        // 队列来源（"来自歌单 xx"，§9.1 source）
        queue.source?.let { src ->
            Spacer(Modifier.height(4.dp))
            Text(
                text = "来自${src.name}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
        Spacer(Modifier.height(12.dp))
    }
}

@Composable
private fun SourceBadge(label: String) {
    Surface(
        modifier = Modifier.padding(start = 6.dp),
        shape = RoundedCornerShape(4.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp),
        )
    }
}

/** 可拖进度条 + 双端时间标签（拖动值按曲目键控——拖动中换曲不向新曲 seek） */
@Composable
private fun SeekBar(
    trackId: String,
    positionMs: Long,
    durationMs: Long,
    onSeek: (Long) -> Unit,
) {
    var dragValue by remember(trackId) { mutableFloatStateOf(Float.NaN) }
    val dragging = !dragValue.isNaN()
    val effectivePosition = if (dragging) {
        (dragValue * durationMs).toLong()
    } else {
        positionMs
    }

    Column(Modifier.fillMaxWidth()) {
        Box(Modifier.fillMaxWidth()) {
            Slider(
                value = progressFraction(effectivePosition, durationMs),
                onValueChange = { dragValue = it },
                onValueChangeFinished = {
                    // 键控重置后松手：dragValue 已归 NaN → 不 seek（防换曲瞬态拖值误写）
                    if (dragging) onSeek((dragValue * durationMs).toLong())
                    dragValue = Float.NaN
                },
                enabled = durationMs > 0,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        Row(Modifier.fillMaxWidth()) {
            Text(
                formatDurationMs(effectivePosition),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.weight(1f))
            Text(
                formatDurationMs(durationMs),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
