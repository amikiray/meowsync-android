package io.github.aimkiray.meowsync.feature.player

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import androidx.navigation.compose.currentBackStackEntryAsState
import io.github.aimkiray.meowsync.ui.nav.routeBase
import io.github.aimkiray.meowsync.core.model.Track
import io.github.aimkiray.meowsync.core.playback.LoopMode
import io.github.aimkiray.meowsync.core.playback.QueueItem
import io.github.aimkiray.meowsync.core.playback.QueueState
import io.github.aimkiray.meowsync.feature.onboarding.LocalNavEntryId
import io.github.aimkiray.meowsync.feature.onboarding.popOrHome
import io.github.aimkiray.meowsync.ui.adaptive.AdaptiveWidths
import io.github.aimkiray.meowsync.ui.adaptive.centeredContentPadding
import io.github.aimkiray.meowsync.ui.adaptive.centeredMaxWidth
import io.github.aimkiray.meowsync.ui.components.AddToPlaylistSheet
import io.github.aimkiray.meowsync.ui.components.SuppressSheetChrome
import io.github.aimkiray.meowsync.ui.components.TrackCover
import io.github.aimkiray.meowsync.ui.components.TrackMenuSheet
import io.github.aimkiray.meowsync.ui.ipod.IpodLcdFontFamily
import io.github.aimkiray.meowsync.ui.ipod.IpodRawMenuTarget
import io.github.aimkiray.meowsync.ui.ipod.IpodSectionHeaderHeight
import io.github.aimkiray.meowsync.ui.ipod.IpodStatusBar
import io.github.aimkiray.meowsync.ui.ipod.IpodTypography
import io.github.aimkiray.meowsync.ui.ipod.LocalIpodColors
import io.github.aimkiray.meowsync.ui.ipod.LocalIpodPlaying
import io.github.aimkiray.meowsync.ui.ipod.chromeIcon
import io.github.aimkiray.meowsync.ui.ipod.ipodMenuStepDelta
import io.github.aimkiray.meowsync.ui.ipod.isIpodChrome
import io.github.aimkiray.meowsync.ui.ipod.jumpToSelectedIfHidden
import io.github.aimkiray.meowsync.ui.ipod.rememberLiveSelectionIndex
import io.github.aimkiray.meowsync.ui.ipod.wheelActivateIfUnlocked
import io.github.aimkiray.meowsync.ui.ipod.wheelLocalBackOverlay
import io.github.aimkiray.meowsync.ui.ipod.wheelStepIfUnlocked
import io.github.aimkiray.meowsync.ui.pixel.PixelButton
import io.github.aimkiray.meowsync.ui.pixel.PixelButtonSize
import io.github.aimkiray.meowsync.ui.pixel.PixelButtonVariant
import io.github.aimkiray.meowsync.ui.pixel.PixelColors
import io.github.aimkiray.meowsync.ui.pixel.PixelDialog
import io.github.aimkiray.meowsync.ui.pixel.PixelDivider
import io.github.aimkiray.meowsync.ui.pixel.PixelEmptyState
import io.github.aimkiray.meowsync.ui.pixel.PixelIconButton
import io.github.aimkiray.meowsync.ui.pixel.PixelIcons
import io.github.aimkiray.meowsync.ui.pixel.PixelLine
import io.github.aimkiray.meowsync.ui.pixel.PixelMarquee
import io.github.aimkiray.meowsync.ui.pixel.PixelSnackbarHost
import io.github.aimkiray.meowsync.ui.pixel.PixelText
import io.github.aimkiray.meowsync.ui.pixel.PixelTopBar
import io.github.aimkiray.meowsync.ui.pixel.PixelTypography
import io.github.aimkiray.meowsync.ui.pixel.platformNavBottomPadding
import io.github.aimkiray.meowsync.ui.pixel.rememberBlink
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.koin.compose.viewmodel.koinViewModel

/**
 * §13.4 queue 屏：「之前的播放 / 正在播放 / 待播 / 队列」四区段 + 长按拖动排序 +
 * 左滑删除 + clearNextUp + 底部「共 n 首」。
 *
 * 四区段全部派生自 `QueueState`（§9.1 单一索引空间）：行内下标即 `items` 下标，
 * 拖动/删除直接传下标给 `QueueManager.moveQueueItem/removeQueueItem`。
 * 长按拖动仅未来区段可排（`index > currentIndex`，§9.4 moveInBounds 域；
 * 行尾不再画柄图标，⋯ 菜单含上移/下移保底）。
 *
 * 路由："queue"。U5 NavHost 挂 `QueueScreen(navController)`。
 *
 * §6.11 像素换皮（Finamp `queue_list.dart` 对应）：
 * - `PixelTopBar` + `stickyHeader` 节头 = `pxBg@0.85` 半透 scrim caption `pxTextDim` + 全宽 `1dp` 下线；
 * - 行 = 52dp 紧凑像素行：leading 40dp `TrackCover`，曲名 marquee，
 *   trailing = mono 时长 + `MoreVertical` ghost；
 * - current 行 = 左 `3dp pxPrimary` 条 + `pxPrimary` 曲名 + `Waveform` 前置闪烁
 *   （仅播放中闪，暂停恒暗）；
 * - 拖拽中行 `pxSurfaceHi`，滑删底 `pxError@18%` + `Trash`
 *   （非当前行透底、底衬按扫删激活门控——静止帧底衬不渲；当前行禁删
 *   且底衬恒不渲，`pxPrimary@8%` 半透明行底会透出红底/Trash 叠在
 *   同位置 ⋮ 上，删除走 ⋯ 菜单）；
 * - 右下悬浮「跳回当前播放」钮——当前行滚出视口时出现（Finamp jumpToCurrent）。
 */
@OptIn(ExperimentalComposeUiApi::class)   // CMP BackHandler 实验面（原 androidx.activity BackHandler 平移）
@Composable
fun QueueScreen(
    nav: NavController,
    vm: QueueViewModel = koinViewModel(),
) {
    val queue by vm.queueState.collectAsStateWithLifecycle()
    val isPlaying by vm.isPlaying.collectAsStateWithLifecycle()
    // download-refresh §5.4：sheet「删除已下载」双闸查表 + 确认候选
    val downloadStates by vm.downloadStates.collectAsStateWithLifecycle()
    var deleteTrackCandidate by remember { mutableStateOf<Track?>(null) }
    // 候选规格 B §E 一致性扩展：行 ⋮「添加到歌单」picker 候选 + 目标曲暂存
    val addablePlaylists by vm.addablePlaylists.collectAsStateWithLifecycle()
    var addToPlaylistTarget by remember { mutableStateOf<Track?>(null) }
    val snackbarHost = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    LaunchedEffect(vm) {
        vm.notice.collect { msg -> snackbarHost.showSnackbar(msg) }
    }

    // unlock-manual §6.4 换源面板：queue 屏自持 SourcePickerViewModel——
    // 可对任意队列曲开面板（不限正播曲，绑/解绑是曲级写）
    val sourceVm: SourcePickerViewModel = koinViewModel()
    val sourcePickerState by sourceVm.pickerState.collectAsStateWithLifecycle()
    LaunchedEffect(sourceVm) {
        sourceVm.notice.collect { msg -> snackbarHost.showSnackbar(msg) }
    }

    // 系统返回键与顶栏返回同语义——栈可弹时交还 NavHost（支持预测性返回）；
    // 仅栈顶且无法 pop 时拦截回 home，避免阻塞子页转场与返回链
    val entryId = LocalNavEntryId.current
    val currentEntry by nav.currentBackStackEntryAsState()
    val isQueueTop = routeBase(currentEntry?.destination?.route) == "queue"
    val canPop = isQueueTop && nav.previousBackStackEntry != null
    BackHandler(enabled = isQueueTop && !canPop) { nav.popOrHome(entryId) }

    // v5 C-4/§0#3：在场即登记 sheet chrome 抑制令牌——player 上压 queue 时
    // 底槽不空裸，壁纸/透明容器铺满手势区（嵌套 sheet 经集合语义共存）
    SuppressSheetChrome()

    val ipod = isIpodChrome()
    val listState = rememberLazyListState()
    val rowHeightPx = with(LocalDensity.current) {
        QUEUE_ROW_HEIGHT_DP.dp.toPx()
    }
    // scrollToItem 落点让位 sticky 节头：「正在播放」节头（pxBg@0.85 半透 scrim）钉在视口顶，
    // 0 偏移会把当前行顶缘压进节头底——scrollOffset 取负节头高，行顶让到节头
    // 下沿（语义：scrollToItem(i, s) 落位后行顶 = -s，LyricsScreen 居中同款）。
    // 节头高按 SectionHeader 推导：top 8dp + caption 行高 + bottom 2dp + 1dp 下线
    // （caption 行高走 sp 随用户字号缩放——读样式现值不沉常量；默认字号 ≈25dp）
    val sectionHeaderHeightPx = with(LocalDensity.current) {
        if (ipod) {
            IpodSectionHeaderHeight.toPx().roundToInt()
        } else {
            ((8.dp + 2.dp + 1.dp).toPx() + PixelTypography.caption.lineHeight.toPx()).roundToInt()
        }
    }
    val dragState = remember(rowHeightPx) { QueueDragState(rowHeightPx) }
    var menuFor by remember { mutableStateOf<Pair<Long, Track>?>(null) }   // queueId + track

    var wheelSelectedIndex by rememberSaveable { mutableIntStateOf(queue.currentIndex.coerceAtLeast(0)) }
    val liveWheelSelectedIndex = rememberLiveSelectionIndex(wheelSelectedIndex)
    var wheelSelectionInitialized by rememberSaveable { mutableStateOf(queue.items.isNotEmpty()) }
    LaunchedEffect(queue.items.size, queue.currentIndex) {
        if (queue.items.isEmpty()) {
            wheelSelectionInitialized = false
            wheelSelectedIndex = 0
        } else if (!wheelSelectionInitialized) {
            wheelSelectedIndex = queue.currentIndex.coerceIn(0, queue.items.lastIndex)
            wheelSelectionInitialized = true
        } else if (wheelSelectedIndex !in queue.items.indices) {
            wheelSelectedIndex = wheelSelectedIndex.coerceIn(0, queue.items.lastIndex)
        }
    }
    val overlayOpen = menuFor != null ||
        deleteTrackCandidate != null ||
        addToPlaylistTarget != null ||
        sourcePickerState !is SourcePickerViewModel.SourcePickerState.Closed

    if (ipod) {
        IpodRawMenuTarget(
            onStep = { rotation ->
                wheelStepIfUnlocked(overlayOpen, ipodMenuStepDelta(rotation, queue.items.size)) { delta ->
                    val next = liveWheelSelectedIndex.stepClamped(queue.items.size, delta)
                    if (next >= 0) {
                        wheelSelectedIndex = next
                        val lazyIdx = queueItemToLazyIndex(queue, next)
                        if (lazyIdx >= 0) {
                            scope.launch {
                                listState.jumpToSelectedIfHidden(
                                    index = lazyIdx,
                                    topInsetPx = sectionHeaderHeightPx,
                                )
                            }
                        }
                    }
                }
            },
            onActivate = {
                wheelActivateIfUnlocked(overlayOpen) {
                    val target = queue.items.getOrNull(liveWheelSelectedIndex.current) ?: return@wheelActivateIfUnlocked
                    if (target.queueId == queue.current?.queueId) {
                        vm.togglePlayPause()
                    } else {
                        vm.playAtQueueId(target.queueId)
                    }
                }
            },
            onLocalBack = {
                wheelLocalBackOverlay(
                    overlayOpen = overlayOpen,
                    dismissOverlay = {
                        when {
                            sourcePickerState !is SourcePickerViewModel.SourcePickerState.Closed -> {
                                val busy = (sourcePickerState as? SourcePickerViewModel.SourcePickerState.Ready)?.busy == true
                                if (!busy) sourceVm.dismiss()
                            }
                            addToPlaylistTarget != null -> addToPlaylistTarget = null
                            deleteTrackCandidate != null -> deleteTrackCandidate = null
                            menuFor != null -> menuFor = null
                        }
                    },
                ) {
                    nav.popOrHome(entryId)
                    true
                }
            },
        )
    }

    // 拖动中指尖逼近视口边缘 → 列表自动滚动（滚动量补偿进 offsetY，行停在指下）
    AutoScrollOnDrag(listState, dragState)

    // §6.11「跳回当前播放」：当前行滚出视口时浮现；LazyColumn 绝对下标 =
    // prev 区（节头+行数，若有）+ 当前节头 1
    val currentRowLazyIndex = if (queue.current != null) {
        (if (queue.previousCount > 0) 1 + queue.previousCount else 0) + 1
    } else {
        -1
    }
    // 键控 remember：队列变动使 currentRowLazyIndex 更新时重建 derived 闭包
    val showJumpToCurrent by remember(currentRowLazyIndex) {
        derivedStateOf {
            currentRowLazyIndex >= 0 &&
                listState.layoutInfo.totalItemsCount > 0 &&
                listState.layoutInfo.visibleItemsInfo.none { it.index == currentRowLazyIndex }
        }
    }

    // §6.11 进场定位：首个 items 非空帧直跳当前曲行（scrollToItem 瞬移——
    // 动画滚动会闪首屏；LazyListState 在首布局前调用安全，直接记位）。
    // rememberSaveable 保旋屏/重组只跳一次（用户手滚位不被抢回）；items 非空
    // 但 current 未落地（currentRowLazyIndex=-1）时不跳也不置位——current
    // 后到时经第二键重启补跳一次。直跳后 current 行在视口 → FAB 自隐
    var autoPositioned by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(queue.items.isNotEmpty(), currentRowLazyIndex >= 0) {
        if (queue.items.isNotEmpty() && !autoPositioned && currentRowLazyIndex >= 0) {
            // 负节头高让位——否则行顶被 pinned「正在播放」节头盖住
            listState.scrollToItem(currentRowLazyIndex, scrollOffset = -sectionHeaderHeightPx)
            autoPositioned = true
        }
    }

    Scaffold(
        // v4 §0#5：透明容器——壁纸在场透 main_bg，无壁纸透 AppScaffold 垫底
        // pxBg+扫描线；消状态栏/页体接缝与转场双页叠影
        containerColor = Color.Transparent,
        snackbarHost = { PixelSnackbarHost(snackbarHost) },
        topBar = {
            if (ipod) {
                IpodStatusBar(
                    title = "播放队列",
                    playing = LocalIpodPlaying.current,
                )
            } else {
                PixelTopBar(
                    title = "播放队列",
                    navigationIcon = PixelIcons.ArrowLeft,
                    // 防御性兜底：栈空回 home（routeFor 不映射 queue——不会真作落地页）
                    onNavigation = { nav.popOrHome(entryId) },
                    navigationContentDescription = "返回",
                    actions = {
                        // 循环模式入口——与播放页运输行循环钮同形（§6.8）
                        QueueLoopButton(
                            loopMode = queue.loopMode,
                            onClick = vm::toggleLoop,
                        )
                    },
                )
            }
        },
        bottomBar = {
            if (queue.items.isNotEmpty()) {
                QueueFooter(queue)
            }
        },
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
    ) { padding ->
        if (queue.items.isEmpty()) {
            PixelEmptyState(
                icon = PixelIcons.BulletList,
                title = "队列为空",
                modifier = Modifier
                    .padding(padding)
                    .fillMaxSize(),
            )
        } else {
            Box(
                modifier = Modifier
                    .padding(padding)
                    .fillMaxSize(),
            ) {
                QueueList(
                    queue = queue,
                    isPlaying = isPlaying,
                    listState = listState,
                    dragState = dragState,
                    vm = vm,
                    wheelSelectedIndex = if (ipod) wheelSelectedIndex else -1,
                    onWheelSelect = { wheelSelectedIndex = it },
                    onMenu = { queueId, track -> menuFor = queueId to track },
                    onClearNextUp = vm::clearNextUp,
                    modifier = Modifier.fillMaxSize(),
                )
                if (showJumpToCurrent) {
                    val lcd = if (isIpodChrome()) LocalIpodColors.current else null
                    PixelIconButton(
                        icon = PixelIcons.Waveform,
                        onClick = {
                            // 与进场直跳同口径——负节头高把行顶让到 pinned 节头下沿
                            scope.launch {
                                listState.scrollToItem(
                                    currentRowLazyIndex,
                                    scrollOffset = -sectionHeaderHeightPx,
                                )
                            }
                        },
                        contentDescription = "滚动到当前播放",
                        size = 48.dp,
                        elevated = true,
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(end = 16.dp, bottom = 16.dp)
                            .then(
                                if (lcd != null) {
                                    Modifier
                                        .background(lcd.surface, RoundedCornerShape(4.dp))
                                        .border(1.dp, lcd.divider, RoundedCornerShape(4.dp))
                                } else {
                                    Modifier
                                },
                            ),
                    )
                }
            }
        }
    }

    menuFor?.let { (queueId, track) ->
        // 拖拽的无障碍替代：可拖区段（index > currentIndex）提供上移/下移菜单项
        val menuIndex = queue.items.indexOfFirst { it.queueId == queueId }
        val movable = menuIndex > queue.currentIndex
        TrackMenuSheet(
            track = track,
            isCurrent = queue.current?.queueId == queueId,
            onPlayNext = { vm.addNext(track) },
            onAddToQueue = { vm.addToQueue(track) },
            onDownload = { vm.download(track) },
            onMoveUp = if (movable && menuIndex > queue.currentIndex + 1) {
                { vm.moveByQueueId(queueId, -1) }
            } else {
                null
            },
            onMoveDown = if (movable && menuIndex < queue.items.size - 1) {
                { vm.moveByQueueId(queueId, +1) }
            } else {
                null
            },
            onRemove = { vm.removeByQueueId(queueId) },
            onDismiss = { menuFor = null },
            onSwitchSource = { sourceVm.openPicker(track) },
            downloadState = downloadStates[track.id],
            onDeleteDownload = { deleteTrackCandidate = track },
            onAddToPlaylist = { addToPlaylistTarget = track },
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

    // 「添加到歌单」picker：行 ⋮ 菜单点击已置本态 + dismiss TrackMenuSheet；
    // 行选 = vm.addToPlaylist 写路径（notice 经本屏 snackbar），sheet 行点即关惯例
    addToPlaylistTarget?.let { t ->
        AddToPlaylistSheet(
            playlists = addablePlaylists,
            onPick = { vm.addToPlaylist(t, it.playlistId) },
            onDismiss = { addToPlaylistTarget = null },
        )
    }

    // 换源面板挂载点（非 Closed 即挂——含对非正播队列曲开面板的路径）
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

/** §6.11 紧凑行高（拖拽位移模型按本值参数化——改行高无需改拖动逻辑） */
private const val QUEUE_ROW_HEIGHT_DP = 52

/** LCD row uses IpodListItem selectedBrush + inverted foreground when wheel-selected and not dragging. */
internal fun queueLcdRowSelected(wheelSelected: Boolean, dragging: Boolean): Boolean =
    wheelSelected && !dragging

/** Maps a logical [QueueState.items] index to its LazyColumn index accounting for sticky headers. */
internal fun queueItemToLazyIndex(queue: QueueState, itemIndex: Int): Int {
    if (itemIndex !in queue.items.indices) return -1
    var offset = 0
    if (queue.previousCount > 0) {
        offset += 1
        if (itemIndex < queue.previousCount) return offset + itemIndex
        offset += queue.previousCount
    }
    if (queue.current != null) {
        offset += 1
        if (itemIndex == queue.currentIndex) return offset
        offset += 1
    }
    val nextUpStart = queue.currentIndex + 1
    if (queue.nextUp.isNotEmpty()) {
        offset += 1
        if (itemIndex < nextUpStart + queue.nextUp.size) {
            return offset + (itemIndex - nextUpStart)
        }
        offset += queue.nextUp.size
    }
    val mainStart = nextUpStart + queue.nextUp.size
    if (queue.mainQueue.isNotEmpty()) {
        offset += 1
        return offset + (itemIndex - mainStart)
    }
    return -1
}

private const val AUTO_SCROLL_ZONE_DP = 56
private const val AUTO_SCROLL_MAX_PX = 18f

/** 拖动松手后 click 抑制的兜底复位窗口（误触 click 在同一抬起毫秒级触发） */
private const val CLICK_SUPPRESS_RESET_MS = 250L

// ── 拖拽状态（自实现，不引第三方依赖）──

/**
 * 长按拖动状态机：等行高简化位移模型——`offsetY / rowHeight` 即跨行数。
 * `startIndex` 记拖起时刻的 items 下标；落点下标在 `finish` 时按
 * [currentIndex+1, size-1] 夹取（§9.4 moveInBounds 合法域）。
 */
internal class QueueDragState(val rowHeightPx: Float) {
    var draggingQueueId by mutableStateOf<Long?>(null); private set
    var startIndex by mutableIntStateOf(-1); private set
    var offsetY by mutableFloatStateOf(0f); private set

    val isDragging: Boolean get() = draggingQueueId != null

    fun begin(queueId: Long, index: Int) {
        draggingQueueId = queueId
        startIndex = index
        offsetY = 0f
    }

    fun dragBy(dy: Float) {
        offsetY += dy
    }

    /** 预览落点（拖动中邻行位移的依据）；未在拖 → -1 */
    fun previewTarget(minIndex: Int, maxIndex: Int): Int =
        if (startIndex < 0 || maxIndex < minIndex) {
            -1
        } else {
            dragTargetIndex(startIndex, offsetY, rowHeightPx, minIndex, maxIndex)
        }

    /**
     * 松手结算：`from` 按 queueId 实时解析（拖动间隙自动连播/外部编辑可能
     * 让捕获下标漂移），`to` = from + 整行位移后夹取合法域。
     * 返回 (from, to) 或 null（原地/项消失/未在拖）。
     */
    fun finish(resolveIndex: (Long) -> Int, minIndex: Int, maxIndex: Int): Pair<Int, Int>? {
        val id = draggingQueueId
        val from = id?.let(resolveIndex) ?: -1
        val shift = (offsetY / rowHeightPx).roundToInt()
        reset()
        if (from < 0 || maxIndex < minIndex) return null
        val to = (from + shift).coerceIn(minIndex, maxIndex)
        return if (from != to) from to to else null
    }

    fun reset() {
        draggingQueueId = null
        startIndex = -1
        offsetY = 0f
    }
}

/**
 * 落点下标纯函数：`shift = round(offsetY/rowHeight)`，`[minIndex, maxIndex]` 夹取
 *（minIndex = currentIndex+1——previous/current 禁拖，§9.4）。
 */
internal fun dragTargetIndex(
    startIndex: Int,
    offsetYPx: Float,
    rowHeightPx: Float,
    minIndex: Int,
    maxIndex: Int,
): Int = (startIndex + (offsetYPx / rowHeightPx).roundToInt()).coerceIn(minIndex, maxIndex)

/** 邻行位移预览：from→to 之间的行整体反向让位一行高 */
internal fun neighborDisplacement(index: Int, from: Int, to: Int, rowHeightPx: Float): Float = when {
    from < 0 || to < 0 || index == from -> 0f
    to > from && index in (from + 1)..to -> -rowHeightPx
    to < from && index in to until from -> rowHeightPx
    else -> 0f
}

@Composable
private fun AutoScrollOnDrag(listState: LazyListState, dragState: QueueDragState) {
    val zonePx = with(LocalDensity.current) {
        AUTO_SCROLL_ZONE_DP.dp.toPx()
    }
    LaunchedEffect(dragState.draggingQueueId) {
        if (dragState.draggingQueueId == null) return@LaunchedEffect
        while (dragState.draggingQueueId != null) {
            val info = listState.layoutInfo
            val dragged = info.visibleItemsInfo.firstOrNull { it.key == dragState.draggingQueueId }
            if (dragged != null) {
                val fingerY = dragged.offset + dragged.size / 2f + dragState.offsetY
                val delta = when {
                    fingerY < info.viewportStartOffset + zonePx ->
                        (fingerY - (info.viewportStartOffset + zonePx))
                            .coerceIn(-AUTO_SCROLL_MAX_PX, 0f)
                    fingerY > info.viewportEndOffset - zonePx ->
                        (fingerY - (info.viewportEndOffset - zonePx))
                            .coerceIn(0f, AUTO_SCROLL_MAX_PX)
                    else -> 0f
                }
                if (delta != 0f) {
                    var consumed = 0f
                    listState.scroll { consumed = scrollBy(delta) }
                    if (consumed != 0f) {
                        dragState.dragBy(consumed)      // 仅补偿实际滚动量，边界处不再空增 offsetY
                    }
                }
            }
            delay(16)
        }
    }
}

// ── 四区段列表 ──

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun QueueList(
    queue: QueueState,
    isPlaying: Boolean,
    listState: LazyListState,
    dragState: QueueDragState,
    vm: QueueViewModel,
    wheelSelectedIndex: Int,
    onWheelSelect: (Int) -> Unit,
    onMenu: (Long, Track) -> Unit,
    onClearNextUp: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val size = queue.items.size
    val nextUpStart = queue.currentIndex + 1
    val mainStart = nextUpStart + queue.nextUpIds.size
    val dragMin = (queue.currentIndex + 1).coerceAtMost(size - 1)

    // 落点按 queueId 实时解析（拖动中自动连播可能让捕获下标漂移）；
    // lambda remember 化——经 rememberUpdatedState 读最新 queue，本体恒定
    val latestQueue by rememberUpdatedState(queue)
    val resolveIndex: (Long) -> Int = remember {
        { qid -> latestQueue.items.indexOfFirst { it.queueId == qid } }
    }

    // 列表本体保持 fillMaxSize（整屏可滚、拖拽/滑删手势区不缩）；
    // 居中只走水平 contentPadding——不加 item（会打乱 currentRowLazyIndex 绝对下标）
    BoxWithConstraints(modifier) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = centeredContentPadding(maxWidth, AdaptiveWidths.List),
        ) {
            // 区段 1：之前的播放（禁拖；可点回播/可删）
            if (queue.previousCount > 0) {
                stickyHeader(key = "header_prev") { SectionHeader("之前的播放") }
                itemsIndexed(
                    items = queue.items.subList(0, queue.previousCount),
                    key = { _, it -> it.queueId },
                ) { rel, qi ->
                    QueueRow(
                        index = rel,
                        item = qi,
                        isCurrent = false,
                        wheelSelected = wheelSelectedIndex == rel,
                        isPlaying = isPlaying,
                        draggable = false,
                        dragState = dragState,
                        dragMin = dragMin,
                        dragMax = size - 1,
                        onClick = { onWheelSelect(rel); vm.playAtQueueId(qi.queueId) },
                        onRemove = { vm.removeByQueueId(qi.queueId) },
                        onMove = vm::move,
                        resolveIndex = resolveIndex,
                        itemModifier = Modifier.animateItem(),
                        onMenu = { onMenu(qi.queueId, qi.track) },
                    )
                }
            }

            // 区段 2：当前播放（禁拖；点击 = 播放/暂停）
            queue.current?.let { cur ->
                stickyHeader(key = "header_current") { SectionHeader("正在播放") }
                item(key = cur.queueId) {
                    QueueRow(
                        index = queue.currentIndex,
                        item = cur,
                        isCurrent = true,
                        wheelSelected = wheelSelectedIndex == queue.currentIndex,
                        isPlaying = isPlaying,
                        draggable = false,
                        dragState = dragState,
                        dragMin = dragMin,
                        dragMax = size - 1,
                        onClick = { onWheelSelect(queue.currentIndex); vm.togglePlayPause() },
                        onRemove = { vm.removeByQueueId(cur.queueId) },
                        onMove = vm::move,
                        resolveIndex = resolveIndex,
                        itemModifier = Modifier.animateItem(),
                        onMenu = { onMenu(cur.queueId, cur.track) },
                    )
                }
            }

            // 区段 3：待播（可拖可删；区头带 clearNextUp）
            if (queue.nextUp.isNotEmpty()) {
                stickyHeader(key = "header_nextup") {
                    SectionHeader(
                        title = "待播",
                        trailing = {
                            if (isIpodChrome()) {
                                val lcd = LocalIpodColors.current
                                Text(
                                    text = "清空",
                                    color = lcd.selectedBottom,
                                    style = IpodTypography.caption.copy(
                                        fontSize = 11.sp,
                                        lineHeight = 13.2.sp,
                                        fontWeight = FontWeight.SemiBold,
                                    ),
                                    fontFamily = IpodLcdFontFamily,
                                    maxLines = 1,
                                    modifier = Modifier
                                        .clickable(
                                            interactionSource = remember { MutableInteractionSource() },
                                            indication = null,
                                            role = Role.Button,
                                            onClick = onClearNextUp,
                                        )
                                        .padding(horizontal = 4.dp),
                                )
                            } else {
                                PixelButton(
                                    label = "清空",
                                    onClick = onClearNextUp,
                                    size = PixelButtonSize.Small,
                                    variant = PixelButtonVariant.Ghost,
                                )
                            }
                        },
                    )
                }
                itemsIndexed(
                    items = queue.nextUp,
                    key = { _, it -> it.queueId },
                ) { rel, qi ->
                    val index = nextUpStart + rel
                    QueueRow(
                        index = index,
                        item = qi,
                        isCurrent = false,
                        wheelSelected = wheelSelectedIndex == index,
                        isPlaying = isPlaying,
                        draggable = true,
                        dragState = dragState,
                        dragMin = dragMin,
                        dragMax = size - 1,
                        onClick = { onWheelSelect(index); vm.playAtQueueId(qi.queueId) },
                        onRemove = { vm.removeByQueueId(qi.queueId) },
                        onMove = vm::move,
                        resolveIndex = resolveIndex,
                        itemModifier = Modifier.animateItem(),
                        onMenu = { onMenu(qi.queueId, qi.track) },
                    )
                }
            }

            // 区段 4：队列（可拖可删）
            if (queue.mainQueue.isNotEmpty()) {
                stickyHeader(key = "header_main") { SectionHeader("队列") }
                itemsIndexed(
                    items = queue.mainQueue,
                    key = { _, it -> it.queueId },
                ) { rel, qi ->
                    val index = mainStart + rel
                    QueueRow(
                        index = index,
                        item = qi,
                        isCurrent = false,
                        wheelSelected = wheelSelectedIndex == index,
                        isPlaying = isPlaying,
                        draggable = true,
                        dragState = dragState,
                        dragMin = dragMin,
                        dragMax = size - 1,
                        onClick = { onWheelSelect(index); vm.playAtQueueId(qi.queueId) },
                        onRemove = { vm.removeByQueueId(qi.queueId) },
                        onMove = vm::move,
                        resolveIndex = resolveIndex,
                        itemModifier = Modifier.animateItem(),
                        onMenu = { onMenu(qi.queueId, qi.track) },
                    )
                }
            }

            item(key = "footer_spacer") { Spacer(Modifier.height(8.dp)) }
        }
    }
}

private const val QUEUE_COVER_PX = 96

/**
 * 顶栏循环钮——与播放页运输行循环钮同形同文案（§6.8 `PlayerTransportRow`）：
 * `Repeat`/`RepeatOne` 图标随 mode 切换，`active` = 非 NONE；
 * contentDescription/stateDescription 复用播放页三态文案。
 */
@Composable
private fun QueueLoopButton(loopMode: LoopMode, onClick: () -> Unit) {
    val desc = when (loopMode) {
        LoopMode.NONE -> "循环：关"
        LoopMode.ALL -> "循环：全部"
        LoopMode.ONE -> "循环：单曲"
    }
    PixelIconButton(
        icon = when (loopMode) {
            LoopMode.ONE -> PixelIcons.RepeatOne
            else -> PixelIcons.Repeat
        },
        onClick = onClick,
        contentDescription = "循环模式",
        size = 40.dp,
        boxed = false,
        active = loopMode != LoopMode.NONE,
        modifier = Modifier.semantics { stateDescription = desc },
    )
}

/**
 * §6.11 sticky 节头（~24dp）：`pxBg@0.85` 半透 scrim（v5 §0#10——吸顶遮罩保留、
 * 硬色带消，滚行透显弱化；全透明会透出滚动其下的行内容）+ caption `pxTextDim`
 * + 全宽 `1dp` 下线。
 */
@Composable
private fun SectionHeader(title: String, trailing: (@Composable () -> Unit)? = null) {
    if (isIpodChrome()) {
        val lcd = LocalIpodColors.current
        Column(
            Modifier
                .fillMaxWidth()
                .height(IpodSectionHeaderHeight)
                .background(lcd.surface),
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = title,
                    color = lcd.textSecondary,
                    style = IpodTypography.caption.copy(
                        fontSize = 11.sp,
                        lineHeight = 13.2.sp,
                        fontWeight = FontWeight.SemiBold,
                    ),
                    fontFamily = IpodLcdFontFamily,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.weight(1f))
                trailing?.invoke()
            }
            HorizontalDivider(thickness = 1.dp, color = lcd.divider)
        }
        return
    }
    Column(Modifier.fillMaxWidth().background(PixelColors.pxBg.copy(alpha = 0.85f))) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(top = 8.dp, bottom = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PixelText(
                text = title,
                style = PixelTypography.caption,
                color = PixelColors.pxTextDim,
            )
            Spacer(Modifier.weight(1f))
            trailing?.invoke()
        }
        PixelDivider(thickness = 1.dp)
    }
}

/**
 * 单行：前置 20dp 指示槽（current = `Waveform`，仅 `isPlaying` 时闪烁、暂停恒暗；
 * 可拖行 = 淡 `DragDrop` 拖柄提示）+
 * 40dp `TrackCover` + 曲名 marquee + 艺人行 +
 * trailing（mono 时长 / `MoreVertical` 菜单）。
 * current 行 = 左 `3dp pxPrimary` 条 + `pxPrimary` 曲名 + `pxPrimary@8%`
 * 半透明行底；拖拽中 = `pxSurfaceHi` 底；左滑删（`SwipeToDismissBox`）——
 * 底衬按扫删激活门控：静止帧底衬不渲（非当前行透底，否则整行漏红）；
 * 当前行手势源头禁滑（`enableDismissFromEndToStart`）+ 底衬恒不渲——
 * 半透明行底会透出红底/Trash 叠在同位置 ⋮ 上（真根因）。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun QueueRow(
    index: Int,
    item: QueueItem,
    isCurrent: Boolean,
    wheelSelected: Boolean = false,
    isPlaying: Boolean,
    draggable: Boolean,
    dragState: QueueDragState,
    dragMin: Int,
    dragMax: Int,
    onClick: () -> Unit,
    onRemove: () -> Unit,
    onMove: (Int, Int) -> Unit,
    onMenu: () -> Unit,
    resolveIndex: (Long) -> Int,
    /** LazyItemScope.animateItem 等 lazy 域修饰符由调用点注入（本函数无 LazyItemScope receiver） */
    itemModifier: Modifier = Modifier,
) {
    // 当前播放行禁滑删且禁滑移、底衬空壳化（isCurrent 可随连播变化——
    // rememberUpdatedState 读最新值）；移除入口保留在 ⋯ 菜单
    val latestIsCurrent by rememberUpdatedState(isCurrent)
    val dismissState = rememberSwipeToDismissBoxState(
        positionalThreshold = { it * 0.35f },
    )
    LaunchedEffect(dismissState.currentValue) {
        if (dismissState.currentValue == SwipeToDismissBoxValue.EndToStart) {
            if (!latestIsCurrent) onRemove()
            dismissState.snapTo(SwipeToDismissBoxValue.Settled)
        }
    }
    // isCurrent 翻转愈合（兜底）：行在滑移偏移态变成当前行时（连播推进）
    // 强制回位——当前行底衬已空壳化，残偏移本不会再透出红底/Trash，此处双保险
    LaunchedEffect(isCurrent) {
        if (isCurrent) dismissState.snapTo(SwipeToDismissBoxValue.Settled)
    }

    // 被拖行因移除/外部重排离树时清理拖拽态，防 AutoScrollOnDrag 协程与邻行偏移卡死
    DisposableEffect(item.queueId, dragState) {
        onDispose {
            if (dragState.draggingQueueId == item.queueId) {
                dragState.reset()
            }
        }
    }

    // 长按触发拖动后松手：clickable 会把同一抬起当点击误跳播——
    // onDragStart 置标志，内层 onClick 消费并复位；onDragEnd/Cancel 延时自清
    //（未触发 click 时防标志残留吃掉下一次正常点击）
    var suppressClick by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    val isDraggingThis = dragState.draggingQueueId == item.queueId
    val previewTo = dragState.previewTarget(dragMin, dragMax)
    // 被拖行跟随手指；处于 from→to 区间内的邻行让位一行高
    val rowOffset = if (isDraggingThis) {
        dragState.offsetY
    } else {
        neighborDisplacement(index, dragState.startIndex, previewTo, dragState.rowHeightPx)
    }

    // 最新 index/bounds 供 pointerInput 闭包读取（reorder 后重组再下发）
    val latestIndex by rememberUpdatedState(index)
    val latestBounds by rememberUpdatedState(dragMin to dragMax)
    val latestResolve by rememberUpdatedState(resolveIndex)

    val ipod = isIpodChrome()
    val lcd = if (ipod) LocalIpodColors.current else null
    val lcdSelected = ipod && queueLcdRowSelected(wheelSelected, isDraggingThis)
    val accent = if (ipod) lcd!!.selectedBottom else PixelColors.pxPrimary
    val currentFg = if (lcdSelected) lcd!!.selectedForeground else null
    val waveOn = if (isCurrent && isPlaying) rememberBlink() else false

    SwipeToDismissBox(
        state = dismissState,
        enableDismissFromStartToEnd = false,
        // 当前行手势源头禁滑——confirmValueChange 只拦确认不拦滑移；
        // 源头禁滑 + 下方底衬空壳化双保险（半透明行底透出红底才是真根因）
        enableDismissFromEndToStart = !isCurrent,
        modifier = itemModifier
            .zIndex(if (isDraggingThis) 1f else 0f),
        backgroundContent = {
            // 滑动激活门控（v6 #1）：dismissDirection 按 offset 符号派生——
            // 拖动中与回弹动画全程非 Settled；targetValue 捕获越阈确认态。
            // 静止态两值皆 Settled → 底衬不渲，透明行底不透红底/Trash；
            // 当前行仍按 isCurrent 空壳化（enableDismissFromEndToStart=false 双保险）
            val swipeActive =
                dismissState.dismissDirection != SwipeToDismissBoxValue.Settled ||
                    dismissState.targetValue != SwipeToDismissBoxValue.Settled
            if (!isCurrent && swipeActive) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            (if (ipod) lcd!!.error else PixelColors.pxError)
                                .copy(alpha = 0.18f),
                        )
                        .padding(end = 20.dp),
                    contentAlignment = Alignment.CenterEnd,
                ) {
                    Icon(
                        chromeIcon(PixelIcons.Trash),
                        contentDescription = "移除",
                        tint = if (ipod) lcd!!.error else PixelColors.pxError,
                    )
                }
            }
        },
    ) {
        CompositionLocalProvider(
            LocalContentColor provides (currentFg ?: LocalContentColor.current),
        ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(QUEUE_ROW_HEIGHT_DP.dp)
                .graphicsLayer { this.translationY = rowOffset }
                .then(
                    when {
                        isDraggingThis -> Modifier.background(
                            if (ipod) lcd!!.surface else PixelColors.pxSurfaceHi,
                        )
                        lcdSelected -> Modifier
                            .background(lcd!!.selectedBrush)
                            .drawBehind {
                                val top = 1.dp.toPx()
                                val bot = 1.dp.toPx()
                                drawRect(
                                    lcd.selectedBorderTop,
                                    size = Size(size.width, top),
                                )
                                drawRect(
                                    lcd.selectedBorderBottom,
                                    topLeft = Offset(0f, size.height - bot),
                                    size = Size(size.width, bot),
                                )
                            }
                        isCurrent -> Modifier.background(
                            if (ipod) lcd!!.selectedBottom.copy(alpha = 0.08f) else PixelColors.pxPrimary.copy(alpha = 0.08f),
                        )
                        // v5 §0#10：非当前行透底——斑马块消，壁纸/壳层垫底透出
                        else -> Modifier
                    },
                )
                .drawBehind {
                    if (isCurrent && !ipod) {
                        drawRect(accent, size = Size(3.dp.toPx(), size.height))
                    }
                }
                .then(
                    if (draggable) {
                        Modifier.pointerInput(item.queueId) {
                            detectDragGesturesAfterLongPress(
                                onDragStart = {
                                    suppressClick = true
                                    dragState.begin(item.queueId, latestIndex)
                                },
                                onDrag = { change, amount ->
                                    change.consume()
                                    dragState.dragBy(amount.y)
                                },
                                onDragEnd = {
                                    val (min, max) = latestBounds
                                    dragState.finish(latestResolve, min, max)
                                        ?.let { (f, t) -> onMove(f, t) }
                                    scope.launch {
                                        delay(CLICK_SUPPRESS_RESET_MS)
                                        suppressClick = false
                                    }
                                },
                                onDragCancel = {
                                    dragState.reset()
                                    scope.launch {
                                        delay(CLICK_SUPPRESS_RESET_MS)
                                        suppressClick = false
                                    }
                                },
                            )
                        }
                    } else {
                        Modifier
                    },
                )
                .clickable {
                    if (suppressClick) {
                        suppressClick = false      // 拖动松手的误触点击——吞掉并复位
                    } else {
                        onClick()
                    }
                }
                // v5 §0#10：行横缘 12→16 与节头/底栏 16dp 约定共线
                .padding(horizontal = if (ipod) 8.dp else 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // 前置指示槽（current = Waveform 530ms 方波闪烁，暂停时恒暗不闪；
            // 槽位恒占 20dp 保各行对齐；可拖行渲淡色拖柄提示——纯装饰无语义
            // 节点，拖动仍走行级长按手势）。
            // v5 §0#10：槽内图标 Center→CenterStart——图标左缘贴行垫 16dp，
            // 与节头标题/底栏图标左缘共线（原居中致图标列右偏 3dp）
            Box(Modifier.width(20.dp), contentAlignment = Alignment.CenterStart) {
                if (isCurrent) {
                    Icon(
                        chromeIcon(PixelIcons.Waveform),
                        contentDescription = "正在播放",
                        tint = (currentFg ?: accent).copy(alpha = if (waveOn) 1f else 0.25f),
                        modifier = Modifier.size(14.dp),
                    )
                } else if (draggable) {
                    Icon(
                        chromeIcon(PixelIcons.DragDrop),
                        contentDescription = null,
                        tint = (if (ipod) lcd!!.textSecondary else PixelColors.pxTextDim)
                            .copy(alpha = 0.35f),
                        modifier = Modifier.size(14.dp),
                    )
                }
            }
            Spacer(Modifier.width(8.dp))
            TrackCover(
                track = item.track,
                sizePx = QUEUE_COVER_PX,
                modifier = Modifier.size(40.dp),
                contentDescription = null,   // 行内标题紧随其后，封面仅装饰
                steps = 2,
            )
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                // PixelLine 定高槽：回退字体度量膨胀只溢出空衬，双行墨迹间距恒定
                PixelLine(PixelTypography.body) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        PixelMarquee(
                            text = item.track.name,
                            style = PixelTypography.body,
                            color = when {
                                currentFg != null -> currentFg
                                isCurrent -> if (ipod) lcd!!.selectedBottom else PixelColors.pxPrimary
                                else -> if (ipod) lcd!!.text else PixelColors.pxText
                            },
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        item.failedReason?.let {
                            Icon(
                                chromeIcon(PixelIcons.SquareAlert),
                                // 裸枚举名不朗读——走 §8.8 文案映射（播放页错误带同源）
                                contentDescription = "失败：${failedReasonLabel(it)}",
                                tint = if (ipod) lcd!!.error else PixelColors.pxError,
                                modifier = Modifier
                                    .padding(start = 6.dp)
                                    .size(14.dp),
                            )
                        }
                    }
                }
                Spacer(Modifier.height(2.dp))   // v5 C-11：曲名/艺人双行 2dp 行距
                PixelLine(PixelTypography.bodySm) {
                    PixelText(
                        text = item.track.artistsText,
                        style = PixelTypography.bodySm,
                        color = currentFg ?: PixelColors.pxTextDim,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (item.track.durationMs > 0) {
                Spacer(Modifier.width(8.dp))
                PixelText(
                    text = formatDurationMs(item.track.durationMs),
                    style = PixelTypography.mono,
                    color = currentFg ?: PixelColors.pxTextDim,
                    maxLines = 1,
                )
            }
            PixelIconButton(
                icon = PixelIcons.MoreVertical,
                onClick = onMenu,
                contentDescription = "更多",
                boxed = false,
            )
        }
        }
    }
}

// ── 底部统计 ──

/** §6.11 底栏：`pxSurface@0.85` 半透底（v5 §0#10——遮罩保留、硬色带消）+
 * `2dp` 顶线；「共 n 首 · 总时长」bodySm。v5 C-3：自持 navBars 垫，bg 覆盖手势区。 */
@Composable
private fun QueueFooter(queue: QueueState) {
    if (isIpodChrome()) {
        val lcd = LocalIpodColors.current
        Column(
            Modifier
                .fillMaxWidth()
                .background(lcd.surface),
        ) {
            HorizontalDivider(thickness = 1.dp, color = lcd.divider)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    chromeIcon(PixelIcons.BulletList),
                    contentDescription = null,
                    tint = lcd.textSecondary,
                    modifier = Modifier.size(14.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = queueSummaryText(queue.items.map { it.track.durationMs }),
                    style = IpodTypography.caption,
                    color = lcd.textSecondary,
                    fontFamily = IpodLcdFontFamily,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        return
    }
    Column(
        Modifier
            .fillMaxWidth()
            .background(PixelColors.pxSurface.copy(alpha = 0.85f))
            .platformNavBottomPadding(),
    ) {
        PixelDivider(thickness = 2.dp)
        Row(
            modifier = Modifier
                .centeredMaxWidth(AdaptiveWidths.List)
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                PixelIcons.BulletList,
                contentDescription = null,
                tint = PixelColors.pxTextDim,
                modifier = Modifier.size(16.dp),
            )
            Spacer(Modifier.width(6.dp))
            PixelText(
                text = queueSummaryText(queue.items.map { it.track.durationMs }),
                style = PixelTypography.bodySm,
                color = PixelColors.pxTextDim,
                maxLines = 1,
            )
        }
    }
}

/** 底栏统计：全部条目时长已知（>0）才拼总时长，否则只「共 N 首」（防「共 1 首 · 0 秒」） */
internal fun queueSummaryText(durationsMs: List<Long>): String {
    val head = "共 ${durationsMs.size} 首"
    return if (durationsMs.isNotEmpty() && durationsMs.all { it > 0L }) {
        "$head · ${formatTotalDuration(durationsMs.sum())}"
    } else {
        head
    }
}

/** 总时长："3 小时 27 分" / "45 分钟" / "52 秒" */
internal fun formatTotalDuration(ms: Long): String {
    val totalSec = ms.coerceAtLeast(0L) / 1000
    val h = totalSec / 3600
    val m = (totalSec % 3600) / 60
    return when {
        h > 0 -> "${h} 小时 ${m} 分"
        m > 0 -> "${m} 分钟"
        else -> "${totalSec} 秒"
    }
}
