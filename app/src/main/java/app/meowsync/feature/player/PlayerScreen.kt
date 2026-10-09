package app.meowsync.feature.player

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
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
import app.meowsync.ui.pixel.PixelChip
import app.meowsync.ui.pixel.PixelColors
import app.meowsync.ui.pixel.PixelCornerShape
import app.meowsync.ui.pixel.PixelEmptyState
import app.meowsync.ui.pixel.PixelIconButton
import app.meowsync.ui.pixel.PixelIcons
import app.meowsync.ui.pixel.PixelMarquee
import app.meowsync.ui.pixel.PixelSlider
import app.meowsync.ui.pixel.PixelSnackbarHost
import app.meowsync.ui.pixel.PixelText
import app.meowsync.ui.pixel.PixelTypography
import app.meowsync.ui.pixel.pixelBorder
import app.meowsync.ui.pixel.pixelFrame
import app.meowsync.ui.pixel.pixelScanline
import app.meowsync.ui.pixel.pixelShadow
import app.meowsync.ui.pixel.rememberBayerBrush
import coil3.compose.AsyncImage
import coil3.compose.AsyncImagePainter
import coil3.compose.SubcomposeAsyncImage
import coil3.compose.SubcomposeAsyncImageContent
import coil3.request.ImageRequest
import kotlinx.coroutines.launch

/**
 * §13.4 player 屏：封面大图（十字交叉渐隐）、可拖进度条、prev/play/next 主控、
 * shuffle/loop/speed 模式控、queue/lyrics/download 副控、下拉关闭（navigateUp）。
 *
 * 路由："player"（§13.1），由 U5 NavHost 挂 `PlayerScreen(navController)`。
 * 播放错误（§8.8）经 `playback.error` → snackbar 兜底展示。
 *
 * §6.8 像素换皮（结构对齐 Finamp `player_screen.dart` / `control_area.dart` /
 * `player_buttons.dart` / `feature_chips.dart` / `player_screen_album_image.dart` /
 * `player_screen_appbar_title.dart`）：
 * - 底衬 = `blurred_player_screen_background` 的像素替代：封面 48px 小图
 *   `FilterQuality.None` 全屏放大成马赛克色块 + `pxBg@78%` 暗罩 +
 *   `pixelScanline(0.05)` + Bayer 抖动（`LocalPixelEffects.dither` 门控）；
 * - 顶栏 = 透明条（Finamp 透明 AppBar）：ghost `chevron-down` 关闭 +
 *   居中两行来源标题（`QueueItem.source.name`/`QueueState.source.name` 恒有值）；
 * - 封面 = `PixelCornerShape(steps=3)` 大切角 + 2dp 描边 + 4dp 硬投影，
 *   换曲 150ms 线性交叉淡化（§9）；
 * - 特性 chips = `feature_chips.dart` 对应位：VIP/来源/音质/倍速/已下载；
 * - 运输键 = `player_buttons.dart` 五键序：[shuffle 40][prev 56][play 72][next 56][repeat 40]；
 * - 次级行 = Finamp bottomActions：队列/歌词/下载/更多 ghost 钮 + caption 标签；
 * - D-6 保留：整列 `verticalScroll`，封面按视口高 42% 收顶（外屏 ~180dp）。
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
                                // §9 禁弹性：线性归位（原 spring 回弹为柔动，违反硬边语言）
                                dismissOffset.animateTo(0f, tween(150, easing = LinearEasing))
                            }
                        }
                    },
                    onDragCancel = {
                        scope.launch {
                            dismissOffset.animateTo(0f, tween(150, easing = LinearEasing))
                        }
                    },
                )
            }
            .graphicsLayer {
                translationY = dismissOffset.value
                alpha = (1f - dismissOffset.value / (dismissThresholdPx * 3f)).coerceIn(0.3f, 1f)
            },
    ) {
        // §6.8 马赛克底衬（垫在 Scaffold 之下，透明容器透出）
        PixelPlayerBackdrop(
            coverUrl = queue.current?.let { vm.coverUrl(it.track, BACKDROP_COVER_PX) },
        )
        Scaffold(
            snackbarHost = { PixelSnackbarHost(snackbarHost) },
            topBar = {
                PlayerTopBar(
                    sourceName = queue.source?.name ?: queue.current?.source?.name,
                    onClose = { nav.navigateUp() },
                )
            },
            containerColor = Color.Transparent,
        ) { padding ->
            val item = queue.current
            if (item == null) {
                // 无当前曲（队列空）：空态 + 返回提示
                PixelEmptyState(
                    icon = PixelIcons.Music,
                    title = "暂无播放",
                    actionLabel = "返回",
                    onAction = { nav.navigateUp() },
                    modifier = Modifier
                        .padding(padding)
                        .fillMaxSize(),
                )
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
                    onMoreClick = { showMenu = true },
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
/** 底衬马赛克源图尺寸（48px 小图放大即硬边色块，§6.8/§8） */
private const val BACKDROP_COVER_PX = 48
/** 封面视口占比上限（§6.8：外屏 ~180dp） */
private const val COVER_HEIGHT_FRACTION = 0.42f

/**
 * §6.8 底衬：封面缩到 48px 再 `FilterQuality.None` 全屏放大 → 马赛克色块；
 * 叠 `pxBg@78%` 暗罩 + `pixelScanline(0.05)` + Bayer 抖动网点（dither 开关默认关
 * 时为透明刷，零开销）。换曲 150ms `LinearEasing` 交叉淡化。
 */
@Composable
private fun PixelPlayerBackdrop(coverUrl: String?) {
    val context = LocalContext.current
    Box(Modifier.fillMaxSize()) {
        Crossfade(
            targetState = coverUrl,
            animationSpec = tween(150, easing = LinearEasing),
            label = "playerBackdrop",
        ) { url ->
            if (url == null) {
                Box(Modifier.fillMaxSize().background(PixelColors.pxSurface))
            } else {
                AsyncImage(
                    model = ImageRequest.Builder(context)
                        .data(url)
                        .size(BACKDROP_COVER_PX, BACKDROP_COVER_PX)
                        .build(),
                    contentDescription = null,   // 纯装饰底衬
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop,
                    filterQuality = FilterQuality.None,
                )
            }
        }
        // 暗罩
        Box(Modifier.fillMaxSize().background(PixelColors.pxBg.copy(alpha = 0.78f)))
        // Bayer 抖动网点（§8.3 可选；LocalPixelEffects.dither=false → Transparent）
        Box(Modifier.fillMaxSize().background(rememberBayerBrush(coverage = 0.35f, alpha = 0.08f)))
        Spacer(Modifier.matchParentSize().pixelScanline(alpha = 0.05f))
    }
}

/**
 * §6.8 顶栏（Finamp `player_screen_appbar_title.dart`）：透明条 + ghost
 * `chevron-down` 关闭；居中两行——caption「正在播放」+ `bodySm` 来源名
 * （QueueItem/QueueState.source 恒有名称，点击不导航）。
 */
@Composable
private fun PlayerTopBar(sourceName: String?, onClose: () -> Unit) {
    Box(
        Modifier
            .fillMaxWidth()
            .height(56.dp),
    ) {
        PixelIconButton(
            icon = PixelIcons.ChevronDown,
            onClick = onClose,
            contentDescription = "关闭",
            boxed = false,
            modifier = Modifier
                .align(Alignment.CenterStart)
                .padding(start = 4.dp),
        )
        Column(
            modifier = Modifier
                .align(Alignment.Center)
                .padding(horizontal = 56.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            if (sourceName.isNullOrBlank()) {
                PixelText(
                    text = "正在播放",
                    style = PixelTypography.title,
                    color = PixelColors.pxText,
                    maxLines = 1,
                )
            } else {
                PixelText(
                    text = "正在播放",
                    style = PixelTypography.caption,
                    color = PixelColors.pxTextDim,
                    maxLines = 1,
                )
                PixelMarquee(
                    text = sourceName,
                    style = PixelTypography.bodySm,
                    color = PixelColors.pxText,
                )
            }
        }
    }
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
    onMoreClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val track = item.track
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())   // D-6 保留：外屏可滚达全部控件
            .padding(horizontal = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Spacer(Modifier.height(8.dp))

        PlayerCover(trackId = track.id, coverUrl = coverUrl)

        Spacer(Modifier.height(20.dp))

        // 曲名 marquee（titleSm 街机字档）+ 艺人·专辑行
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            PixelMarquee(
                text = track.name,
                style = PixelTypography.titleSm,
                color = PixelColors.pxText,
            )
        }
        Spacer(Modifier.height(6.dp))
        PixelText(
            text = track.artistsText + (track.albumName?.let { " · $it" } ?: ""),
            style = PixelTypography.bodySm,
            color = PixelColors.pxTextDim,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )
        item.failedReason?.let { reason ->
            Spacer(Modifier.height(6.dp))
            PixelText(
                text = "播放失败：$reason",
                style = PixelTypography.caption,
                color = PixelColors.pxError,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        Spacer(Modifier.height(12.dp))

        // §6.8 特性 chips 行（Finamp feature_chips.dart）：VIP/来源/音质/倍速/已下载
        FeatureChipsRow(
            item = item,
            playback = playback,
            quality = quality,
            downloadState = downloadState,
            onQualityClick = onQualityClick,
            onSpeedClick = onSpeedClick,
        )

        Spacer(Modifier.height(16.dp))

        // §13.4 可拖进度条：拖动中本地值，松手 seekTo
        SeekBar(
            trackId = track.id,
            positionMs = playback.positionMs,
            durationMs = playback.durationMs,
            onSeek = onSeek,
        )

        Spacer(Modifier.height(8.dp))

        // §6.8 运输键（Finamp player_buttons 五键序）：
        // [shuffle 40][prev 56][play/pause 72 Filled][next 56][repeat 40]
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PixelIconButton(
                icon = PixelIcons.Shuffle,
                onClick = onToggleShuffle,
                contentDescription = "乱序",
                size = 40.dp,
                active = queue.order == PlaybackOrder.SHUFFLED,
            )
            PixelIconButton(
                icon = PixelIcons.SkipPrevious,
                onClick = onPrev,
                contentDescription = "上一首",
                size = 56.dp,
            )
            PlayTransportButton(
                isPlaying = playback.isPlaying,
                onClick = onTogglePlayPause,
            )
            PixelIconButton(
                icon = PixelIcons.SkipNext,
                onClick = onNext,
                contentDescription = "下一首",
                size = 56.dp,
            )
            PixelIconButton(
                icon = when (queue.loopMode) {
                    LoopMode.ONE -> PixelIcons.RepeatOne
                    else -> PixelIcons.Repeat
                },
                onClick = onToggleLoop,
                contentDescription = when (queue.loopMode) {
                    LoopMode.NONE -> "循环：关"
                    LoopMode.ALL -> "循环：全部"
                    LoopMode.ONE -> "循环：单曲"
                },
                size = 40.dp,
                active = queue.loopMode != LoopMode.NONE,
            )
        }

        Spacer(Modifier.height(12.dp))

        // §6.8 次级行（Finamp bottomActions）：队列/歌词/下载/更多 ghost 钮 + caption
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PlayerAction(
                icon = PixelIcons.BulletList,
                label = "队列",
                onClick = onQueueClick,
                contentDescription = "播放队列",   // 沿用原 IconButton 的 a11y 文案
            )
            PlayerAction(
                icon = PixelIcons.BadgeCaptions,
                label = "歌词",
                onClick = onLyricsClick,
            )
            when {
                isDownloading(downloadState) -> PlayerAction(
                    icon = PixelIcons.Loader,
                    label = "下载中",
                    onClick = {},
                    enabled = false,
                    iconTint = PixelColors.pxInfo,
                )
                isDownloaded(downloadState) -> PlayerAction(
                    icon = PixelIcons.Check,
                    label = "已下载",
                    onClick = onDownloadClick,
                    iconTint = PixelColors.pxPrimary,
                )
                else -> PlayerAction(
                    icon = PixelIcons.Download,
                    label = "下载",
                    onClick = onDownloadClick,
                )
            }
            PlayerAction(
                icon = PixelIcons.MoreVertical,
                label = "更多",
                onClick = onMoreClick,
            )
        }

        Spacer(Modifier.height(12.dp))
    }
}

/**
 * §6.8 大封面：`steps=3` 大切角 + `2dp` 描边 + `4dp` 硬投影，`FilterQuality.None`
 * 放大呈硬边像素；视口高度 42% 封顶（外屏 ~180dp，D-6 滚动可达其余控件）。
 * targetState 携带曲目 id+url——渐隐旧帧渲染旧封面、新帧渲染新封面。
 */
@Composable
private fun PlayerCover(trackId: String, coverUrl: String?) {
    val shape = PixelCornerShape(steps = 3, step = 2.dp)
    val coverCap = with(LocalConfiguration.current) {
        (screenHeightDp * COVER_HEIGHT_FRACTION).dp.coerceAtMost(340.dp)
    }
    Box(
        modifier = Modifier
            .widthIn(max = coverCap)
            .fillMaxWidth()
            .aspectRatio(1f)
            .pixelShadow(offset = 4.dp, color = PixelColors.pxShadow, shape = shape),
    ) {
        Crossfade(
            targetState = trackId to coverUrl,
            animationSpec = tween(150, easing = LinearEasing),
            label = "cover",
        ) { (_, frameUrl) ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clip(shape)
                    .background(PixelColors.pxSurfaceHi),
                contentAlignment = Alignment.Center,
            ) {
                if (frameUrl == null) {
                    Icon(
                        PixelIcons.Music,
                        contentDescription = null,
                        modifier = Modifier.size(72.dp),
                        tint = PixelColors.pxBorder.copy(alpha = 0.4f),
                    )
                } else {
                    SubcomposeAsyncImage(
                        model = frameUrl,
                        contentDescription = null,   // 标题文本紧邻其下，图片仅装饰
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop,
                        filterQuality = FilterQuality.None,
                    ) {
                        val state by painter.state.collectAsState()
                        if (state is AsyncImagePainter.State.Success) {
                            SubcomposeAsyncImageContent()
                        } else {
                            Icon(
                                PixelIcons.Music,
                                contentDescription = null,
                                modifier = Modifier.size(72.dp),
                                tint = PixelColors.pxBorder.copy(alpha = 0.4f),
                            )
                        }
                    }
                }
            }
        }
        // 描边盖在图边之上（盖毛刺，加载与否一致）
        Spacer(
            Modifier
                .matchParentSize()
                .pixelBorder(2.dp, PixelColors.pxBorder, shape),
        )
    }
}

/**
 * §6.8 特性 chips 行：`FlowRow` 居中可折行。VIP/来源用 caption 徽标
 *（CJK 安全，§3.2——`chip` 8sp 只配拉丁短词）；音质/倍速是可点 `PixelChip`
 *（点击开对应 sheet——行为同原 TextButton 入口）；已下载为展示态 chip。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FeatureChipsRow(
    item: QueueItem,
    playback: PlaybackUiState,
    quality: Int,
    downloadState: String?,
    onQualityClick: () -> Unit,
    onSpeedClick: () -> Unit,
) {
    val track = item.track
    // 来源标签约定：播放页 chip 位宽足，用全称（"YouTube"）；
    // 列表行徽标位紧，用短称（"YT"，见 TrackRow.SourceBadge）
    val sourceLabel = when (track.sourceKind()) {
        SourceKind.BILIBILI -> "B站"
        SourceKind.YOUTUBE -> "YouTube"
        SourceKind.QQ -> "QQ"
        SourceKind.FILE -> "本地"
        SourceKind.NETEASE -> null
    }
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (track.isVip) FeatureTag("VIP", color = PixelColors.pxWarn)
        sourceLabel?.let { FeatureTag(it, color = PixelColors.pxTextDim) }
        PixelChip(
            label = qualityLabel(quality),
            icon = PixelIcons.BadgeHd,
            onClick = onQualityClick,
        )
        PixelChip(
            label = speedLabel(playback.speed),
            icon = when {
                playback.speed < 1.0f -> PixelIcons.SpeedSlow
                playback.speed <= 1.5f -> PixelIcons.SpeedMedium
                else -> PixelIcons.SpeedFast
            },
            onClick = onSpeedClick,
        )
        if (isDownloaded(downloadState)) {
            FeatureTag("已下载", color = PixelColors.pxPrimary)
        }
    }
}

/**
 * 行内像素小牌（TrackRow SourceTag 同款）：`caption` 档保 CJK 10sp 下限
 *（§3.2——`chip` 8sp Silkscreen 只配拉丁短词，「B站/本地/已下载」会跌回系统小字）。
 */
@Composable
private fun FeatureTag(label: String, color: Color) {
    Box(
        Modifier.pixelFrame(
            shape = PixelCornerShape(steps = 2, step = 1.dp),
            backgroundColor = color.copy(alpha = 0.12f),
            borderColor = color,
            borderWidth = 1.dp,
        ),
    ) {
        PixelText(
            text = label,
            style = PixelTypography.caption,
            color = color,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
        )
    }
}

/** §5.2/§6.8 播放/暂停主键：72dp `pxPrimary` Filled 大切角块（2dp `pxOnPrimary` 描边 + 4dp 投影，按压落影）。 */
@Composable
private fun PlayTransportButton(isPlaying: Boolean, onClick: () -> Unit) {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val translatePx = with(LocalDensity.current) { 4.dp.toPx() }
    Box(
        Modifier
            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                role = Role.Button,
                onClick = onClick,
            )
            .semantics {
                contentDescription = if (isPlaying) "暂停" else "播放"
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .graphicsLayer {
                    if (pressed) {
                        translationX = translatePx
                        translationY = translatePx
                    }
                }
                .size(72.dp)
                .pixelFrame(
                    shape = PixelCornerShape(steps = 3, step = 2.dp),
                    backgroundColor = PixelColors.pxPrimary,
                    borderColor = PixelColors.pxOnPrimary,
                    borderWidth = 2.dp,
                    shadowColor = if (pressed) null else PixelColors.pxShadow,
                ),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = if (isPlaying) PixelIcons.Pause else PixelIcons.Play,
                contentDescription = null,
                tint = PixelColors.pxOnPrimary,
                modifier = Modifier.size(32.dp),
            )
        }
    }
}

/**
 * §6.8 次级动作钮：ghost 图标 + caption 标签（列整体 48dp+ 触控，单击语义
 * 合并成一个节点——a11y 朗读 = label）。
 * `iconTint` 显式传入时禁用态也用之（「下载中」进行中 `pxInfo`，§2.1）；
 * 缺省 `Unspecified` → enabled `pxText` / disabled `pxTextDim`。
 */
@Composable
private fun PlayerAction(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    iconTint: Color = Color.Unspecified,
    contentDescription: String = label,
) {
    Column(
        modifier = modifier
            .sizeIn(minWidth = 56.dp, minHeight = 48.dp)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
            )
            .semantics(mergeDescendants = true) { this.contentDescription = contentDescription }
            .padding(horizontal = 4.dp, vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = when {
                iconTint != Color.Unspecified -> iconTint
                enabled -> PixelColors.pxText
                else -> PixelColors.pxTextDim
            },
            modifier = Modifier.size(20.dp),
        )
        Spacer(Modifier.height(4.dp))
        PixelText(
            text = label,
            style = PixelTypography.caption,
            color = if (enabled) PixelColors.pxTextDim else PixelColors.pxTextDim.copy(alpha = 0.6f),
            maxLines = 1,
        )
    }
}

/** 可拖进度条 + 双端 `mono` 时间标签（拖动值按曲目键控——拖动中换曲不向新曲 seek） */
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
        // §5.8 PixelSlider：M3 Slider 底层（手势/progressSemantics 全继承），
        // thumb=10×22 切角块，track=6+2 分段像素轨
        PixelSlider(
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
        Row(Modifier.fillMaxWidth()) {
            PixelText(
                formatDurationMs(effectivePosition),
                style = PixelTypography.mono,
                color = PixelColors.pxTextDim,
            )
            Spacer(Modifier.weight(1f))
            PixelText(
                formatDurationMs(durationMs),
                style = PixelTypography.mono,
                color = PixelColors.pxTextDim,
            )
        }
    }
}
