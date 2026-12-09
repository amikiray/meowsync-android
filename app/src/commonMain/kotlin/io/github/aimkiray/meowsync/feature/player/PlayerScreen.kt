package io.github.aimkiray.meowsync.feature.player

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedContentScope
import androidx.compose.animation.Crossfade
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredHeight
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.backhandler.BackHandler
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import androidx.navigation.compose.currentBackStackEntryAsState
import io.github.aimkiray.meowsync.core.data.DownloadState
import io.github.aimkiray.meowsync.core.data.SettingsRepository
import io.github.aimkiray.meowsync.core.playback.LoopMode
import io.github.aimkiray.meowsync.core.playback.PlaybackOrder
import io.github.aimkiray.meowsync.core.model.Track
import io.github.aimkiray.meowsync.core.playback.PlaybackUiState
import io.github.aimkiray.meowsync.core.playback.buffering
import io.github.aimkiray.meowsync.core.playback.playingIntent
import io.github.aimkiray.meowsync.core.playback.QueueItem
import io.github.aimkiray.meowsync.core.playback.QueueState
import io.github.aimkiray.meowsync.core.util.SourceKind
import io.github.aimkiray.meowsync.core.util.sourceKind
import io.github.aimkiray.meowsync.feature.onboarding.LocalNavEntryId
import io.github.aimkiray.meowsync.feature.onboarding.popOrHome
import io.github.aimkiray.meowsync.feature.settings.shortQualityLabel
import io.github.aimkiray.meowsync.ui.adaptive.AdaptiveWidths
import io.github.aimkiray.meowsync.ui.components.AddToPlaylistSheet
import io.github.aimkiray.meowsync.ui.components.PixelTag
import io.github.aimkiray.meowsync.ui.components.SuppressSheetChrome
import io.github.aimkiray.meowsync.ui.components.TrackCover
import io.github.aimkiray.meowsync.ui.components.TrackMenuSheet
import io.github.aimkiray.meowsync.ui.components.trackCoverUrls
import io.github.aimkiray.meowsync.ui.ipod.IPOD_REFLECTION_HEIGHT_FRACTION
import io.github.aimkiray.meowsync.ui.ipod.IpodControlLane
import io.github.aimkiray.meowsync.ui.ipod.IpodCssEase
import io.github.aimkiray.meowsync.ui.ipod.IpodIcons
import io.github.aimkiray.meowsync.ui.ipod.IpodLcdOverlay
import io.github.aimkiray.meowsync.ui.ipod.IpodMenuTarget
import io.github.aimkiray.meowsync.ui.ipod.IpodMenuTree
import io.github.aimkiray.meowsync.ui.ipod.IpodNowPlayingAction
import io.github.aimkiray.meowsync.ui.ipod.IpodNowPlayingRotationOwner
import io.github.aimkiray.meowsync.ui.ipod.IpodOverflowText
import io.github.aimkiray.meowsync.ui.ipod.IpodProgressRow
import io.github.aimkiray.meowsync.ui.ipod.IpodRawMenuTarget
import io.github.aimkiray.meowsync.ui.ipod.IpodReflectedCover
import io.github.aimkiray.meowsync.ui.ipod.IpodSettingsRow
import io.github.aimkiray.meowsync.ui.ipod.IpodStatusBar
import io.github.aimkiray.meowsync.ui.ipod.IpodText
import io.github.aimkiray.meowsync.ui.ipod.IpodTypography
import io.github.aimkiray.meowsync.ui.ipod.IpodNowPlayingControlLanes
import io.github.aimkiray.meowsync.ui.ipod.rememberIpodCoverPainter
import io.github.aimkiray.meowsync.ui.ipod.rememberIpodCoverSourcePx
import io.github.aimkiray.meowsync.ui.ipod.rememberIpodNowPlayingControlState
import io.github.aimkiray.meowsync.ui.ipod.LocalIpodColors
import io.github.aimkiray.meowsync.ui.ipod.LocalIpodDestinationActive
import io.github.aimkiray.meowsync.ui.ipod.LocalIpodPlaying
import io.github.aimkiray.meowsync.ui.ipod.ipodFitCoverInMax
import io.github.aimkiray.meowsync.ui.ipod.ipodMenuStepDelta
import io.github.aimkiray.meowsync.ui.ipod.ipodNowPlayingActionItems
import io.github.aimkiray.meowsync.ui.ipod.ipodNowPlayingRotationOwner
import io.github.aimkiray.meowsync.ui.ipod.ipodProgressFraction
import io.github.aimkiray.meowsync.ui.ipod.isIpodChrome
import io.github.aimkiray.meowsync.ui.ipod.jumpToSelectedIfHidden
import io.github.aimkiray.meowsync.ui.ipod.preserveSelection
import io.github.aimkiray.meowsync.ui.ipod.rememberLiveSelectionIndex
import io.github.aimkiray.meowsync.ui.ipod.wheelLocalBackOverlay
import io.github.aimkiray.meowsync.ui.pixel.PixelListItem
import io.github.aimkiray.meowsync.ui.pixel.PixelTopBar
import io.github.aimkiray.meowsync.ui.components.coverRequestPx
import io.github.aimkiray.meowsync.ui.nav.routeBase
import io.github.aimkiray.meowsync.ui.pixel.DecorWash
import io.github.aimkiray.meowsync.ui.pixel.LocalPixelDecor
import io.github.aimkiray.meowsync.ui.pixel.LocalPixelEffects
import io.github.aimkiray.meowsync.ui.pixel.PixelChip
import io.github.aimkiray.meowsync.ui.pixel.PixelColors
import io.github.aimkiray.meowsync.ui.pixel.PixelCornerShape
import io.github.aimkiray.meowsync.ui.pixel.PixelDialog
import io.github.aimkiray.meowsync.ui.pixel.PixelEmptyState
import io.github.aimkiray.meowsync.ui.pixel.PixelIconButton
import io.github.aimkiray.meowsync.ui.pixel.PixelIcons
import io.github.aimkiray.meowsync.ui.pixel.PixelLine
import io.github.aimkiray.meowsync.ui.pixel.PixelMarquee
import io.github.aimkiray.meowsync.ui.pixel.PixelSlider
import io.github.aimkiray.meowsync.ui.pixel.PixelSnackbarHost
import io.github.aimkiray.meowsync.ui.pixel.PixelText
import io.github.aimkiray.meowsync.ui.pixel.PixelTypography
import io.github.aimkiray.meowsync.ui.pixel.adaptiveDecorWash
import io.github.aimkiray.meowsync.ui.pixel.pixelBorder
import io.github.aimkiray.meowsync.ui.pixel.pixelFrame
import io.github.aimkiray.meowsync.ui.pixel.pixelScanline
import io.github.aimkiray.meowsync.ui.pixel.pixelShadow
import io.github.aimkiray.meowsync.ui.pixel.platformNavBottomInsets
import io.github.aimkiray.meowsync.ui.pixel.rememberBayerBrush
import io.github.aimkiray.meowsync.ui.pixel.rememberDecorImgAvg
import io.github.aimkiray.meowsync.ui.pixel.rememberDecorPainter
import io.github.aimkiray.meowsync.ui.pixel.rememberSpinDegrees
import coil3.compose.AsyncImage
import coil3.compose.AsyncImagePainter
import coil3.compose.LocalPlatformContext
import coil3.compose.SubcomposeAsyncImage
import coil3.compose.SubcomposeAsyncImageContent
import coil3.request.ImageRequest
import io.github.aimkiray.meowsync.generated.resources.Res
import io.github.aimkiray.meowsync.generated.resources.ipod_default_cover
import org.jetbrains.compose.resources.painterResource
import kotlin.math.abs
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.koin.compose.viewmodel.koinViewModel

/**
 * §13.4 player 屏：封面大图（十字交叉渐隐）、可拖进度条、prev/play/next 主控、
 * shuffle/loop/speed 模式控、queue/lyrics/download 副控、下拉关闭（过阈值或快甩松手
 * → pop 转场自冻结位接续滑出，popOrHome 栈空兜底回 home；内容区滚到顶时下拉由
 * nestedScroll 接管，overscroll 收层 = Spotify 同款）。
 *
 * 路由："player"（§13.1），由 U5 NavHost 挂 `PlayerScreen(navController)`。
 * 播放错误（§8.8）经 `playback.error` → snackbar 兜底展示；曲名下另挂持久
 * 错误带——failedReason（曲级，pxError）/playback.error（流级，pxWarn）共槽（DEF-04）。
 *
 * §6.8 像素换皮（结构对齐 Finamp `player_screen.dart` / `control_area.dart` /
 * `player_buttons.dart` / `feature_chips.dart` / `player_screen_album_image.dart` /
 * `player_screen_appbar_title.dart`）：
 * - 底衬 = `blurred_player_screen_background` 的像素替代：封面 48px 小图
 *   `FilterQuality.None` 全屏放大成马赛克色块 + `pxBg@78%` 暗罩 +
 *   `pixelScanline(0.05)` + Bayer 抖动（`LocalPixelEffects.dither` 门控）；
 * - 顶栏 = 透明条（Finamp 透明 AppBar）：ghost `chevron-down` 关闭；
 * - 封面 = `PixelCornerShape(steps=3)` 大切角 + 2dp 描边 + 4dp 硬投影，
 *   换曲 150ms 线性交叉淡化（§9）；
 * - 特性 chips = `feature_chips.dart` 对应位：VIP/来源/音质/倍速
 *   （已下载态见下方操作行，不重复出 chip）；
 * - 运输键 = `player_buttons.dart` 五键序：[shuffle 40][prev 52][play 68][next 52][repeat 40]
 *   （v5 §0#7：48+52+68+52+48=268 ≤ 276.3dp 窄机内容列，SpaceEvenly 回正值）；
 * - 次级行 = Finamp bottomActions：队列/歌词/下载/更多 ghost 钮 + caption 标签，
 *   移出滚动列钉于内容区底缘（超高内容时恒在屏、不参与滚动）；
 * - D-6 保留：内容列 `verticalScroll`（钉底行在列外），封面按视口高 42% 收顶（外屏 ~180dp）。
 */
@OptIn(ExperimentalComposeUiApi::class)   // CMP BackHandler 实验面（原 androidx.activity BackHandler 平移）
@Composable
fun AnimatedContentScope.PlayerScreen(
    nav: NavController,
    vm: PlayerViewModel = koinViewModel(),
) {
    // 仅退场转场运行期（pop 滑出 / 被前推保层）冻结几何；进场/静置态跟随实测
    val exiting = transition.let { it.isRunning && it.targetState == EnterExitState.PostExit }

    val queue by vm.queueState.collectAsStateWithLifecycle()
    val playback by vm.playback.collectAsStateWithLifecycle()
    val quality by vm.audioQuality.collectAsStateWithLifecycle()
    val downloadStates by vm.downloadStates.collectAsStateWithLifecycle()
    val snackbarHost = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    // unlock-manual §6.4 换源面板：本屏自持 SourcePickerViewModel
    //（koinViewModel() per-entry——与 mini/queue 入口非共享实例）
    val sourceVm: SourcePickerViewModel = koinViewModel()
    val sourcePickerState by sourceVm.pickerState.collectAsStateWithLifecycle()

    // 在场即抑制底部 chrome（含退场动画全程——本组合在 AnimatedContent 里活到
    // 转场最后一帧才 dispose）：NavHost 容器高在退出期间恒定，退场层与马赛克
    // 底衬不因容器骤缩被居中残差位移/重采样；dispose 沿即转场结束沿，chrome
    // 恰于层消失帧后以 expand+fade 回归（令牌所有权见 SuppressSheetChrome）
    SuppressSheetChrome()

    // §8.8 播放错误统一出口在 AppScaffold（全局 snackbar + clearError 双清源），
    // 本屏不再本地消费——消双弹
    LaunchedEffect(vm) {
        vm.notice.collect { msg -> snackbarHost.showSnackbar(msg) }
    }
    // 换源面板成败提示走本屏 snackbar 管线（与 vm.notice 同槽共栈）
    LaunchedEffect(sourceVm) {
        sourceVm.notice.collect { msg -> snackbarHost.showSnackbar(msg) }
    }

    // 通知落地单栈（player 可作 startDestination）上系统返回键与屏内关闭
    // 同语义——pop 得动就 pop，栈空回 home 而非 finish 退壳。
    // 栈可弹时交还系统/NavHost 返回链（触发 player popExitTransition 下滑出层；
    // API34+ 且 enableOnBackInvokedCallback 开启时还有预测性返回手指跟踪），
    // 仅栈空兜底才拦截走 navigate-home。
    val entryId = LocalNavEntryId.current
    val currentEntry by nav.currentBackStackEntryAsState()
    val isPlayerTop = routeBase(currentEntry?.destination?.route) == "player"
    val canPop = isPlayerTop && nav.previousBackStackEntry != null
    BackHandler(enabled = isPlayerTop && !canPop) { nav.popOrHome(entryId) }

    val ipodLcd = isIpodChrome()

    // 下拉关闭手势（仅 Pixel 全屏播放页；iPod 固定 LCD 内禁用以免误触关闭播放页）
    val dismissOffset = remember { Animatable(0f) }
    val dismissThresholdPx = with(LocalDensity.current) { DISMISS_THRESHOLD_DP.dp.toPx() }
    var dismissDispatched by remember { mutableStateOf(false) }
    LaunchedEffect(isPlayerTop) {
        if (isPlayerTop) dismissDispatched = false
    }
    fun dispatchDismissOnce() {
        if (!dismissDispatched) {
            dismissDispatched = true
            nav.popOrHome(entryId)
        }
    }

    // 内容列 verticalScroll 先赢 touch slop：滚到顶后剩余的向下增量（available.y>0）
    // 沿嵌套滚动链上交，父层吃成 dismissOffset；上推时 onPreScroll 先收回已拉出的
    // dismissOffset；松手仅在已有下拉位移时才允许 fling-dismiss
    val nestedScrollConnection = remember(dismissThresholdPx) {
        object : NestedScrollConnection {
            override fun onPreScroll(
                available: Offset,
                source: NestedScrollSource,
            ): Offset {
                if (available.y < 0f && source == NestedScrollSource.UserInput && dismissOffset.value > 0f) {
                    val next = (dismissOffset.value + available.y).coerceAtLeast(0f)
                    val consumedY = next - dismissOffset.value
                    scope.launch { dismissOffset.snapTo(next) }
                    return Offset(0f, consumedY)
                }
                return Offset.Zero
            }

            override fun onPostScroll(
                consumed: Offset,
                available: Offset,
                source: NestedScrollSource,
            ): Offset {
                if (available.y > 0f && source == NestedScrollSource.UserInput) {
                    scope.launch { dismissOffset.snapTo(dismissOffset.value + available.y) }
                    return Offset(0f, available.y)
                }
                return Offset.Zero
            }

            override suspend fun onPostFling(
                consumed: Velocity,
                available: Velocity,
            ): Velocity {
                if (dismissOffset.value > dismissThresholdPx ||
                    (dismissOffset.value > 0f && available.y > FLING_DISMISS_VELOCITY)
                ) {
                    dispatchDismissOnce()
                } else if (dismissOffset.value > 0f) {
                    dismissOffset.animateTo(0f, tween(150, easing = LinearEasing))
                }
                return Velocity.Zero
            }
        }
    }

    var showSpeedSheet by remember { mutableStateOf(false) }
    var showQualitySheet by remember { mutableStateOf(false) }
    var menuTrack by remember { mutableStateOf<Track?>(null) }
    // download-refresh §5.4：sheet「删除已下载」确认候选
    var deleteTrackCandidate by remember { mutableStateOf<Track?>(null) }
    // 候选规格 B §E：「添加到歌单」picker 候选 + 目标曲（恒当前曲——菜单只出当前曲入口）
    val addablePlaylists by vm.addablePlaylists.collectAsStateWithLifecycle()
    var addToPlaylistTarget by remember { mutableStateOf<Track?>(null) }

    // iPod center-long owns a local options child. Hoisting the open bit lets the
    // LCD status bar switch to 选项 while the fixed Now Playing layout remains unchanged.
    var ipodActionsOpen by remember { mutableStateOf(false) }
    LaunchedEffect(queue.current?.queueId) {
        ipodActionsOpen = false
    }
    val playerOverlayOpen = showSpeedSheet || showQualitySheet || menuTrack != null ||
        deleteTrackCandidate != null || addToPlaylistTarget != null ||
        sourcePickerState !is SourcePickerViewModel.SourcePickerState.Closed

    fun dismissPlayerOverlay() {
        when {
            deleteTrackCandidate != null -> deleteTrackCandidate = null
            addToPlaylistTarget != null -> addToPlaylistTarget = null
            sourcePickerState !is SourcePickerViewModel.SourcePickerState.Closed -> {
                val busy = (sourcePickerState as? SourcePickerViewModel.SourcePickerState.Ready)?.busy == true
                if (!busy) sourceVm.dismiss()
            }
            menuTrack != null -> menuTrack = null
            showQualitySheet -> showQualitySheet = false
            showSpeedSheet -> showSpeedSheet = false
        }
    }

    // pop 时容器 snap 收缩（底栏重现缩高、Expanded NavRail 缩宽），整层仍按冻结
    // 前尺寸绘制：底衬 Crop 不重采样、内层布局零感知、sheet 全身下滑盖过重现的
    // MiniPlayer/TabBar/NavRail——顶/右缘锚定（镜像列内 wrapContent 先例），
    // 底/左越界滑出屏外。几何取 rememberSettledViewport：仅本 entry 退场转场
    // 运行期冻结，进场/静置/配置变更跟随实测自愈——旧 remember(config键) 首测
    // 闩死在配置重组时先于新测量求值 → 闩旧值永不愈合（平板旋转封面出窗实症）。
    // 注：主防线已上移至 LocalSheetChromeSuppressed（chrome 延迟到 sheet dispose
    // 才回归 → pop 期间容器不再收缩）；本冻结改作 belt-and-suspenders，兜住
    // 其余尺寸骤变源（回归窗口内的新转场等）。
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val (sheetWidth, sheetHeight) = rememberSettledViewport(exiting, maxWidth, maxHeight)
        val dismissGestureModifier = if (ipodLcd) {
            Modifier
        } else {
            Modifier
                .nestedScroll(nestedScrollConnection)
                .pointerInput(dismissThresholdPx) {
                    val velocityTracker = VelocityTracker()
                    detectVerticalDragGestures(
                        onDragStart = { startOffset ->
                            velocityTracker.resetTracking()
                            velocityTracker.addPosition(
                                platformUptimeMillis(),
                                startOffset,
                            )
                        },
                        onVerticalDrag = { change, dragAmount ->
                            change.consume()
                            velocityTracker.addPosition(change.uptimeMillis, change.position)
                            scope.launch {
                                dismissOffset.snapTo((dismissOffset.value + dragAmount).coerceAtLeast(0f))
                            }
                        },
                        onDragEnd = {
                            val velocity = velocityTracker.calculateVelocity().y
                            scope.launch {
                                // 位移过半阈值或已有下拉位移且快甩均关层；
                                // 松手→pop 转场接续滑出，非瞬切
                                if (dismissOffset.value > dismissThresholdPx ||
                                    (dismissOffset.value > 0f && velocity > FLING_DISMISS_VELOCITY)
                                ) {
                                    dispatchDismissOnce()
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
                }
        }
        Box(
            modifier = Modifier
                .wrapContentWidth(Alignment.End, unbounded = true)
                .requiredWidth(sheetWidth)
                .wrapContentHeight(Alignment.Top, unbounded = true)
                .requiredHeight(sheetHeight)
                .then(dismissGestureModifier),
        ) {
            // §6.8 马赛克底衬（垫在 Scaffold 之下，透明容器透出）
            val playerWash = if (ipodLcd) {
                null
            } else {
                PixelPlayerBackdrop(
                    coverUrl = queue.current?.let { vm.coverUrl(it.track, BACKDROP_COVER_PX) },
                )
            }
            // chrome 次级字地板与 LyricsScreen 同口径（themepack-lyrics 收口）：
            // 参考底 = 壁纸在场（playerBg painter Success）时的染后 effBg，
            // 否则 pxBg——cover 马赛克分支自带 0.78 pxBg 暗罩底衬，按非 decor
            // 态参考。pxTextDim 槽（顶栏来源、艺人·专辑、FeatureTag、seek 双端
            // 标签、次级行 caption）minRatio 2.4、toward=opaque pxText——染后
            // 实算 ~2.05 欠线，向主文色微收敛逼近 QQ 原生 2.3 语义；非 decor
            // 态对 6048 类 dim 色同规则微收敛（评审认可一致性）。
            // pxText 主色槽（曲名 5.0 已达）不动
            val legibleRef = playerWash?.effBg ?: PixelColors.pxBg
            val chromeTextDim = if (ipodLcd) {
                LocalIpodColors.current.textSecondary
            } else {
                lyricLegibleColor(
                    PixelColors.pxTextDim, legibleRef, PixelColors.pxText.copy(alpha = 1f), 2.4f,
                )
            }
            Scaffold(
                // v5 C-3 补遗：本层 contentWindowInsets 已把 snackbar 抬过手势区，
                // 先消费 navigationBars → host 内 navigationBarsPadding 量到 0 不双垫
                snackbarHost = {
                    PixelSnackbarHost(
                        snackbarHost,
                        modifier = Modifier.consumeWindowInsets(WindowInsets.navigationBars),
                    )
                },
                topBar = {
                    PlayerTopBar(
                        onClose = { nav.popOrHome(entryId) },
                        sourceName = queue.source?.name,
                        dimColor = chromeTextDim,
                        ipodActionsOpen = ipodActionsOpen,
                    )
                },
                containerColor = if (ipodLcd) LocalIpodColors.current.background else Color.Transparent,
                // v5 C-3：内层 Scaffold 自持 navigationBars——内容列坐上手势区上缘，
                // 外层马赛克底衬仍全出血铺满手势区（壳层已常驻 0-inset，C-1）。
                // iOS 底边截顶（PixelInsets 收口）——底操作行不再被 34pt 手势区顶高
                contentWindowInsets = platformNavBottomInsets(),
            ) { padding ->
                val item = queue.current
                if (item == null) {
                    // 无当前曲（队列空）：空态 + 返回提示
                    PixelEmptyState(
                        icon = PixelIcons.Music,
                        title = "暂无播放",
                        actionLabel = "返回",
                        onAction = { nav.popOrHome(entryId) },
                        modifier = Modifier
                            .padding(padding)
                            .fillMaxSize(),
                    )
                } else {
                    PlayerContent(
                        exiting = exiting,
                        wheelEnabled = isPlayerTop,
                        dimColor = chromeTextDim,
                        data = PlayerContentData(
                            item = item,
                            playback = playback,
                            queue = queue,
                            quality = quality,
                            downloadState = downloadStates[item.track.id],
                            coverUrlsForSize = { px -> vm.coverUrls(item.track, px) },
                        ),
                        transport = PlayerTransportCallbacks(
                            onTogglePlayPause = vm::togglePlayPause,
                            onPrev = vm::previous,
                            onNext = vm::next,
                            onSeek = { pos, qid -> vm.seekTo(pos, qid) },
                            onVolumeChange = vm::setVolume,
                            onToggleShuffle = vm::toggleShuffle,
                            onToggleLoop = vm::toggleLoop,
                        ),
                        actions = PlayerActionCallbacks(
                            onSpeedClick = { showSpeedSheet = true },
                            onQualityClick = { showQualitySheet = true },
                            onQueueClick = { nav.navigate("queue") { launchSingleTop = true } },
                            onLyricsClick = { nav.navigate("lyrics") { launchSingleTop = true } },
                            onDownloadClick = { vm.download(item.track) },
                            // 已下载为终态：点击跳下载管理页而非重走下载入队
                            onDownloadedClick = { nav.navigate("downloads") },
                            onMoreClick = { menuTrack = item.track },
                        ),
                        ipodActionsOpen = ipodActionsOpen,
                        onIpodActionsOpenChange = { ipodActionsOpen = it },
                        ipodOverlayOpen = playerOverlayOpen,
                        onDismissIpodOverlay = { dismissPlayerOverlay() },
                        modifier = Modifier.padding(padding),
                    )
                }
            }
        }
    }

    if (showSpeedSheet) {
        if (isIpodChrome()) {
            IpodSpeedOverlay(
                current = playback.speed,
                onSelect = vm::setSpeed,
                onDismiss = { showSpeedSheet = false },
            )
        } else {
            SpeedSheet(
                current = playback.speed,
                onSelect = vm::setSpeed,
                onDismiss = { showSpeedSheet = false },
            )
        }
    }
    if (showQualitySheet) {
        if (isIpodChrome()) {
            IpodQualityOverlay(
                currentBr = quality,
                onSelect = vm::setAudioQuality,
                onDismiss = { showQualitySheet = false },
            )
        } else {
            QualitySheet(
                currentBr = quality,
                onSelect = vm::setAudioQuality,
                onDismiss = { showQualitySheet = false },
            )
        }
    }
    menuTrack?.let { track ->
        TrackMenuSheet(
            track = track,
            isCurrent = queue.current?.track?.id == track.id,
            onPlayNext = { vm.addNext(track) },
            onAddToQueue = { vm.addToQueue(track) },
            onDownload = { vm.download(track) },
            onRemove = null,
            onDismiss = { menuTrack = null },
            onSwitchSource = { sourceVm.openPicker(track) },
            downloadState = downloadStates[track.id],
            onDeleteDownload = { deleteTrackCandidate = track },
            onAddToPlaylist = { addToPlaylistTarget = track },
        )
    }

    // 「添加到歌单」picker：菜单点击已置本态 + dismiss TrackMenuSheet；
    // 行选 = vm.addToPlaylist 写路径（notice 经本屏 snackbar），sheet 行点即关惯例
    addToPlaylistTarget?.let { t ->
        AddToPlaylistSheet(
            playlists = addablePlaylists,
            onPick = { vm.addToPlaylist(t, it.playlistId) },
            onDismiss = { addToPlaylistTarget = null },
        )
    }

    // TrackMenuSheet「删除已下载」单曲轻确认（PlaylistScreen 同惯例——
    // sheet 行点击已 dismiss + 置本态，确认落 vm.deleteTrackDownload）
    deleteTrackCandidate?.let { t ->
        PixelDialog(
            title = "删除下载任务",
            text = "将删除「${t.name}」的下载任务与已下载文件，确定继续？",
            icon = PixelIcons.WarningDiamond,
            confirmLabel = "删除",
            onConfirm = {
                vm.deleteTrackDownload(t)
                deleteTrackCandidate = null
            },
            confirmDestructive = true,
            dismissLabel = "取消",
            onDismiss = { deleteTrackCandidate = null },
        )
    }

    // 换源面板挂载点：非 Closed 即挂（Loading/Ready 都在壳内分态渲染；
    // busy 期关窗闸收在 sheet 内部 onDismiss 包装）
    if (sourcePickerState !is SourcePickerViewModel.SourcePickerState.Closed) {
        SourcePickerSheet(
            state = sourcePickerState,
            coverUrl = sourceVm::candidateCoverUrl,
            onQueryChange = sourceVm::updateQuery,
            onSearch = sourceVm::submitKeyword,
            onRestoreDefault = sourceVm::restoreDefault,
            onPick = sourceVm::pick,
            onBindDirect = sourceVm::bindDirect,
            onUnbind = sourceVm::unbind,
            onRetry = sourceVm::retry,
            onDismiss = sourceVm::dismiss,
        )
    }
}

private const val DISMISS_THRESHOLD_DP = 160
/** 甩动解散速度下限（px/s）：低幅度快甩也能关层，Spotify 同款 fling 语义 */
private const val FLING_DISMISS_VELOCITY = 1200f
/** 底衬马赛克源图尺寸（48px 小图放大即硬边色块，§6.8/§8） */
private const val BACKDROP_COVER_PX = 48
/** 封面视口占比上限（§6.8：外屏 ~180dp） */
private const val COVER_HEIGHT_FRACTION = 0.42f

/**
 * 封面外固定内容总高（coverSize = 视口高 − 本值 − FAILED_REASON_DP?）。分项：
 * Spacer 8+20+6+12+16+8+24=94；title 曲名行 24（`PixelTypography.title`
 * lineHeight 24sp）+ bodySm 艺人行 16（行高 16sp）；
 * chips 行 48（PixelChip 可点态 sizeIn minHeight=48）；SeekBar 62（M3 Slider
 * minInteractive≈48 + mono 时间行 14）；运输行 68（PlayTransportButton 68，
 * v5 §0#7 收钮）；
 * 操作行 48（PlayerAction sizeIn minHeight=48）。合计 360 取 368（+8 余量：
 * 宁封面略小也不溢出——溢出会回到滚动顶出底栏的旧症）。
 *
 * 钉底改版口径：操作行已移出滚动列（行 48 + 上垫 4 + 下垫 16 ≈ 68 改由屏底
 * 固定承担），列内尾垫换 12→24——列内固定项实计 316 + 钉底 68 ≈ 384，与本值
 * 相抵后视口最多多估 ~16dp，小于列内尾垫 24，差额由尾垫/既有 verticalScroll
 * 吸收，公式不动。
 */
private val FIXED_CONTENT_DP = 368.dp

/** 错误带条件行（failedReason/playback.error 共槽）占高：Spacer 6 + caption 单行 14 */
private val FAILED_REASON_DP = 20.dp

/** 封面边长下限：触底后超出部分交给 verticalScroll 兜底（D-6，折叠外屏等极小视口） */
private val MIN_COVER_DP = 128.dp

/** 内容列水平内边距（两侧对称；coverCap 内宽上限 = maxWidth − 本值×2） */
private val CONTENT_H_PADDING = 28.dp

/** 内容列宽上限：视口 ≤ 本值时等效占满，超限时列收窄居中（平板）；coverCap 同用本值 */
private val CONTENT_MAX_WIDTH_DP = AdaptiveWidths.Player

/** 横屏双栏触发宽（裁决稿 §D1） */
private val TWO_PANE_MIN_WIDTH = 700.dp
/** 双栏右栏宽上限 */
private val TWO_PANE_RIGHT_MAX = 480.dp
/** 双栏左栏封面四周留白合计 */
private val TWO_PANE_COVER_MARGIN = 48.dp

/** 横屏双栏判定（JVM 直测）：宽 > 高 且 宽 ≥ 700dp。 */
internal fun isPlayerTwoPane(maxWidth: Dp, maxHeight: Dp): Boolean =
    maxWidth > maxHeight && maxWidth >= TWO_PANE_MIN_WIDTH

/**
 * 双栏右栏紧凑阈值：常规布局装下全部滚动内容所需最小内容高 ≈ 滚内容 292
 * （8sp+info46+12sp+chips48+16sp+SeekBar62+8sp+运输68+24sp——v5 §0#7 收钮）
 * + 钉底次级行 68 + 错误带余量 20 = 380，阈值仍取 384 作保守上界。
 * 低于此值必有控件被卷出滚窗（U-LAYOUT2：Flip 外屏
 * 横屏 ~200dp 内容高 → 滚窗仅 ~131dp，SeekBar 裁剩 4px、运输行整组出窗），
 * 改紧凑布局把运输组钉底恒在屏。
 */
private val TWO_PANE_COMPACT_MAX_HEIGHT = 384.dp

/** 双栏右栏紧凑判定（JVM 直测）：内容高 < 384dp → 运输组钉底、信息区让位滚动。 */
internal fun isPlayerTwoPaneCompact(contentHeight: Dp): Boolean =
    contentHeight < TWO_PANE_COMPACT_MAX_HEIGHT

/**
 * 双栏封面边长 = min(maxHeight − 48, 左栏宽 − 48)，左栏宽 = maxWidth − min(maxWidth, 480)
 * （右栏 widthIn(max=480).fillMaxWidth() 作 Row 非 weight 子项先量，恒取 min(余宽, 480)）。下限 0。
 */
internal fun twoPaneCoverSize(maxWidth: Dp, maxHeight: Dp): Dp {
    val leftWidth = maxWidth - minOf(maxWidth, TWO_PANE_RIGHT_MAX)
    return minOf(maxHeight - TWO_PANE_COVER_MARGIN, leftWidth - TWO_PANE_COVER_MARGIN)
        .coerceAtLeast(0.dp)
}

/**
 * 视口几何「退场冻结」：exiting（本 entry 退场转场运行中——pop 滑出 / 被前推
 * 保层）时钉住最近一次实测约束，chrome 重现/NavRail 左插等容器骤变下布局不跳变；
 * 其余状态（进场/静置/配置变更）每轮跟随实测 maxWidth/maxHeight，转场结束沿即
 * 自愈——替代旧 remember(config键) 首测闩死（配置重组先于新测量求值 → 闩旧值
 * 永不愈合，平板旋转封面出窗实症）。`Dp.Unspecified` 兜底首组帧（不可能 exiting）。
 */
@Composable
private fun rememberSettledViewport(exiting: Boolean, maxWidth: Dp, maxHeight: Dp): Pair<Dp, Dp> {
    var settledW by remember { mutableStateOf(Dp.Unspecified) }
    var settledH by remember { mutableStateOf(Dp.Unspecified) }
    if (!exiting) {
        settledW = maxWidth
        settledH = maxHeight
    }
    return (if (settledW != Dp.Unspecified) settledW else maxWidth) to
        (if (settledH != Dp.Unspecified) settledH else maxHeight)
}

/**
 * §6.8 底衬：封面缩到 48px 再 `FilterQuality.None` 全屏放大 → 马赛克色块；
 * 叠 `pxBg@78%` 暗罩 + `pixelScanline(0.05)` + Bayer 抖动网点（dither 开关默认关
 * 时为透明刷，零开销）。换曲 150ms `LinearEasing` 交叉淡化。
 *
 * themepack-visual-v3 §0#11/§4：`player_theme_bg` 槽在场且 painter Success →
 * 主题图 `Crop` 全幅**替**封面马赛克（主题图=完成稿，**免** `pixelScanline` 与
 * Bayer 抖动）；染层按 pxBg 亮度分档——暗包 `luminance<0.35` 罩 0.55、亮包罩
 * 0.50（themepack-visual-v4 §0#4 降档仅亮包生效：完成稿插画透出；暗包 0.45
 * 时壁纸 luma>0.28 即破 pxText≥4.5 对比底线，回调 v3 值 0.55）。Loading/
 * Error/无槽 → 下方像素底衬原状全量回落。
 *
 * 返回染层解（`DecorWash`）：壁纸在场时非 null——`effBg` 上抛给屏级
 * chrome 次级字地板参考底（LyricsScreen `legibleRef` 同口径）；cover
 * 马赛克分支（自带 `pxBg@78%` 暗罩，按非 decor 态对待）/无槽 → null。
 */
@Composable
private fun PixelPlayerBackdrop(coverUrl: String?): DecorWash? {
    val context = LocalPlatformContext.current
    val pxBg = PixelColors.pxBg
    // §0#11：Success 门控与 MiniPlayerSlot 胶囊同口径——coil Path 链，
    // 非 Success 不给 painter 进树（无半成品空帧）
    val playerBgPath = LocalPixelDecor.current.playerBgPath
    val playerBg = playerBgPath
        ?.let { rememberDecorPainter(it) }
        ?.takeIf {
            it.state.collectAsState().value is AsyncImagePainter.State.Success
        }
    // 染层采样链独立于展示链（release 实机崩溃修复——展示 painter 的
    // HARDWARE 位图往软件 canvas 采样重绘即抛）：rememberDecorImgAvg
    // 收路径自起 64px 软件位图解码，不复用展示 painter、不二次订阅其 state
    val decorImgAvg = rememberDecorImgAvg(playerBgPath)
    // 染层改自适应求解（themepack-lyrics）：floor 仍=旧 luma 规则——
    // 暗包暗纱 0.55 / 亮包亮纱 0.50（v4 §0#4 降档仅亮包生效；暗包
    // 0.45 时壁纸 luma>0.28 即破 pxText≥4.5 对比底线）；亮包+暗图按
    // 图实测亮度升 α 至有效底对比达标，cap 0.88 保纹理。
    // 求解提到绘制分支外与 LyricsScreen 对称（参数均可记忆，一图一次）——
    // imgAvg=null 时返回 floor+effBg=pxBg 的恒等解，cover 分支不取用零代价
    val pxText = PixelColors.pxText
    val playerWash = remember(decorImgAvg, pxBg, pxText) {
        adaptiveDecorWash(decorImgAvg, pxBg, pxText)
    }
    Box(Modifier.fillMaxSize()) {
        if (playerBg != null) {
            Image(
                painter = playerBg,
                contentDescription = null,   // 纯装饰底衬
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
            )
            Box(
                Modifier.fillMaxSize().background(playerWash.washColor),
            )
        } else {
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
            Box(Modifier.fillMaxSize().background(pxBg.copy(alpha = 0.78f)))
            // Bayer 抖动网点（§8.3 可选；LocalPixelEffects.dither=false → Transparent）
            Box(Modifier.fillMaxSize().background(rememberBayerBrush(coverage = 0.35f, alpha = 0.08f)))
            Spacer(Modifier.matchParentSize().pixelScanline(alpha = 0.05f))
        }
    }
    // 壁纸在场才上抛染层解（effBg 供 chrome 次级字地板参考）；cover 马赛克
    // 分支自带 0.78 暗罩底衬，按非 decor 态返回 null → 调用方回落 pxBg
    return if (playerBg != null) playerWash else null
}

/**
 * §6.8 顶栏（Finamp `player_screen_appbar_title.dart`）：透明条 + ghost
 * `chevron-down` 关闭（曲名不在顶栏重复，列内曲名升 title 档）。
 * 中央 sheet 语义区：拖柄（`PixelBottomSheet` 同形 24×4 `pxBorderHi`）+
 * 「正在播放」+ 队列来源副标（`QueueSource.name`，无来源不挂行）。
 */
@Composable
private fun PlayerTopBar(
    onClose: () -> Unit,
    sourceName: String?,
    /** 来源副标字色——坐染层有效底时传词文色地板解后色（pxTextDim 槽） */
    dimColor: Color = PixelColors.pxTextDim,
    ipodActionsOpen: Boolean = false,
) {
    if (isIpodChrome()) {
        IpodStatusBar(
            title = if (ipodActionsOpen) {
                IpodMenuTree.OPTIONS_TITLE
            } else {
                IpodMenuTree.NOW_PLAYING_TITLE
            },
            playing = LocalIpodPlaying.current,
        )
        return
    }
    Box(
        Modifier
            .fillMaxWidth()
            // v5 C-2：壳层常驻 0-inset，顶栏自持 statusBars（透明条垫到状态区，
            // 壁纸/染层透到屏顶）
            .statusBarsPadding()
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
        // v5 §0#5：拖柄移出居中 Column——独立 TopCenter 叠加不再把文字块
        // 压偏中心；Column 只剩文字两行（bodySm 16 + 2 + caption 14 ≈ 32dp）
        // 在 56dp 条内居中，与左关闭钮中线对齐；水平垫 56 让开关闭钮热区
        Box(
            Modifier
                .align(Alignment.TopCenter)
                .padding(top = 5.dp)
                .size(24.dp, 4.dp)
                .background(PixelColors.pxBorderHi),
        )
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.Center)
                .padding(horizontal = 56.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            PixelText(
                text = "正在播放",
                style = PixelTypography.bodySm,
                color = PixelColors.pxText,
                maxLines = 1,
            )
            if (sourceName != null) {
                Spacer(Modifier.height(6.dp))   // 双行行距——2dp 过紧反馈后放宽至 6
                PixelText(
                    text = sourceName,
                    style = PixelTypography.caption,
                    color = dimColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/**
 * PlayerContent 状态组（§13.4 参列收敛）：屏顶 StateFlow 采集态 + 封面 URL
 * 链求值器——原逐字段拆传并入单对象，字段可空性/语义与原签名逐字一致。
 */
private data class PlayerContentData(
    val item: QueueItem,
    val playback: PlaybackUiState,
    val queue: QueueState,
    val quality: Int,
    val downloadState: DownloadState?,
    val coverUrlsForSize: (Int) -> List<String>,
)

/** PlayerContent 运输回调组：SeekBar seek + 五键运输行（shuffle/prev/play/next/loop）。 */
private data class PlayerTransportCallbacks(
    val onTogglePlayPause: () -> Unit,
    val onPrev: () -> Unit,
    val onNext: () -> Unit,
    /** (targetMs, gestureQueueId)——R5-02 手势携发起条目身份，QM 锁内校验拒动新条目 */
    val onSeek: (Long, Long) -> Unit,
    val onVolumeChange: (Float) -> Unit,
    val onToggleShuffle: () -> Unit,
    val onToggleLoop: () -> Unit,
)

/**
 * PlayerContent 动作回调组：特性 chips（quality/speed sheet）+ 次级行
 *（queue/lyrics 导航、download/downloaded、more sheet）。
 */
private data class PlayerActionCallbacks(
    val onSpeedClick: () -> Unit,
    val onQualityClick: () -> Unit,
    val onQueueClick: () -> Unit,
    val onLyricsClick: () -> Unit,
    val onDownloadClick: () -> Unit,
    val onDownloadedClick: () -> Unit,
    val onMoreClick: () -> Unit,
)

@Composable
private fun PlayerContent(
    exiting: Boolean,
    wheelEnabled: Boolean,
    /** 次级 caption 字色（pxTextDim 槽）——屏级词文色地板解后色，透传各叶件 */
    dimColor: Color,
    data: PlayerContentData,
    transport: PlayerTransportCallbacks,
    actions: PlayerActionCallbacks,
    ipodActionsOpen: Boolean,
    onIpodActionsOpenChange: (Boolean) -> Unit,
    ipodOverlayOpen: Boolean,
    onDismissIpodOverlay: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // 参数对象就地展开为原同名局值——下方渲染/回调接线逐字沿用
    val item = data.item
    val playback = data.playback
    val queue = data.queue
    val quality = data.quality
    val downloadState = data.downloadState
    val coverUrlsForSize = data.coverUrlsForSize
    val onTogglePlayPause = transport.onTogglePlayPause
    val onPrev = transport.onPrev
    val onNext = transport.onNext
    val onSeek = transport.onSeek
    val onToggleShuffle = transport.onToggleShuffle
    val onToggleLoop = transport.onToggleLoop
    val onSpeedClick = actions.onSpeedClick
    val onQualityClick = actions.onQualityClick
    val onQueueClick = actions.onQueueClick
    val onLyricsClick = actions.onLyricsClick
    val onDownloadClick = actions.onDownloadClick
    val onDownloadedClick = actions.onDownloadedClick
    val onMoreClick = actions.onMoreClick
    if (isIpodChrome()) {
        IpodNowPlaying(
            item = item,
            playback = playback,
            queue = queue,
            quality = quality,
            downloadState = downloadState,
            ownedPositionMs = progressOwnerPosition(playback, item.queueId),
            failureHint = item.failedReason ?: playback.error,
            onTogglePlayPause = onTogglePlayPause,
            onPrev = onPrev,
            onNext = onNext,
            onSeek = onSeek,
            onVolumeChange = transport.onVolumeChange,
            onSpeedClick = onSpeedClick,
            onQualityClick = onQualityClick,
            onQueueClick = onQueueClick,
            onLyricsClick = onLyricsClick,
            onDownloadClick = onDownloadClick,
            onDownloadedClick = onDownloadedClick,
            onMoreClick = onMoreClick,
            actionsOpen = ipodActionsOpen,
            onActionsOpenChange = onIpodActionsOpenChange,
            overlayOpen = ipodOverlayOpen,
            onDismissOverlay = onDismissIpodOverlay,
            wheelEnabled = wheelEnabled,
            modifier = modifier,
        )
        return
    }
    val track = item.track
    // R3-01 渲染期末道属主比对：item（queueState.current）与 playback 分属
    // 两条独立发布流——queueState 已翻而本帧 playback 仍滞留旧投影时戳不符
    //（(B, A旧位) 混配窗）→ 进度显 0；SeekBar 三处调用点与时间标签同源共用
    //（progressOwnerPosition 真决策）
    val ownedPositionMs = progressOwnerPosition(playback, item.queueId)
    // §8.8 持久错误带（DEF-04）：`failedReason` 为队列项持久标记（SKIP_NEXT 标
    // 记后该项仍留 current 位——末位 ToEnd 场景）；`playback.error` 曾为 LOG_ONLY /
    // PAUSE_NETWORK 瞬时文案兜底——现瞬时分支已被 AppScaffold 错误泵架空：
    // drainPlaybackError 在采集帧即清源（clearError 写回），`playback.error`
    // 几乎不会被本层 collect 捕到，`?: playback.error` 回退分支事实性死代码
    //（保留不删——显示面只读不消费、不双清，纯展示不改播放行为）。failedReason
    // 优先——它是曲级事实，实际有效面仅剩 failedReason 曲级持久标记
    val failureHint = item.failedReason ?: playback.error
    // §6.8 视口自适应：封面吸收高度方差（视口余量 − 固定项，分项见 FIXED_CONTENT_DP）。
    // 错误带条件行出现时只缩封面、其余控件恒位；换曲 ScrollState 键控归零
    // （原 rememberScrollState 跨曲目保留偏移 → 底栏被顶出视口），极小视口封面触
    // MIN_COVER_DP 后仍由 verticalScroll 兜底可达（D-6）。次级操作行已移出滚动列
    // 钉于内容区底缘——超高内容时恒在屏、不参与滚动。
    BoxWithConstraints(modifier.fillMaxSize()) {
        // §6.8 视口自适应 + 退场转场几何冻结（effW/effH 经 rememberSettledViewport）：
        // pop 起刻 MiniPlayer/HomeTabBar 重现使视口瞬时变矮，若随 maxHeight 联动，
        // 封面缩 + 内容列重排会在 280ms 滑出窗内先跳再放（实测抖动+上跳）；queue/lyrics
        // 前推保层期（本 entry exitTransition 运行中）同理冻结。退场运行期外一律跟随
        // 实测约束——旋转/折叠/分屏/chrome 动画结束后自愈，替代旧 remember(config键)
        // 首测闩死（配置重组先于新测量求值 → 闩旧值永不愈合，平板旋转封面出窗实症）。
        // 冻结窗口内列底缘超出部分随页滑出裁切、列内超高余量仍由既有 verticalScroll
        // 兜底（反正页在滑走，不可见）。
        // 视口高取 LocalWindowInfo.containerSize（common 口径，同 OnboardingScreen——
        // LocalConfiguration 无 CMP common 对应，px→dp 同口径换算）
        val viewportHeightDp = with(LocalDensity.current) {
            LocalWindowInfo.current.containerSize.height.toDp()
        }
        val (effW, effH) = rememberSettledViewport(exiting, maxWidth, maxHeight)
        // 双栏形态由冻结后几何派生：退场期 effW/effH 不动 → 近方形窗口「宽>高」不翻转
        val twoPane = isPlayerTwoPane(effW, effH)
        val coverSize = if (twoPane) {
            twoPaneCoverSize(effW, effH)
        } else {
            // 内容列内宽上限（含平板限宽）：列限 CONTENT_MAX_WIDTH_DP 居中后 effW 仍是
            // BoxWithConstraints 全宽
            val columnWidthCap = minOf(effW, CONTENT_MAX_WIDTH_DP) - CONTENT_H_PADDING * 2
            val cap = (viewportHeightDp * COVER_HEIGHT_FRACTION)
                .coerceAtMost(520.dp)   // 平板高视口走 520 帽；手机仍由 0.42 屏高先触帽
                .coerceAtMost(columnWidthCap)
                .coerceAtLeast(0.dp)   // 极端窄视口（effW < padding×2）防负 size 进 Modifier.size
            (effH - FIXED_CONTENT_DP -
                if (failureHint != null) FAILED_REASON_DP else 0.dp)
                .coerceAtLeast(MIN_COVER_DP)
                .coerceAtMost(cap)
        }
        // §8.7 封面按显示 px 请求（原固定 720：1080px 手机满铺 ~910px、平板双栏
        // ~1500px+ 均欠采样，FilterQuality.None 下读成糊块）——coverSize 转 px
        // 后经 coverRequestPx 收敛进 320..1600 请求带宽，URL 键控同 coverSize 语义；
        // ytimg 大图取候选链（maxres→sd→hq 固定档），缺档由 PlayerCover 顺链降档
        val coverPx = coverRequestPx(coverSize)
        // 键带 track 实例自身（data class 等值）而非 track.id：`PlayingTrackCoverHydrator`
        // 同 id 就地回填封面元数据时 id 不变，按 id 键控会留陈旧空链 → 封面永占位
        val coverUrls = remember(track, coverPx) { coverUrlsForSize(coverPx) }
        // 内容列几何 = effH/effW：fillMaxSize 会跟收缩后视口走，退场窗内 weight Box
        // 变矮/钉底行上移/居中块重排 = 整页上跳再滑出。requiredHeight 越界（约束收缩
        // 后超出）会被夹回界内居中 = 列顶 −(旧高−新高)/2 上跳，故前置
        // wrapContentHeight(Top, unbounded) 顶锚定放行——同下方双栏 Row 分支
        // wrapContentWidth(End, unbounded) 的横向先例（Expanded 下 pop 回 home 时
        // HomeNavRail 自左侧插入、右缘不动 → 右锚）。
        // 两段式（Spotify/Finamp bottomActions 锚底语义）：weight(1f) 居中滚动内容区 +
        // 钉底操作行。操作行移出滚动列恒贴内容区底缘——超高内容时仍在屏、不随内容滚走
        // （pin 的收益）；短内容列仍 wrap 居中，但余量不再均分上下而集中于运输键与
        // 底行之间（收平板「底部大片死空间」）。列限宽 560 → 平板内容列/钉底行同宽居中，
        // 封面随列内宽收窄；手机等效 fillMaxWidth。
        // 横屏双栏（宽>高且≥700dp）：左栏封面方块居中、右栏 ≤480dp 信息列 + 钉底次级行
        if (twoPane) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .wrapContentWidth(Alignment.End, unbounded = true)
                    .requiredWidth(effW)
                    .wrapContentHeight(Alignment.Top, unbounded = true)
                    .requiredHeight(effH),
            ) {
                Box(
                    Modifier.weight(1f).fillMaxHeight(),
                    contentAlignment = Alignment.Center,
                ) {
                    PlayerCover(
                        trackId = track.id,
                        coverUrls = coverUrls,
                        size = coverSize,
                        onClick = onLyricsClick,
                    )
                }
                Column(
                    Modifier
                        .widthIn(max = TWO_PANE_RIGHT_MAX)
                        // 先压上限再填满（同单列注释）：Row 非 weight 子项先量 → 恒取 min(余宽, 480)
                        .fillMaxWidth()
                        .fillMaxHeight(),
                ) {
                    // 短高视口（内容高 <384dp，如 Flip 外屏横屏实测 ~199dp）：滚内容
                    // ~292dp + 钉底次级行 ~68dp 远超滚窗（~131dp），SeekBar/运输行
                    // 被卷出视口（U-LAYOUT2 缺陷——真机 SeekBar 裁剩 4px、运输行
                    // 整组出窗）。紧凑态改两段式：信息区+次级行入滚动列让位，
                    // SeekBar+运输行钉底恒在屏（钉组 ~150dp，199dp 视口也装得下）。
                    // 由 effH 派生——与冻结几何同源，退场期判定不翻转。
                    if (isPlayerTwoPaneCompact(effH)) {
                        Box(
                            Modifier.weight(1f).fillMaxWidth(),
                            contentAlignment = Alignment.Center,
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    // D-6：右栏信息列同样 verticalScroll；换曲键控归零
                                    .verticalScroll(remember(track.id) { ScrollState(0) })
                                    .padding(horizontal = CONTENT_H_PADDING),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                Spacer(Modifier.height(8.dp))

                                PlayerTrackInfo(
                                    item = item,
                                    failureHint = failureHint,
                                    dimColor = dimColor,
                                )

                                Spacer(Modifier.height(12.dp))

                                // §6.8 特性 chips 行（Finamp feature_chips.dart）：VIP/来源/音质/倍速
                                // ——已下载态由下方操作行的 PlayerAction 表达，这里不再重复展示
                                FeatureChipsRow(
                                    item = item,
                                    playback = playback,
                                    quality = quality,
                                    onQualityClick = onQualityClick,
                                    onSpeedClick = onSpeedClick,
                                    dimColor = dimColor,
                                )

                                Spacer(Modifier.height(12.dp))

                                // 次级行让位入滚动列末尾——钉位留给运输组
                                PlayerSecondaryActions(
                                    downloadState = downloadState,
                                    onQueueClick = onQueueClick,
                                    onLyricsClick = onLyricsClick,
                                    onDownloadClick = onDownloadClick,
                                    onDownloadedClick = onDownloadedClick,
                                    onMoreClick = onMoreClick,
                                    dimColor = dimColor,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(top = 4.dp, bottom = 8.dp),
                                )
                            }
                        }

                        // 钉底运输组（核心控制恒在屏）：SeekBar + 五键运输行
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .padding(horizontal = CONTENT_H_PADDING),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Spacer(Modifier.height(4.dp))

                            // §13.4 可拖进度条：拖动中本地值，松手 seekTo
                            SeekBar(
                                queueId = item.queueId,
                                positionMs = ownedPositionMs,
                                durationMs = playback.durationMs,
                                onSeek = onSeek,
                                dimColor = dimColor,
                            )

                            Spacer(Modifier.height(4.dp))

                            PlayerTransportRow(
                                queue = queue,
                                playback = playback,
                                onToggleShuffle = onToggleShuffle,
                                onPrev = onPrev,
                                onTogglePlayPause = onTogglePlayPause,
                                onNext = onNext,
                                onToggleLoop = onToggleLoop,
                            )

                            Spacer(Modifier.height(8.dp))
                        }
                    } else {
                        Box(
                            Modifier.weight(1f).fillMaxWidth(),
                            contentAlignment = Alignment.Center,
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    // D-6：右栏信息列同样 verticalScroll；换曲键控归零
                                    .verticalScroll(remember(track.id) { ScrollState(0) })
                                    .padding(horizontal = CONTENT_H_PADDING),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                Spacer(Modifier.height(8.dp))

                                PlayerTrackInfo(
                                    item = item,
                                    failureHint = failureHint,
                                    dimColor = dimColor,
                                )

                                Spacer(Modifier.height(12.dp))

                                // §6.8 特性 chips 行（Finamp feature_chips.dart）：VIP/来源/音质/倍速
                                // ——已下载态由下方操作行的 PlayerAction 表达，这里不再重复展示
                                FeatureChipsRow(
                                    item = item,
                                    playback = playback,
                                    quality = quality,
                                    onQualityClick = onQualityClick,
                                    onSpeedClick = onSpeedClick,
                                    dimColor = dimColor,
                                )

                                Spacer(Modifier.height(16.dp))

                                // §13.4 可拖进度条：拖动中本地值，松手 seekTo
                                SeekBar(
                                    queueId = item.queueId,
                                    positionMs = ownedPositionMs,
                                    durationMs = playback.durationMs,
                                    onSeek = onSeek,
                                    dimColor = dimColor,
                                )

                                Spacer(Modifier.height(8.dp))

                                PlayerTransportRow(
                                    queue = queue,
                                    playback = playback,
                                    onToggleShuffle = onToggleShuffle,
                                    onPrev = onPrev,
                                    onTogglePlayPause = onTogglePlayPause,
                                    onNext = onNext,
                                    onToggleLoop = onToggleLoop,
                                )

                                // 四钮上方空隙加大（原 12）：钉底布局后余量集中于此区间
                                Spacer(Modifier.height(24.dp))
                            }
                        }

                        // §6.8 次级行（Finamp bottomActions）：队列/歌词/下载/更多 ghost 钮 + caption。
                        // 钉底不滚动——超高内容与滚动列底缘压线相邻，top=4 极薄垫层隔一线
                        PlayerSecondaryActions(
                            downloadState = downloadState,
                            onQueueClick = onQueueClick,
                            onLyricsClick = onLyricsClick,
                            onDownloadClick = onDownloadClick,
                            onDownloadedClick = onDownloadedClick,
                            onMoreClick = onMoreClick,
                            dimColor = dimColor,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = CONTENT_H_PADDING, top = 4.dp, end = CONTENT_H_PADDING, bottom = 16.dp),
                        )
                    }
                }
            }
        } else {
            Column(
                Modifier
                    .fillMaxWidth()
                    .wrapContentHeight(Alignment.Top, unbounded = true)
                    .requiredHeight(effH),
            ) {
                Box(
                    Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(
                        modifier = Modifier
                            .widthIn(max = CONTENT_MAX_WIDTH_DP)
                            // 先压上限再填满：颠倒则 fillMaxWidth 先把 min 钉成满宽、widthIn 限宽失效
                            .fillMaxWidth()
                            .verticalScroll(remember(track.id) { ScrollState(0) })
                            .padding(horizontal = CONTENT_H_PADDING),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Spacer(Modifier.height(8.dp))

                        PlayerCover(
                            trackId = track.id,
                            coverUrls = coverUrls,
                            size = coverSize,
                            onClick = onLyricsClick,
                        )

                        Spacer(Modifier.height(20.dp))

                        PlayerTrackInfo(
                            item = item,
                            failureHint = failureHint,
                            dimColor = dimColor,
                        )

                        Spacer(Modifier.height(12.dp))

                        // §6.8 特性 chips 行（Finamp feature_chips.dart）：VIP/来源/音质/倍速
                        // ——已下载态由下方操作行的 PlayerAction 表达，这里不再重复展示
                        FeatureChipsRow(
                            item = item,
                            playback = playback,
                            quality = quality,
                            onQualityClick = onQualityClick,
                            onSpeedClick = onSpeedClick,
                            dimColor = dimColor,
                        )

                        Spacer(Modifier.height(16.dp))

                        // §13.4 可拖进度条：拖动中本地值，松手 seekTo
                        SeekBar(
                            queueId = item.queueId,
                            positionMs = ownedPositionMs,
                            durationMs = playback.durationMs,
                            onSeek = onSeek,
                            dimColor = dimColor,
                        )

                        Spacer(Modifier.height(8.dp))

                        PlayerTransportRow(
                            queue = queue,
                            playback = playback,
                            onToggleShuffle = onToggleShuffle,
                            onPrev = onPrev,
                            onTogglePlayPause = onTogglePlayPause,
                            onNext = onNext,
                            onToggleLoop = onToggleLoop,
                        )

                        // 四钮上方空隙加大（原 12）：钉底布局后余量集中于此区间
                        Spacer(Modifier.height(24.dp))
                    }
                }

                // §6.8 次级行（Finamp bottomActions）：队列/歌词/下载/更多 ghost 钮 + caption。
                // 钉底不滚动——超高内容与滚动列底缘压线相邻，top=4 极薄垫层隔一线
                PlayerSecondaryActions(
                    downloadState = downloadState,
                    onQueueClick = onQueueClick,
                    onLyricsClick = onLyricsClick,
                    onDownloadClick = onDownloadClick,
                    onDownloadedClick = onDownloadedClick,
                    onMoreClick = onMoreClick,
                    dimColor = dimColor,
                    modifier = Modifier
                        .widthIn(max = CONTENT_MAX_WIDTH_DP)
                        .fillMaxWidth()
                        .align(Alignment.CenterHorizontally)
                        .padding(start = CONTENT_H_PADDING, top = 4.dp, end = CONTENT_H_PADDING, bottom = 16.dp),
                )
            }
        }
    }
}

/**
 * §6.8 曲目信息块：曲名 marquee（title 档——原顶栏曲名下移，升 titleSm→title）+
 * 艺人·专辑行 + 错误带条件行（曲级 failedReason=pxError / 流级 playback.error=pxWarn 共槽）。
 * 单列与双栏右栏共用（逐字搬移，不加包裹 Layout）。
 */
@Composable
private fun PlayerTrackInfo(
    item: QueueItem,
    failureHint: String?,
    /** 艺人·专辑行字色（pxTextDim 槽）——坐染层有效底时传地板解后色 */
    dimColor: Color = PixelColors.pxTextDim,
) {
    val track = item.track
    // 曲名 marquee（title 档）+ 艺人·专辑行——PixelLine 定高槽：回退字体
    // 度量膨胀只溢出空衬，双行墨迹间距恒定
    PixelLine(PixelTypography.title, Modifier.fillMaxWidth(), Alignment.Center) {
        PixelMarquee(
            text = track.name,
            style = PixelTypography.title,
            color = PixelColors.pxText,
        )
    }
    Spacer(Modifier.height(6.dp))
    PixelLine(PixelTypography.bodySm, Modifier.fillMaxWidth(), Alignment.Center) {
        PixelText(
            text = track.artistsText +
                (track.albumName?.takeIf { it.isNotBlank() }?.let { " · $it" } ?: ""),
            style = PixelTypography.bodySm,
            color = dimColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )
    }
    failureHint?.let { hint ->
        Spacer(Modifier.height(6.dp))
        // 单行钉死：FAILED_REASON_DP 按 caption 单行 14 预留高，多行会挤破布局。
        // 曲级 failedReason（pxError）与流级 playback.error（pxWarn）共用一槽
        PixelText(
            text = if (item.failedReason != null) {
                "播放失败：${failedReasonLabel(hint)}"
            } else {
                hint   // playback.error 已是中文文案，不套前缀
            },
            style = PixelTypography.caption,
            color = if (item.failedReason != null) PixelColors.pxError
            else PixelColors.pxWarn,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/**
 * §6.8 运输键（Finamp player_buttons 五键序）：
 * [shuffle 40][prev 52][play/pause 68 Filled][next 52][repeat 40]。单列/双栏右栏共用。
 * （v5 §0#7 收钮：像素回落与 decor 两路同缩——原 56/72 五键合计 280 > 276.3dp
 * 窄机内容列，SpaceEvenly 算出负间距重叠越界；新合计 268 ≤ 276.3 回正值）
 *
 * themepack-visual-v4 §0#10：prev/play/next 三键接皮肤件（decor 键
 * `player_prev`/`player_play`/`player_pause`/`player_next`）——painter Success
 * 时 `Image(Fit)` 替像素图标（prev/next 图 40dp/键区 52dp，play/pause 图 60dp/
 * 键区 68dp，触控/语义不变，按压反馈改 α 0.65）；Loading/Error → 原
 * PixelIconButton/像素主键回落。shuffle/repeat 无对应皮肤键，恒像素件。
 */
@Composable
private fun PlayerTransportRow(
    queue: QueueState,
    playback: PlaybackUiState,
    onToggleShuffle: () -> Unit,
    onPrev: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onNext: () -> Unit,
    onToggleLoop: () -> Unit,
) {
    // v4 §0#10：与 playerBg 同口径 Success 门控——非 Success 不给 painter 进树
    val decor = LocalPixelDecor.current
    val prevPainter = decor.playerPrevPath
        ?.let { rememberDecorPainter(it) }
        ?.takeIf { it.state.collectAsState().value is AsyncImagePainter.State.Success }
    val playPainter = decor.playerPlayPath
        ?.let { rememberDecorPainter(it) }
        ?.takeIf { it.state.collectAsState().value is AsyncImagePainter.State.Success }
    val pausePainter = decor.playerPausePath
        ?.let { rememberDecorPainter(it) }
        ?.takeIf { it.state.collectAsState().value is AsyncImagePainter.State.Success }
    val nextPainter = decor.playerNextPath
        ?.let { rememberDecorPainter(it) }
        ?.takeIf { it.state.collectAsState().value is AsyncImagePainter.State.Success }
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
            boxed = false,
            active = queue.order == PlaybackOrder.SHUFFLED,
        )
        if (prevPainter != null) {
            DecorTransportButton(
                painter = prevPainter,
                imageSize = 40.dp,
                boxSize = 52.dp,
                onClick = onPrev,
                contentDescription = "上一首",
            )
        } else {
            PixelIconButton(
                icon = PixelIcons.SkipPrevious,
                onClick = onPrev,
                contentDescription = "上一首",
                size = 52.dp,
                boxed = false,
            )
        }
        PlayTransportButton(
            playingIntent = playback.playingIntent,
            // 菊花仅在「缓冲中且有播放意图」才挂——pWR=false+BUFFERING 显钮
            buffering = playback.buffering && playback.playingIntent,
            playPainter = playPainter,
            pausePainter = pausePainter,
            onClick = onTogglePlayPause,
        )
        if (nextPainter != null) {
            DecorTransportButton(
                painter = nextPainter,
                imageSize = 40.dp,
                boxSize = 52.dp,
                onClick = onNext,
                contentDescription = "下一首",
            )
        } else {
            PixelIconButton(
                icon = PixelIcons.SkipNext,
                onClick = onNext,
                contentDescription = "下一首",
                size = 52.dp,
                boxed = false,
            )
        }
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
            boxed = false,
            active = queue.loopMode != LoopMode.NONE,
        )
    }
}

/**
 * §6.8 次级行（Finamp bottomActions）：队列/歌词/下载/更多 ghost 钮 + caption。
 * 调用方给外层 modifier（单列 = 限宽居中链；双栏 = 右栏内宽链）。
 */
@Composable
private fun PlayerSecondaryActions(
    downloadState: DownloadState?,
    onQueueClick: () -> Unit,
    onLyricsClick: () -> Unit,
    onDownloadClick: () -> Unit,
    onDownloadedClick: () -> Unit,
    onMoreClick: () -> Unit,
    /** 各动作 caption 字色（pxTextDim 槽）——坐染层有效底时传地板解后色 */
    dimColor: Color = PixelColors.pxTextDim,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PlayerAction(
            icon = PixelIcons.BulletList,
            label = "队列",
            onClick = onQueueClick,
            contentDescription = "播放队列",   // 沿用原 IconButton 的 a11y 文案
            dimColor = dimColor,
        )
        PlayerAction(
            icon = PixelIcons.BadgeCaptions,
            label = "歌词",
            onClick = onLyricsClick,
            dimColor = dimColor,
        )
        when {
            isDownloading(downloadState) -> PlayerAction(
                icon = PixelIcons.Loader,
                label = "下载中",
                onClick = {},
                enabled = false,
                iconTint = PixelColors.pxInfo,
                dimColor = dimColor,
            )
            isDownloaded(downloadState) -> PlayerAction(
                icon = PixelIcons.Check,
                label = "已下载",
                onClick = onDownloadedClick,
                iconTint = PixelColors.pxPrimary,
                contentDescription = "已下载，点击查看下载管理",
                dimColor = dimColor,
            )
            else -> PlayerAction(
                icon = PixelIcons.Download,
                label = "下载到本机",
                onClick = onDownloadClick,
                dimColor = dimColor,
            )
        }
        PlayerAction(
            icon = PixelIcons.MoreVertical,
            label = "更多",
            onClick = onMoreClick,
            dimColor = dimColor,
        )
    }
}

/** Upstream Now Playing artwork edge cap: 8rem at the 16px root font = 128dp. */
private val IPOD_NOW_PLAYING_MAX_COVER_SIZE = 128.dp

/**
 * Symmetric breathing room reserved inside the 70% metadata row before fitting
 * the cover × 1.25 reflection assembly. Without this reservation a 128dp cover
 * occupies 160dp of the typical ≈162.4dp row, leaving only ≈1.2dp at each edge;
 * the rotateY perspective projection can then carry the visible edge into the
 * header/control boundaries even though the measured assembly is centered.
 */
internal val IpodNowPlayingRowVerticalPadding = 10.dp

/**
 * Largest cover edge whose in-bounds reflection assembly fits the 70% row while
 * preserving [IpodNowPlayingRowVerticalPadding] at both vertical edges.
 */
internal fun ipodNowPlayingCoverSize(rowHeight: Dp): Dp =
    minOf(
        IPOD_NOW_PLAYING_MAX_COVER_SIZE,
        (rowHeight - IpodNowPlayingRowVerticalPadding * 2) /
            (1f + IPOD_REFLECTION_HEIGHT_FRACTION),
    ).coerceAtLeast(0.dp)

/** Compact track index label for the Now Playing micro-status strip (`"1 / 67"`), or null if invalid. */
internal fun ipodNowPlayingTrackPositionLabel(
    currentIndex: Int,
    totalCount: Int,
): String? = if (totalCount > 0 && currentIndex in 0 until totalCount) {
    "${currentIndex + 1} / $totalCount"
} else {
    null
}

/** Directional hint (`+1` next, `-1` previous) for the Now Playing track-switch slide animation. */
internal fun ipodTrackSwitchDirection(
    previousIndex: Int,
    currentIndex: Int,
    totalCount: Int,
): Int {
    if (previousIndex !in 0 until totalCount || currentIndex !in 0 until totalCount) return 1
    if (totalCount > 2) {
        if (previousIndex == totalCount - 1 && currentIndex == 0) return 1
        if (previousIndex == 0 && currentIndex == totalCount - 1) return -1
    }
    return if (currentIndex < previousIndex) -1 else 1
}

private class IpodTrackSwitchMemory(
    var queueId: Long,
    var index: Int,
    var direction: Int = 1,
)

private val IpodNowPlayingMicroStripHeight = 18.dp
private const val IPOD_TRACK_SWITCH_ANIMATION_MS = 220

/**
 * §6.8 大封面：`steps=3` 大切角 + `2dp` 描边 + `4dp` 硬投影，`FilterQuality.None`
 * 放大呈硬边像素；边长由调用方按视口余量核算（原 42% 封顶语义上移至
 * PlayerContent，视口装不下时封面收缩、触底 MIN_COVER_DP 后 D-6 滚动兜底）。
 * targetState 携带曲目 id+候选链——渐隐旧帧渲染旧封面、新帧渲染新封面
 *（帧须自带链：退场帧仍按自身链取图，不被新帧候选串扰）。
 */
@OptIn(ExperimentalComposeUiApi::class, ExperimentalFoundationApi::class)
@Composable
private fun IpodNowPlaying(
    item: QueueItem,
    playback: PlaybackUiState,
    queue: QueueState,
    quality: Int,
    downloadState: DownloadState?,
    ownedPositionMs: Long,
    failureHint: String?,
    onTogglePlayPause: () -> Unit,
    onPrev: () -> Unit,
    onNext: () -> Unit,
    onSeek: (Long, Long) -> Unit,
    onVolumeChange: (Float) -> Unit,
    onSpeedClick: () -> Unit,
    onQualityClick: () -> Unit,
    onQueueClick: () -> Unit,
    onLyricsClick: () -> Unit,
    onDownloadClick: () -> Unit,
    onDownloadedClick: () -> Unit,
    onMoreClick: () -> Unit,
    actionsOpen: Boolean,
    onActionsOpenChange: (Boolean) -> Unit,
    overlayOpen: Boolean,
    onDismissOverlay: () -> Unit,
    wheelEnabled: Boolean = true,
    modifier: Modifier = Modifier,
) {
    // Hardware transport remains wheel-owned and product actions live behind the
    // center-long child; neither is drawn into the fixed upstream 70/30 layout.
    quality; onTogglePlayPause; onPrev; onNext

    val lcd = LocalIpodColors.current
    val controls = rememberIpodNowPlayingControlState(
        queueId = item.queueId,
        playback = playback,
        ownedPositionMs = ownedPositionMs,
        onSeek = onSeek,
    )

    val actionItems = ipodNowPlayingActionItems(
        downloading = isDownloading(downloadState),
        downloaded = isDownloaded(downloadState),
    )
    val actionIds = actionItems.map { it.action.name }
    val actionEnabled = actionItems.map { it.enabled }
    var selectedActionId by rememberSaveable(item.queueId) { mutableStateOf<String?>(null) }
    val selectedActionIndex = preserveSelection(actionIds, actionEnabled, selectedActionId)
    val liveActionIndex = rememberLiveSelectionIndex(selectedActionIndex)
    val actionsListState = rememberLazyListState()
    LaunchedEffect(selectedActionIndex, actionIds) {
        selectedActionId = actionIds.getOrNull(selectedActionIndex)
    }
    LaunchedEffect(actionsOpen, selectedActionIndex) {
        if (actionsOpen) actionsListState.jumpToSelectedIfHidden(selectedActionIndex)
    }

    fun openActions() {
        if (controls.dragging) return
        controls.closeScrubAndFlush(onSeek)
        onActionsOpenChange(true)
    }

    fun activateAction(index: Int) {
        val action = actionItems.getOrNull(index)
        if (action == null || !action.enabled) return
        onActionsOpenChange(false)
        when (action.action) {
            IpodNowPlayingAction.Queue -> onQueueClick()
            IpodNowPlayingAction.Lyrics -> onLyricsClick()
            IpodNowPlayingAction.Download -> {
                if (isDownloaded(downloadState)) onDownloadedClick() else onDownloadClick()
            }
            IpodNowPlayingAction.More -> onMoreClick()
            IpodNowPlayingAction.Speed -> onSpeedClick()
            IpodNowPlayingAction.Quality -> onQualityClick()
        }
    }

    BackHandler(
        enabled = LocalIpodDestinationActive.current && (actionsOpen || controls.scrubbing) && !overlayOpen,
    ) {
        when {
            actionsOpen -> onActionsOpenChange(false)
            controls.dragging -> Unit
            else -> controls.closeScrubAndFlush(onSeek)
        }
    }
    IpodRawMenuTarget(
        enabled = wheelEnabled,
        onStep = { rotation ->
            when (ipodNowPlayingRotationOwner(overlayOpen, actionsOpen, controls.scrubbing)) {
                IpodNowPlayingRotationOwner.Overlay -> Unit
                IpodNowPlayingRotationOwner.Actions -> {
                    val next = liveActionIndex.step(
                        actionEnabled,
                        ipodMenuStepDelta(rotation, actionItems.size),
                    )
                    selectedActionId = actionIds.getOrNull(next)
                }
                IpodNowPlayingRotationOwner.Scrub ->
                    // Scrub ownership consumes raw direction only: velocity never
                    // multiplies the upstream one-second-per-tick granularity.
                    controls.rotateScrub(playback.durationMs, rotation.direction)
                IpodNowPlayingRotationOwner.Volume ->
                    // Volume also consumes raw direction only. Even min/max boundary
                    // rotations are interactions and must reveal/refresh the lane.
                    controls.rotateVolume(playback.volume, rotation.direction, onVolumeChange)
            }
        },
        onActivate = {
            if (!overlayOpen) {
                if (actionsOpen) {
                    activateAction(liveActionIndex.current)
                } else {
                    controls.toggleScrub(ownedPositionMs, onSeek)
                }
            }
        },
        onLongActivate = {
            if (!overlayOpen && !actionsOpen) openActions()
        },
        onLocalBack = {
            wheelLocalBackOverlay(
                overlayOpen = overlayOpen,
                dismissOverlay = onDismissOverlay,
            ) {
                when {
                    actionsOpen -> {
                        onActionsOpenChange(false)
                        true
                    }
                    controls.dragging -> true
                    controls.scrubbing -> {
                        controls.closeScrubAndFlush(onSeek)
                        true
                    }
                    else -> false
                }
            }
        },
    )

    if (actionsOpen) {
        // Local iPod-native child page: rows exist only in this owner state and never
        // join the default fixed artwork/metadata/progress composition.
        LazyColumn(modifier.fillMaxSize(), state = actionsListState) {
            itemsIndexed(actionItems, key = { _, action -> action.action.name }) { index, action ->
                val rowLabel = if (action.action == IpodNowPlayingAction.Download) {
                    IpodMenuTree.DOWNLOAD_TITLE
                } else {
                    action.label
                }
                val rowValue = when (action.action) {
                    IpodNowPlayingAction.Download -> when {
                        isDownloading(downloadState) -> IpodMenuTree.DOWNLOADING_TITLE
                        isDownloaded(downloadState) -> IpodMenuTree.DOWNLOADED_TITLE
                        else -> null
                    }
                    IpodNowPlayingAction.Speed -> speedLabel(playback.speed)
                    IpodNowPlayingAction.Quality -> shortQualityLabel(quality)
                    else -> null
                }
                val navigable = action.action != IpodNowPlayingAction.Download
                IpodSettingsRow(
                    label = rowLabel,
                    value = rowValue,
                    selected = index == selectedActionIndex,
                    enabled = action.enabled,
                    navigable = navigable,
                    onClick = {
                        if (!overlayOpen) {
                            selectedActionId = action.action.name
                            activateAction(index)
                        }
                    },
                )
            }
        }
        return
    }
    val trackSwitchMemory = remember {
        IpodTrackSwitchMemory(queueId = item.queueId, index = queue.currentIndex)
    }
    val trackSwitchDirection = if (item.queueId != trackSwitchMemory.queueId) {
        ipodTrackSwitchDirection(
            previousIndex = trackSwitchMemory.index,
            currentIndex = queue.currentIndex,
            totalCount = queue.items.size,
        )
    } else {
        trackSwitchMemory.direction
    }
    SideEffect {
        trackSwitchMemory.queueId = item.queueId
        trackSwitchMemory.index = queue.currentIndex
        trackSwitchMemory.direction = trackSwitchDirection
    }
    val reducedMotion = LocalPixelEffects.current.reducedMotion
    val trackSwitchSlidePx = with(LocalDensity.current) { 16.dp.roundToPx() }
    val trackPositionLabel = ipodNowPlayingTrackPositionLabel(
        currentIndex = queue.currentIndex,
        totalCount = queue.items.size,
    )

    Column(modifier.fillMaxSize()) {
        // 70% metadata zone: compact 18 dp micro-status strip on top, followed by
        // the artwork + metadata row fitted symmetrically inside the remaining height.
        Column(
            Modifier
                .weight(7f)
                .fillMaxWidth()
                .combinedClickable(
                    indication = null,
                    interactionSource = remember { MutableInteractionSource() },
                    onClick = {},
                    onLongClick = {
                        if (!overlayOpen && !actionsOpen) openActions()
                    },
                ),
        ) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .height(IpodNowPlayingMicroStripHeight)
                    .padding(horizontal = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (trackPositionLabel != null) {
                    IpodText(
                        text = trackPositionLabel,
                        color = lcd.textSecondary,
                        style = IpodTypography.duration.copy(
                            fontSize = 11.sp,
                            lineHeight = 13.sp,
                        ),
                        maxLines = 1,
                        softWrap = false,
                    )
                }
                Spacer(Modifier.weight(1f))
                if (queue.order == PlaybackOrder.SHUFFLED) {
                    Icon(
                        imageVector = IpodIcons.Shuffle,
                        contentDescription = "乱序",
                        tint = lcd.playbackIcon,
                        modifier = Modifier.size(12.dp),
                    )
                }
                if (queue.loopMode != LoopMode.NONE) {
                    if (queue.order == PlaybackOrder.SHUFFLED) {
                        Spacer(Modifier.width(4.dp))
                    }
                    Icon(
                        imageVector = if (queue.loopMode == LoopMode.ONE) {
                            IpodIcons.RepeatOne
                        } else {
                            IpodIcons.Repeat
                        },
                        contentDescription = if (queue.loopMode == LoopMode.ONE) {
                            "单曲循环"
                        } else {
                            "列表循环"
                        },
                        tint = lcd.playbackIcon,
                        modifier = Modifier.size(12.dp),
                    )
                }
            }
            BoxWithConstraints(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .clipToBounds(),
            ) {
                val npCoverSize = ipodNowPlayingCoverSize(maxHeight)
                AnimatedContent(
                    targetState = item,
                    contentKey = { it.queueId },
                    transitionSpec = {
                        val transform = if (reducedMotion) {
                            fadeIn(tween(120)) togetherWith fadeOut(tween(120))
                        } else {
                            val dir = trackSwitchDirection
                            (
                                fadeIn(tween(IPOD_TRACK_SWITCH_ANIMATION_MS, easing = IpodCssEase)) +
                                    slideInHorizontally(
                                        tween(IPOD_TRACK_SWITCH_ANIMATION_MS, easing = IpodCssEase),
                                    ) { dir * trackSwitchSlidePx }
                                ) togetherWith (
                                fadeOut(tween(IPOD_TRACK_SWITCH_ANIMATION_MS, easing = IpodCssEase)) +
                                    slideOutHorizontally(
                                        tween(IPOD_TRACK_SWITCH_ANIMATION_MS, easing = IpodCssEase),
                                    ) { -dir * trackSwitchSlidePx }
                                )
                        }
                        transform using SizeTransform(clip = false)
                    },
                    modifier = Modifier.fillMaxSize(),
                    label = "ipodNowPlayingTrackSwitch",
                ) { targetItem ->
                    val targetTrack = targetItem.track
                    val isCurrentSlot = targetItem.queueId == item.queueId
                    val slotFailureHint = targetItem.failedReason?.let { "播放失败：${failedReasonLabel(it)}" }
                        ?: if (isCurrentSlot) failureHint else null
                    Row(
                        Modifier
                            .fillMaxSize()
                            .padding(horizontal = 8.dp, vertical = IpodNowPlayingRowVerticalPadding),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IpodReflectiveCover(
                            track = targetTrack,
                            coverSize = npCoverSize,
                            modifier = if (isCurrentSlot) {
                                Modifier
                                    .semantics { contentDescription = "查看歌词" }
                                    .combinedClickable(
                                        indication = null,
                                        interactionSource = remember { MutableInteractionSource() },
                                        role = Role.Button,
                                        onClick = {
                                            if (!overlayOpen && !actionsOpen && !controls.dragging) {
                                                controls.closeScrubAndFlush(onSeek)
                                                onLyricsClick()
                                            }
                                        },
                                        onLongClick = {
                                            if (!overlayOpen && !actionsOpen) openActions()
                                        },
                                    )
                            } else {
                                Modifier
                            },
                        )
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            IpodOverflowText(
                                text = targetTrack.name.ifBlank { "(未命名)" },
                                color = lcd.text,
                                style = IpodTypography.nowPlayingTitle,
                                modifier = Modifier.fillMaxWidth(),
                                marqueeEnabled = true,
                            )
                            Spacer(Modifier.height(4.dp))
                            IpodText(
                                text = targetTrack.artistsText,
                                color = lcd.textSecondary,
                                style = IpodTypography.nowPlayingMeta,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            val album = targetTrack.albumName
                            if (!album.isNullOrBlank()) {
                                Spacer(Modifier.height(4.dp))
                                IpodText(
                                    text = album,
                                    color = lcd.textSecondary,
                                    style = IpodTypography.nowPlayingMeta,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                            if (slotFailureHint != null) {
                                Spacer(Modifier.height(4.dp))
                                IpodText(
                                    text = slotFailureHint,
                                    style = IpodTypography.caption,
                                    color = lcd.error,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
        }
        Box(
            Modifier
                .weight(3f)
                .fillMaxWidth()
                .padding(horizontal = 12.dp),
            contentAlignment = Alignment.Center,
        ) {
            IpodNowPlayingControlLanes(
                state = controls,
                playback = playback,
                ownedPositionMs = ownedPositionMs,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

/** tannerv metadata perspective depth ratio: 1000px camera for a 128px cover. */
private const val NowPlayingCameraDepthRatio = 1000f / 128f

/** RenderNode/Sk3DView treats the camera distance as inches: 72 points each. */
private const val NowPlayingCameraInchPoints = 72f

/**
 * Now Playing art: up-to-128 dp **max edge**, capped so the square-worst-case
 * cover x 1.25 assembly preserves symmetric vertical breathing room inside the
 * 70% row on compact LCDs. The painted surface matches the decoded artwork
 * aspect contained in that max edge; rotateY 35° uses the tannerv 7.8125×
 * camera against the max artwork edge (not the assembly including the strip).
 * Strip height is 25% of the painted height. Default cover only when artwork
 * is missing. Pixel [TrackCover] / [PlayerCover] paths are unchanged.
 */
@Composable
private fun IpodReflectiveCover(
    track: Track,
    coverSize: Dp,
    modifier: Modifier = Modifier,
) {
    val defaultPainter = painterResource(Res.drawable.ipod_default_cover)
    val urls = trackCoverUrls(track, coverRequestPx(coverSize))
    val painter = rememberIpodCoverPainter(
        urls = urls,
        coverSize = coverSize,
        contentScale = ContentScale.Fit,
        filterQuality = FilterQuality.Medium,
        fallbackPainter = defaultPainter,
    )
    val (srcW, srcH) = rememberIpodCoverSourcePx(painter)
    val (coverW, coverH) = ipodFitCoverInMax(coverSize, srcW, srcH)
    val paintedHeightPx = with(LocalDensity.current) { coverH.roundToPx().toFloat() }
    IpodReflectedCover(
        painter = painter,
        coverSize = coverW,
        coverHeight = coverH,
        modifier = modifier.graphicsLayer {
            rotationY = 35f
            // Upstream metadata perspective is a 1000px camera depth for a 128px
            // cover — depth ratio 7.8125x the artwork edge. RenderNode camera
            // math treats cameraDistance as inches and multiplies by 72 into
            // points while layer coordinates are physical pixels, so the
            // effective pixel depth is 72 * cameraDistance (the same derivation
            // as coverFlowCameraDistance). Matching the ratio at any density
            // and any capped cover size therefore requires
            // cameraDistance = maxEdgePx * 7.8125 / 72. Portrait art is narrower
            // than the max edge, so size.width would over-foreshorten; use the
            // larger of the layer width and the painted cover height (the cover
            // card, not the assembly including the strip).
            cameraDistance = maxOf(size.width, paintedHeightPx) *
                NowPlayingCameraDepthRatio / NowPlayingCameraInchPoints
            transformOrigin = TransformOrigin(0.5f, 0.5f)
            clip = false
        },
        contentDescription = track.name,
        showPlaceholder = false,
        showArtworkBorder = true,
    )
}

@Composable
private fun PlayerCover(
    trackId: String,
    coverUrls: List<String>,
    size: Dp,
    onClick: (() -> Unit)? = null,
) {
    val shape = PixelCornerShape(steps = 3, step = 2.dp)
    // themepack-visual-v4 §0#10：`player_cover_default`——占位/失败兜底处
    // painter Success → Image(Crop) 满幅替 72dp Music 图标；非 Success 原样
    val coverDefault = LocalPixelDecor.current.playerCoverDefaultPath
        ?.let { rememberDecorPainter(it) }
        ?.takeIf { it.state.collectAsState().value is AsyncImagePainter.State.Success }
    Box(
        modifier = Modifier
            .size(size)
            .pixelShadow(offset = 4.dp, color = PixelColors.pxShadow, shape = shape)
            .then(
                if (onClick != null) {
                    Modifier.clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        role = Role.Button,
                        onClickLabel = "查看歌词",
                        onClick = onClick,
                    )
                } else {
                    Modifier
                },
            ),
    ) {
        Crossfade(
            targetState = trackId to coverUrls,
            animationSpec = tween(150, easing = LinearEasing),
            label = "cover",
        ) { (_, frameUrls) ->
            // ytimg 大图走固定档位（maxres→sd→hq）——缺档上游 404，Error 时顺链
            // 降档重试。游标逐帧持有：content slot 按 targetState 分组组合——渐隐
            // 窗内旧帧保自身已收敛 index（不被新链头重渲染闪占位、旧帧 Error 也
            // 推不进新帧游标），新帧恒从 0 起；末档失败保持 Error 透出占位图标
            var frameIndex by remember(frameUrls) { mutableIntStateOf(0) }
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clip(shape)
                    .background(PixelColors.pxSurfaceHi),
                contentAlignment = Alignment.Center,
            ) {
                val frameUrl = frameUrls.getOrNull(frameIndex)
                if (frameUrl == null) {
                    PlayerCoverPlaceholder(coverDefault)
                } else {
                    SubcomposeAsyncImage(
                        model = frameUrl,
                        contentDescription = null,   // 标题文本紧邻其下，图片仅装饰
                        modifier = Modifier.fillMaxSize(),
                        // 错误换档：缺档 404 → 顺链降档（onState 为请求事件回调，
                        // 组合外直写游标安全；内容 lambda 里判 Error + LaunchedEffect
                        // 有陈旧 Error 连跳档窗——painter state 重置滞后一拍）
                        onState = {
                            if (it is AsyncImagePainter.State.Error &&
                                frameIndex < frameUrls.lastIndex
                            ) {
                                frameIndex++
                            }
                        },
                        contentScale = ContentScale.Crop,
                        filterQuality = FilterQuality.None,
                    ) {
                        val state by painter.state.collectAsState()
                        if (state is AsyncImagePainter.State.Success) {
                            SubcomposeAsyncImageContent()
                        } else {
                            PlayerCoverPlaceholder(coverDefault)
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
 * themepack-visual-v4 §0#10 封面占位件：decor `player_cover_default` painter
 * Success → `Image(Crop)` 满幅（外层 clip(shape) 已切角）；非 Success/无槽
 * → 原 72dp `Music` 像素图标回落。
 */
@Composable
private fun PlayerCoverPlaceholder(coverDefault: AsyncImagePainter?) {
    if (coverDefault != null) {
        Image(
            painter = coverDefault,
            contentDescription = null,
            modifier = Modifier.fillMaxSize(),
            contentScale = ContentScale.Crop,
        )
    } else {
        Icon(
            PixelIcons.Music,
            contentDescription = null,
            modifier = Modifier.size(72.dp),
            tint = PixelColors.pxBorder.copy(alpha = 0.4f),
        )
    }
}

/**
 * §6.8 特性 chips 行：`FlowRow` 居中可折行。VIP/来源用 caption 徽标
 *（CJK 安全，§3.2——`chip` 8sp 只配拉丁短词）；音质/倍速是可点 `PixelChip`
 *（点击开对应 sheet——行为同原 TextButton 入口）。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FeatureChipsRow(
    item: QueueItem,
    playback: PlaybackUiState,
    quality: Int,
    onQualityClick: () -> Unit,
    onSpeedClick: () -> Unit,
    /** 来源 FeatureTag 字色（pxTextDim 槽）——坐染层有效底时传地板解后色 */
    dimColor: Color = PixelColors.pxTextDim,
) {
    val track = item.track
    // 来源标签约定：播放页 chip 位宽足，用全称（"YouTube"）；
    // 列表行徽标位紧，用短称（"YT"，见 TrackRow.SourceBadge）
    val sourceLabel = when (track.sourceKind()) {
        SourceKind.BILIBILI -> "B站"
        SourceKind.YOUTUBE -> "YouTube"
        SourceKind.QQ -> "QQ"
        SourceKind.FILE -> "上传"
        SourceKind.NETEASE -> null
    }
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (track.isVip) {
            FeatureTag(
                "VIP",
                color = PixelColors.pxWarn,
                modifier = Modifier.align(Alignment.CenterVertically),
            )
        }
        sourceLabel?.let {
            FeatureTag(
                it,
                color = dimColor,
                modifier = Modifier.align(Alignment.CenterVertically),
            )
        }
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
    }
}

/**
 * 行内像素小牌（TrackRow SourceTag/[PixelTag] 同款）：`caption` 档保 CJK 10sp
 * 下限（§3.2——`chip` 8sp Silkscreen 只配拉丁短词，「B站/上传/已下载」会跌回
 * 系统小字）。播放页 chip 位 24dp 高槽经 `modifier` 传入共享徽标。
 */
@Composable
private fun FeatureTag(label: String, color: Color, modifier: Modifier = Modifier) {
    PixelTag(label = label, color = color, modifier = modifier.height(24.dp))
}

/**
 * §5.2/§6.8 播放/暂停主键：68dp `pxPrimary` Filled 大切角块（2dp `pxBorderHi`
 * 描边 + 4dp 投影，按压落影）。
 * P1/P3：`playingIntent`（pWR 意图位）定 ⏸/▶——「显⏸点下必 pause」；
 * `buffering`（调用方预筛 `buffering && playingIntent`——无播放意图的缓冲
 * 不挂菊花）时图标换 8 向步进菊花（仍可点=pause），缓冲期不再沉默。
 *
 * themepack-visual-v4 §0#10：对应态皮肤 painter（play/pause 按
 * `playingIntent` 换图）Success → `Image(Fit)` 60dp/键区 68dp 替像素块；
 * buffering 仍走既有菊花分支（皮肤件无缓冲图，回落像素菊花）——故皮肤态
 * 永不与缓冲菊花同框。
 */
@Composable
private fun PlayTransportButton(
    playingIntent: Boolean,
    buffering: Boolean,
    onClick: () -> Unit,
    playPainter: AsyncImagePainter? = null,
    pausePainter: AsyncImagePainter? = null,
) {
    // v4 §0#10：皮肤件激活（对应态 painter Success 由调用方预筛）且非缓冲 →
    // 皮肤主键顶替；语义文案与像素分支全同（暂停/播放）
    val decorPainter = if (playingIntent) pausePainter else playPainter
    if (!buffering && decorPainter != null) {
        DecorTransportButton(
            painter = decorPainter,
            imageSize = 60.dp,
            boxSize = 68.dp,
            onClick = onClick,
            contentDescription = if (playingIntent) "暂停" else "播放",
        )
        return
    }
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    // v4 §0#11：按压平移与 pixelShadow/pixelFrame 影偏移同闸——softChrome
    // 时收敛 2dp 保「落到影位」语义；无包/暗包原值零变化
    val softChrome = LocalPixelDecor.current.softChrome
    val translatePx = with(LocalDensity.current) { (if (softChrome) 2.dp else 4.dp).toPx() }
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
                contentDescription = when {
                    buffering -> "缓冲中"
                    playingIntent -> "暂停"
                    else -> "播放"
                }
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
                .size(68.dp)
                .pixelFrame(
                    shape = PixelCornerShape(steps = 3, step = 2.dp),
                    backgroundColor = PixelColors.pxPrimary,
                    borderColor = PixelColors.pxBorderHi,
                    borderWidth = 2.dp,
                    shadowColor = if (pressed) null else PixelColors.pxShadow,
                ),
            contentAlignment = Alignment.Center,
        ) {
            if (buffering) {
                // PixelLoaderStyle.Spin 同源的步进自旋——68dp 主键内行内菊花
                val degrees = rememberSpinDegrees()
                Icon(
                    imageVector = PixelIcons.Loader,
                    contentDescription = null,
                    tint = PixelColors.pxOnPrimary,
                    modifier = Modifier
                        .size(32.dp)
                        .graphicsLayer { rotationZ = degrees },
                )
            } else {
                Icon(
                    imageVector = if (playingIntent) PixelIcons.Pause else PixelIcons.Play,
                    contentDescription = null,
                    tint = PixelColors.pxOnPrimary,
                    modifier = Modifier.size(32.dp),
                )
            }
        }
    }
}

/**
 * themepack-visual-v4 §0#10 皮肤运输键：decor painter（调用方已筛 Success）
 * → `Image(Fit)` 替像素图标。触控盒 [boxSize] 沿用像素档（prev/next 52dp、
 * play/pause 68dp，均 ≥48dp 达标——v5 §0#7 收钮），图件 [imageSize] 按规格 40/60dp；
 * 按压反馈 = `graphicsLayer` α 0.65（皮肤件自带完成稿底衬，不再用像素
 * 平移落影）。contentDescription/Role.Button 与 PixelIconButton 分支全同。
 */
@Composable
private fun DecorTransportButton(
    painter: AsyncImagePainter,
    imageSize: Dp,
    boxSize: Dp,
    onClick: () -> Unit,
    contentDescription: String,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    Box(
        Modifier
            .size(boxSize)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                role = Role.Button,
                onClick = onClick,
            )
            .semantics { this.contentDescription = contentDescription },
        contentAlignment = Alignment.Center,
    ) {
        Image(
            painter = painter,
            contentDescription = null,
            contentScale = ContentScale.Fit,
            modifier = Modifier
                .size(imageSize)
                .graphicsLayer { alpha = if (pressed) 0.65f else 1f },
        )
    }
}

/**
 * §6.8 次级动作钮：ghost 图标 + caption 标签（列整体 48dp+ 触控，单击语义
 * 合并成一个节点——a11y 朗读 = label）。
 * `iconTint` 显式传入时禁用态也用之（「下载中」进行中 `pxInfo`，§2.1）；
 * 缺省 `Unspecified` → enabled `pxText` / disabled `pxTextDim`。
 * caption 字色取 [dimColor]（pxTextDim 槽——坐染层有效底时传地板解后色；
 * 禁用态在其上再乘 0.6α）。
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
    dimColor: Color = PixelColors.pxTextDim,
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
            imageVector = io.github.aimkiray.meowsync.ui.ipod.chromeIcon(icon),
            contentDescription = null,
            tint = when {
                iconTint != Color.Unspecified ->
                    io.github.aimkiray.meowsync.ui.pixel.chromeColor(iconTint)
                enabled -> io.github.aimkiray.meowsync.ui.pixel.chromeColor(PixelColors.pxText)
                else -> io.github.aimkiray.meowsync.ui.pixel.chromeColor(PixelColors.pxTextDim)
            },
            modifier = Modifier.size(20.dp),
        )
        Spacer(Modifier.height(4.dp))
        PixelText(
            text = label,
            style = PixelTypography.caption,
            color = if (enabled) dimColor else dimColor.copy(alpha = 0.6f),
            maxLines = 1,
        )
    }
}

/** seek 后轮询追平判定窗口：|positionMs - target| ≤ 750ms 即视为到位 */
private const val PENDING_SEEK_TOLERANCE_MS = 750L
/** pending 兜底超时：seek 未生效/轮询停滞时 1.5s 归还实时进度 */
private const val PENDING_SEEK_TIMEOUT_MS = 1500L

/**
 * pending 归还判定（JVM 直测）：落入容差窗即归还；否则按发起侧（pendingFromMs）
 * 与目标侧方向分判——前向须轮询越过目标（P ≥ T，着陆前陈旧小值恒在异侧不误触发）；
 * 后向以发起侧水位判落地（P < from）：播放位置只前漂，着陆前陈旧轮询恒 ≥ from
 *（暂停恒等），P < from 唯一含义 = 后向不连续已发生 = seek 已落地——严格包含
 * P ≤ T，且免疫落地后漂出容差窗的常规情形（倍速下首轮着陆轮询可漂出容差窗，
 * 旧 `P <= T` 条款对此失守 → pending 冻结到超时前跳）。已知残例：落地后单轮
 * 轮询漂过 from（需倍速 > 1.5× 且后向 gap < 500·speed ms）时 P ≥ from 与
 * 着陆前陈旧值不可区分——(P, T, from) 三元组对此不可判，退化至 1.5s 超时
 * 归还（有界，与旧判据同包络，非回归）。
 */
internal fun pendingSeekSettled(positionMs: Long, pendingMs: Long, pendingFromMs: Long): Boolean =
    abs(positionMs - pendingMs) <= PENDING_SEEK_TOLERANCE_MS ||
        if (pendingFromMs <= pendingMs) positionMs >= pendingMs else positionMs < pendingFromMs

/**
 * `SeekBar.onValueChangeFinished` 的提交目标解算（R6-04 真决策纯函）：
 * 松手 `dragValue` 为 NaN（键控重置后松手/空 finish 帧）→ null 不 seek；
 * 否则 `dragValue * durationMs` 得目标位。调用点须**活读** `dragValue`
 * state——M3 `setProgress`（a11y）在同帧内先写 dragValue 再同步回调
 * finish，组合期 `dragging` 快照恒旧（M3 语义对齐 MiniPlayer `onDragEnd`
 * 活读同形）；活读语义本身无纯函可钉，此函只钉「NaN 拒 + fraction 换算」。
 */
internal fun finishSeekTarget(dragValue: Float, durationMs: Long): Long? =
    dragValue.takeUnless { it.isNaN() }?.let { (it * durationMs).toLong() }

/**
 * 可拖进度条 + 双端 `mono` 时间标签（拖动/pending 值均按条目键控——同曲异条目
 * 亦不串 seek，R4-02：A 条目的 pending/活动拖放不得压过新条目的闸后 0）。
 * 松手后 500ms 轮询的 `positionMs` 仍滞后，`pendingSeekMs` 钉住目标位消回跳：
 * 轮询追平即提前归还，超时兜底归还。
 * 轨道点按在 Initial pass 上自算 fraction → 置 pending + 立即 seek（无拖动阶段，
 * thumb/标签即时跳位）；拖动事件不消费，全量透传给 Slider 原手势。
 */
@Composable
private fun SeekBar(
    queueId: Long,
    positionMs: Long,
    durationMs: Long,
    /** (targetMs, gestureQueueId)——R5-02：手势携本条目的 queueId，QM 锁内校验拒动新条目 */
    onSeek: (Long, Long) -> Unit,
    /** 双端 mono 时间标签字色（pxTextDim 槽）——坐染层有效底时传地板解后色 */
    dimColor: Color = PixelColors.pxTextDim,
) {
    var dragValue by remember(queueId) { mutableFloatStateOf(Float.NaN) }
    // 松手/点按的目标位暂存：thumb+标签先钉在这里，等轮询追平或超时再交还实时值
    var pendingSeekMs by remember(queueId) { mutableStateOf<Long?>(null) }
    // seek 发起侧水位（置 pending 当时的 positionMs）：方向感知归还的参照侧
    var pendingSeekFromMs by remember(queueId) { mutableStateOf<Long?>(null) }
    val dragging = !dragValue.isNaN()
    val effectivePosition = if (dragging) {
        (dragValue * durationMs).toLong()
    } else {
        pendingSeekMs ?: positionMs
    }
    // pointerInput 内取用最新值，避免 durationMs 抖动重启手势协程
    val currentDurationMs by rememberUpdatedState(durationMs)
    val currentPositionMs by rememberUpdatedState(positionMs)
    val currentOnSeek by rememberUpdatedState(onSeek)

    // 轮询追平 pending 目标即提前归还实时进度
    LaunchedEffect(positionMs, pendingSeekMs) {
        val pending = pendingSeekMs ?: return@LaunchedEffect
        // 容差内命中；或方向感知判落地：前向轮询越过目标、后向低于发起侧水位
        //（陈旧轮询恒在异侧/恒 ≥from 不误触发，落地后前漂出容差窗也不冻结——
        // 单轮漂过 from 的已知残例除外，见 pendingSeekSettled KDoc）
        if (pendingSeekSettled(positionMs, pending, pendingSeekFromMs ?: positionMs)) {
            pendingSeekMs = null
            pendingSeekFromMs = null
        }
    }
    // 超时兜底：seek 未生效/轮询停滞时归还，防 thumb 钉死在目标位
    LaunchedEffect(pendingSeekMs) {
        if (pendingSeekMs == null) return@LaunchedEffect
        delay(PENDING_SEEK_TIMEOUT_MS)
        pendingSeekMs = null
        pendingSeekFromMs = null
    }

    Column(Modifier.fillMaxWidth()) {
        // §5.8 PixelSlider：M3 Slider 底层（手势/progressSemantics 全继承），
        // thumb=10×22 切角块，track=6+2 分段像素轨
        // R5-02：queueId 键控重挂载子树——条目翻新时 Slider 内部拖动协程随
        // 组合销毁（gestureEndAction 不再发 finish），在飞拖放不会跨条目提交
        key(queueId) {
            PixelSlider(
            value = progressFraction(effectivePosition, durationMs),
            onValueChange = {
                dragValue = it
                pendingSeekMs = null   // 新拖动覆盖残留 pending
                pendingSeekFromMs = null
            },
            onValueChangeFinished = {
                // 活读 state：a11y setProgress 在同帧内先写 dragValue 再同步
                // 回调——组合期 `dragging` 快照恒旧（R6-04：静止帧 finish 见
                // dragging=false 跳 seek 且 M3 返 true 丢令；M3 语义对齐
                // MiniPlayer onDragEnd 活读同形）
                finishSeekTarget(dragValue, durationMs)?.let { target ->
                    pendingSeekMs = target   // 钉住目标位，待轮询追平（消松手回跳）
                    pendingSeekFromMs = positionMs   // 发起侧水位（回调现场实参）
                    onSeek(target, queueId)
                }
                dragValue = Float.NaN
            },
            enabled = durationMs > 0,
            modifier = Modifier
                .fillMaxWidth()
                // 点按 seek：挂在 Initial pass（先于 Slider 内部手势见事件——
                // Slider 自带 detectTapGestures 会把 down 消费掉，Main pass 上
                // 的 tap 检测拿不到事件）。tap 命中即消费 up，阻断 Slider 原生
                // tap 路径、走统一 pending；拖动位移被消费时 Final pass 检出 →
                // 返回 null 取消，整段拖动透传不干扰。
                .pointerInput(queueId) {
                    awaitEachGesture {
                        awaitFirstDown(
                            requireUnconsumed = false,
                            pass = PointerEventPass.Initial,
                        )
                        val up = waitForUpOrCancellation(PointerEventPass.Initial)
                        val duration = currentDurationMs
                        if (up != null && duration > 0 && size.width > 0) {
                            up.consume()
                            val fraction = (up.position.x / size.width).coerceIn(0f, 1f)
                            val target = (fraction * duration).toLong()
                            pendingSeekMs = target   // 无拖动阶段：pending 即即时反馈
                            pendingSeekFromMs = currentPositionMs   // 发起侧水位
                            currentOnSeek(target, queueId)
                        }
                    }
                },
            )
        }
        Row(Modifier.fillMaxWidth()) {
            PixelText(
                formatDurationMs(effectivePosition),
                style = PixelTypography.mono,
                color = dimColor,
            )
            Spacer(Modifier.weight(1f))
            PixelText(
                if (isIpodChrome() && durationMs > 0) {
                    "−${formatDurationMs((durationMs - effectivePosition).coerceAtLeast(0))}"
                } else {
                    formatDurationMs(durationMs)
                },
                style = PixelTypography.mono,
                color = dimColor,
            )
        }
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun IpodSpeedOverlay(
    current: Float,
    onSelect: (Float) -> Unit,
    onDismiss: () -> Unit,
) {
    val initialIndex = remember(current) {
        SPEED_OPTIONS.indexOfFirst { abs(it - current) < 0.001f }.coerceAtLeast(0)
    }
    var highlight by remember { mutableIntStateOf(initialIndex) }
    val liveHighlight = rememberLiveSelectionIndex(highlight)
    val enabled = remember { List(SPEED_OPTIONS.size) { true } }
    val listState = rememberLazyListState()

    IpodLcdOverlay {
        val lcd = LocalIpodColors.current
        LaunchedEffect(highlight) {
            listState.jumpToSelectedIfHidden(highlight)
        }
        BackHandler(enabled = LocalIpodDestinationActive.current) { onDismiss() }
        IpodMenuTarget(
            itemCount = SPEED_OPTIONS.size,
            onStep = { delta ->
                val next = liveHighlight.step(enabled, delta).coerceAtLeast(0)
                liveHighlight.sync(next)
                highlight = next
            },
            onActivate = {
                SPEED_OPTIONS.getOrNull(liveHighlight.current)?.let { speed ->
                    onSelect(speed)
                    onDismiss()
                }
            },
            onLocalBack = {
                onDismiss()
                true
            },
        )
        Column(
            Modifier
                .fillMaxSize()
                .background(lcd.background),
        ) {
            IpodStatusBar(
                title = IpodMenuTree.SPEED_TITLE,
                playing = LocalIpodPlaying.current,
            )
            LazyColumn(Modifier.fillMaxSize(), state = listState) {
                itemsIndexed(SPEED_OPTIONS, key = { _, speed -> speed }) { index, speed ->
                    IpodSettingsRow(
                        label = speedLabel(speed),
                        value = if (abs(speed - 1.0f) < 0.001f) "默认" else null,
                        selected = index == highlight,
                        navigable = false,
                        checked = abs(speed - current) < 0.001f,
                        onClick = {
                            highlight = index
                            onSelect(speed)
                            onDismiss()
                        },
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun IpodQualityOverlay(
    currentBr: Int,
    onSelect: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    val initialIndex = remember(currentBr) {
        QUALITY_OPTIONS.indexOfFirst { it.first == currentBr }.coerceAtLeast(0)
    }
    var highlight by remember { mutableIntStateOf(initialIndex) }
    val liveHighlight = rememberLiveSelectionIndex(highlight)
    val enabled = remember { List(QUALITY_OPTIONS.size) { true } }
    val listState = rememberLazyListState()

    IpodLcdOverlay {
        val lcd = LocalIpodColors.current
        LaunchedEffect(highlight) {
            listState.jumpToSelectedIfHidden(highlight)
        }
        BackHandler(enabled = LocalIpodDestinationActive.current) { onDismiss() }
        IpodMenuTarget(
            itemCount = QUALITY_OPTIONS.size,
            onStep = { delta ->
                val next = liveHighlight.step(enabled, delta).coerceAtLeast(0)
                liveHighlight.sync(next)
                highlight = next
            },
            onActivate = {
                QUALITY_OPTIONS.getOrNull(liveHighlight.current)?.let { (br, _, _) ->
                    onSelect(br)
                    onDismiss()
                }
            },
            onLocalBack = {
                onDismiss()
                true
            },
        )
        Column(
            Modifier
                .fillMaxSize()
                .background(lcd.background),
        ) {
            IpodStatusBar(
                title = IpodMenuTree.QUALITY_TITLE,
                playing = LocalIpodPlaying.current,
            )
            LazyColumn(Modifier.fillMaxSize(), state = listState) {
                itemsIndexed(QUALITY_OPTIONS, key = { _, (br, _, _) -> br }) { index, (br, label, desc) ->
                    IpodSettingsRow(
                        label = label,
                        value = desc,
                        selected = index == highlight,
                        navigable = false,
                        checked = br == currentBr,
                        onClick = {
                            highlight = index
                            onSelect(br)
                            onDismiss()
                        },
                    )
                }
            }
        }
    }
}
