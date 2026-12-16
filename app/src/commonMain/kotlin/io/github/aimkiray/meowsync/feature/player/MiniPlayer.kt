package io.github.aimkiray.meowsync.feature.player

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.aimkiray.meowsync.core.model.Track
import io.github.aimkiray.meowsync.core.playback.PlaybackUiState
import io.github.aimkiray.meowsync.core.playback.QueueItem
import io.github.aimkiray.meowsync.core.playback.buffering
import io.github.aimkiray.meowsync.core.playback.playingIntent
import io.github.aimkiray.meowsync.ui.adaptive.AdaptiveWidths
import io.github.aimkiray.meowsync.ui.adaptive.centeredMaxWidth
import io.github.aimkiray.meowsync.ui.components.AddToPlaylistSheet
import io.github.aimkiray.meowsync.ui.components.TrackCover
import io.github.aimkiray.meowsync.ui.components.TrackMenuSheet
import io.github.aimkiray.meowsync.ui.nav.routeBase
import io.github.aimkiray.meowsync.ui.pixel.LocalPixelDecor
import io.github.aimkiray.meowsync.ui.pixel.PixelColors
import io.github.aimkiray.meowsync.ui.pixel.PixelDialog
import io.github.aimkiray.meowsync.ui.pixel.PixelIconButton
import io.github.aimkiray.meowsync.ui.pixel.PixelIcons
import io.github.aimkiray.meowsync.ui.pixel.PixelMarquee
import io.github.aimkiray.meowsync.ui.pixel.PixelProgressBar
import io.github.aimkiray.meowsync.ui.pixel.PixelText
import io.github.aimkiray.meowsync.ui.pixel.PixelTypography
import io.github.aimkiray.meowsync.ui.ipod.IpodOverflowText
import io.github.aimkiray.meowsync.ui.ipod.IpodText
import io.github.aimkiray.meowsync.ui.ipod.IpodTypography
import io.github.aimkiray.meowsync.ui.ipod.LocalIpodColors
import io.github.aimkiray.meowsync.ui.ipod.isIpodChrome
import io.github.aimkiray.meowsync.ui.pixel.rememberReadyDecorPainter
import io.github.aimkiray.meowsync.ui.pixel.rememberSpinDegrees
import coil3.compose.AsyncImagePainter
import coil3.compose.LocalPlatformContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.koin.compose.viewmodel.koinViewModel

/**
 * §13.2 MiniPlayer：封面缩略/标题艺人/播放暂停/下一首/细进度条。
 * 点击 `onExpand` → `player` 路由；长按弹 [TrackMenuSheet]（可选增强，规格允许）。
 *
 * 签名逐字照跨单元契约（§17.5）：U5 `MiniPlayerSlot` 调本函数，
 * MainActivity 组合两者。显隐按 §13.2 内置判定——隐藏路由（全屏播放链路
 * 自身 + 鉴权链路）不渲染，`queueState.current == null` 不渲染。
 *
 * §6.9 像素换皮（Finamp `now_playing_bar.dart` 对应）：
 * - 顶部 `3dp` 分段进度线（`PixelProgressBar`，quantized 整段跳变）——
 *   外壳（`pxSurface` 底 + 顶边上光 + 硬上投影）归 W1 `MiniPlayerSlot`，本件只出内容；
 * - 48dp `TrackCover`（steps=2 切角 + 1dp 描边；胶囊态 steps=0 退化矩形——
 *   v4 §0#13，阶梯切角与圆胶囊轮廓冲突）+ marquee 曲名 + caption 艺人；
 * - play/next = ghost `PixelIconButton`（透明按压变 `pxPrimary`）。
 */

/**
 * §13.2 隐藏路由集。`internal`：AppScaffold 复用本集判定 bottomBar 是否空壳
 *（命中即底槽 Column 透底、不画 pxSurface 白条，见 AppScaffold.bottomBar）。
 */
internal val MINI_PLAYER_HIDDEN_ROUTES = setOf("player", "queue", "lyrics", "onboarding", "login")

@Composable
fun MiniPlayer(
    currentRoute: String?,
    onExpand: () -> Unit,
) {
    // §13.2 隐藏路由集；routeBase() 统一剥 query/path（与 AppScaffold 显隐判定同口径）
    if (routeBase(currentRoute) in MINI_PLAYER_HIDDEN_ROUTES) return

    val vm: PlayerViewModel = koinViewModel()
    val queue by vm.queueState.collectAsStateWithLifecycle()
    val item = queue.current ?: return          // §13.2 无当前曲不渲染
    MiniPlayerBody(item = item, onExpand = onExpand, vm = vm)
}

/**
 * §17.5 备选接线形态：`MiniPlayerSlot` 已判出 `current` 时可直接传 item
 *（等价于上者——内部同样走 PlayerViewModel 单例流）。
 */
@Composable
fun MiniPlayer(
    item: QueueItem,
    onExpand: () -> Unit,
) = MiniPlayerBody(item = item, onExpand = onExpand, vm = koinViewModel())

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MiniPlayerBody(
    item: QueueItem,
    onExpand: () -> Unit,
    vm: PlayerViewModel,
) {
    // 拆分低频控制态与高频 positionMs/bufferedMs 流：500ms 心跳仅在进度条绘制期和 seek 结算协程读，不整栏重组 MiniPlayerBody
    val playbackState = vm.playback.collectAsStateWithLifecycle()
    val playbackControls by remember(vm) {
        vm.playback.map { it.copy(positionMs = 0L, bufferedMs = 0L) }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = vm.playback.value.copy(positionMs = 0L, bufferedMs = 0L))
    val context = LocalPlatformContext.current

    // MiniPlayer 无 snackbar 宿主——notice 用 Toast 兜底（队列满等边缘提示）
    LaunchedEffect(vm) {
        vm.notice.collect { msg ->
            showShortToast(context, msg)
        }
    }

    // unlock-manual §6.4 换源面板：MiniPlayer 自持 SourcePickerViewModel
    //（per-host 实例）；notice 同走 Toast 管线
    val sourceVm: SourcePickerViewModel = koinViewModel()
    val sourcePickerState by sourceVm.pickerState.collectAsStateWithLifecycle()
    LaunchedEffect(sourceVm) {
        sourceVm.notice.collect { msg ->
            showShortToast(context, msg)
        }
    }
    // 路由隐藏或队列置空卸载 MiniPlayerBody 时收起 Activity 作用域的换源面板，防回页幽灵重弹
    DisposableEffect(sourceVm) {
        onDispose { sourceVm.dismiss() }
    }

    var menuTrack by remember { mutableStateOf<Track?>(null) }
    // download-refresh §5.4：sheet「删除已下载」双闸查表 + 确认候选
    val downloadStates by vm.downloadStates.collectAsStateWithLifecycle()
    var deleteTrackCandidate by remember { mutableStateOf<Track?>(null) }
    // 候选规格 B §E 一致性扩展：长按菜单「添加到歌单」picker 候选 + 目标曲暂存
    val addablePlaylists by vm.addablePlaylists.collectAsStateWithLifecycle()
    var addToPlaylistTarget by remember { mutableStateOf<Track?>(null) }

    // ── 细进度线 seek：pending 状态机复刻 SeekBar（queueId 键控，同曲异条目
    //    亦不串 seek——R4-02：A 条目 pending/在飞手势不得压过新条目闸后 0；
    //    含 pendingFrom 发起侧水位——方向感知归还与 SeekBar 共用 pendingSeekSettled）──
    // trackId 仅曲目语义处用（isCurrent 判定）；seek/手势键控一律 item.queueId
    val trackId = item.track.id
    val durationMs = playbackControls.durationMs
    var dragValue by remember(item.queueId) { mutableFloatStateOf(Float.NaN) }
    // 松手/点按的目标位暂存：进度线先钉在这里，等轮询追平或超时再交还实时值
    var pendingSeekMs by remember(item.queueId) { mutableStateOf<Long?>(null) }
    // seek 发起侧水位（置 pending 当时的 positionMs）：方向感知归还的参照侧
    var pendingSeekFromMs by remember(item.queueId) { mutableStateOf<Long?>(null) }
    // pointerInput 内取用最新值，避免 durationMs 抖动重启手势协程
    val currentDurationMs by rememberUpdatedState(durationMs)
    val currentOnSeek by rememberUpdatedState<(Long, Long) -> Unit> { pos, qid ->
        vm.seekTo(pos, qid)
    }

    // R2 横滑切歌：手势挂外层 Box（主体容器）——纯手势无位移反馈，
    // totalX 为判定用净位移累计，画面全程静止
    val swipeThresholdPx = with(LocalDensity.current) { SWIPE_SKIP_THRESHOLD.toPx() }
    val currentOnSkipNext by rememberUpdatedState(vm::next)
    val currentOnSkipPrevious by rememberUpdatedState(vm::previous)

    // 轮询追平 pending 目标即提前归还实时进度（snapshotFlow 避免在组合期订阅 500ms positionMs）
    LaunchedEffect(item.queueId, pendingSeekMs) {
        val pending = pendingSeekMs ?: return@LaunchedEffect
        snapshotFlow { progressOwnerPosition(playbackState.value, item.queueId) }
            .collect { pos ->
                if (pendingSeekSettled(pos, pending, pendingSeekFromMs ?: pos)) {
                    pendingSeekMs = null
                    pendingSeekFromMs = null
                }
            }
    }
    // 超时兜底：seek 未生效/轮询停滞时归还，防进度线钉死在目标位
    LaunchedEffect(pendingSeekMs) {
        if (pendingSeekMs == null) return@LaunchedEffect
        delay(PENDING_SEEK_TIMEOUT_MS)
        pendingSeekMs = null
        pendingSeekFromMs = null
    }

    if (isIpodChrome()) {
        val lcd = LocalIpodColors.current
        val bufferingSpinner = playbackControls.buffering && playbackControls.playingIntent
        CompositionLocalProvider(LocalContentColor provides lcd.selectedForeground) {
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .background(lcd.selectedBrush)
                .combinedClickable(
                    onClick = onExpand,
                    onLongClick = { menuTrack = item.track },
                )
                .padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                IpodOverflowText(
                    text = item.track.name,
                    color = lcd.selectedForeground,
                    style = IpodTypography.body,
                    modifier = Modifier.fillMaxWidth(),
                    marqueeEnabled = true,
                )
                IpodText(
                    text = item.track.artistsText,
                    color = lcd.selectedForeground,
                    style = IpodTypography.caption,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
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
        }
        }
    } else {
    // 仅非 iPod 路径才订阅 Pixel 装饰包 painter，避免 iPod 模式白做无用订阅
    val decor = LocalPixelDecor.current
    val capsuleActive = rememberReadyDecorPainter(decor.miniPlayerBgPath) != null
    val pendant = rememberReadyDecorPainter(decor.miniPendantPath)
    // §6.9：顶部 3dp 分段进度线 + 64dp 内容行；底/上光/投影归 MiniPlayerSlot。
    // v5 §0#1：进度线移出 Column 流改与内容 Box 兄弟叠加——槽总高 63→56→64
    //（行高加高 8dp，帽半径 24→28、封面 40→48 同步重锚——链见文件底常量），
    // 内容中心=胶囊中心=32dp（修流内 ~7dp 进度条下推内容 3.5dp）；进度条
    // 原位顶锚（骑胶囊上缘语义不变）。外层 Box：透明手势带叠最顶 z
    //（hit-order 先天抢占行区），通栏 16dp 顶对齐 = 覆盖进度线 + 行顶
    // ~13dp——带体透明，视觉零改动；挂件条为最末子节点（纯视觉 Image 无
    // pointer 消费，seek 命中不被抢）
    Box(
        Modifier
            .fillMaxWidth()
            // R2 横滑切歌：手势挂主体容器（外层 Box），左滑→next /
            // 右滑→previous，走 vm.next()/previous() = QueueManager 既有入口。
            // 冲突口径：子节点 Main pass 先见事件——seek 带内位移被带体
            // 消费后本检测 slop 永不越过（带内仍是 seek）；行内 tap/长按、
            // play/next 钮不越水平 slop 照常走 clickable；竖向滑动不触发
            //（detectHorizontalDragGestures 只认水平 slop）
            .pointerInput(item.queueId) {
                var totalX = 0f
                detectHorizontalDragGestures(
                    onDragStart = { totalX = 0f },
                    onDragEnd = {
                        // 单手势一次判定：净位移过阈才跳曲——无位移反馈，
                        // 视觉完全静止（用户要求：滑切不动画面）
                        when (miniSwipeAction(totalX, swipeThresholdPx)) {
                            MiniSwipeAction.NEXT -> currentOnSkipNext()
                            MiniSwipeAction.PREVIOUS -> currentOnSkipPrevious()
                            null -> Unit
                        }
                        totalX = 0f
                    },
                    onDragCancel = { totalX = 0f },
                ) { change, dragAmount ->
                    change.consume()
                    totalX += dragAmount
                }
            },
    ) {
        // themepack-visual-v3 §0#8/§4+§1 评审增补：胶囊态（胶囊 painter
        // Success）进度线 top 4dp 对齐胶囊 bg 顶缘（槽内缩 vertical 4dp——
        // 线段骑在胶囊上缘=QQ 语义）+ 左右内缩恒 MINI_PROGRESS_INSET =
        // 8 槽边距 + 帽半径 + 6 平顶余量（行高 64 → 帽半径 28 → 内缩 42，
        // 帽径随行高同步），落在胶囊平顶区内不探出正圆帽；v6 §5#5 删
        // pendantEnd 计算改两端对称——挂件 Image 为外层 Box 最末子、
        // 图层层序在上，线段滑入挂件画布下自然收边——画布左半透明不再算宽；
        // 非胶囊态原通栏（透明手势带仍通栏覆盖，seek 几何不变）。
        // v5 §0#1：叠加态原位顶锚不占流高——下层内容 Box 顶区 ~8dp 内无绘制
        // 内容，线段视觉与点按（combinedClickable 行区）语义照旧
        PixelProgressBar(
            progress = {
                val p = playbackState.value
                val effPos = if (!dragValue.isNaN()) {
                    (dragValue * p.durationMs).toLong()
                } else {
                    pendingSeekMs ?: progressOwnerPosition(p, item.queueId)
                }
                progressFraction(effPos, p.durationMs)
            },
            height = 3.dp,
            modifier = if (capsuleActive) {
                Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp)
                    .padding(start = MINI_PROGRESS_INSET, end = MINI_PROGRESS_INSET)
            } else {
                Modifier.fillMaxWidth()
            },
        )
        // 点击区整条通栏（gutter 仍可点开展开播放页）；内容行限宽 720 居中。
        // v5 §0#1：align(Center) 叠层定中心=胶囊中心 32dp（行高 64/2）。
        Box(
            modifier = Modifier
                .align(Alignment.Center)
                .fillMaxWidth()
                .height(MINI_ROW_HEIGHT)
                .combinedClickable(
                    onClick = onExpand,
                    onLongClick = { menuTrack = item.track },
                ),
            contentAlignment = Alignment.Center,
        ) {
            Row(
                modifier = Modifier
                    .centeredMaxWidth(AdaptiveWidths.List)
                    // v9 §0#1（v5 §0#1/v6 §5#7 沿革）：start 按 capsuleActive
                    // 门控——胶囊态封面正圆 R24 与左帽同心：帽心 = 槽内缩 8 +
                    // 帽半径 28 = (36,32)，环缝逐角等距的唯一几何解即两圆同心
                    //（缝恒 R_cap−R_cover = 4dp）→ 封面左缘 =
                    // miniCoverLeftInset(8+28−24) = 12dp；行高 56→64 后帽半径/
                    // 封面半径同步跟涨（24→28/20→24）保缝，左缘仍巧合收敛非胶囊
                    // 基准 12dp（全站行缘）但语义两源——槽侧胶囊几何（8/4
                    // 内缩、50% clip，MiniPlayerSlot Spacer 链持有）变更只
                    // 调公式支实参。溯源：旧值 20dp 为 v4 方形封面弦约束
                    // x_min = 32−√(24²−20²) ≈ 18.73 取整（防左角探出左帽），
                    // v8 正圆化后判据由弦约束切换为同心。`start` 方向感知——
                    // RTL 下自动与右帽同心（双向同愈）。宽屏随
                    // centeredMaxWidth 内列偏移自然失效（v4 起既有 caveat）
                    .padding(
                        start = if (capsuleActive) {
                            miniCoverLeftInset(
                                capInset = MINI_CAP_INSET,
                                capRadius = MINI_CAP_RADIUS,
                                coverRadius = MINI_COVER_SIZE / 2,
                            )
                        } else {
                            12.dp
                        },
                        end = 12.dp,
                    ),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TrackCover(
                    track = item.track,
                    sizePx = MINI_COVER_PX,
                    modifier = Modifier.size(MINI_COVER_SIZE),
                    contentDescription = null,   // 行内标题/艺人紧随其后，封面仅装饰
                    // v4 §0#13 + v8：胶囊态 steps=0 保底（shape 覆盖失效时仍
                    // 非阶梯矩形）；非胶囊态保持 2 阶切角
                    steps = if (capsuleActive) 0 else 2,
                    // v8 §3.1/§3.3：胶囊态正圆封面——与胶囊左右端帽同族
                    // （端帽 R28 正半圆、封面 R24 正圆）；非胶囊 null →
                    // steps=2 像素切角路径
                    shape = miniCoverShape(capsuleActive),
                    // themepack-decor-v2 §5.7：mini_cover=迷你条默认封面语义，
                    // 不外溢列表/播放器封面位
                    placeholderPath = decor.miniCoverPath,
                )
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    PixelMarquee(
                        text = item.track.name,
                        style = PixelTypography.body,
                    )
                    // v5 C-11：双行文本 2dp 呼吸行距
                    Spacer(Modifier.height(2.dp))
                    PixelText(
                        text = item.track.artistsText,
                        style = PixelTypography.caption,
                        color = PixelColors.pxTextDim,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                // P1/P3：图标口径 = 播放意图（pWR——缓冲期 isPlaying 假阴性
                // 消窗）；菊花仅在「缓冲中且有播放意图」才挂——
                // pWR=false+BUFFERING 按意图显钮不挂菊花（仍可点=pause）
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
        }

        // 手势带（透明）：durationMs<=0 整条不渲染，否则通栏 16dp 顶对齐，
        // 覆盖 3dp 进度线 + 行顶 ~13dp——行是 combinedClickable 展开区，
        // 损失顶部一条点击高可接受；带区挂在行内容之后 = z 序压行，
        // hit-order 先见事件，seek 天然抢占行 tap/长按（pendant 挂件
        // 在带区之后挂载，才是外层 Box 最末子 = z 序最顶）
        if (durationMs > 0) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .then(
                        if (capsuleActive) {
                            Modifier.padding(horizontal = MINI_PROGRESS_INSET)
                        } else {
                            Modifier
                        },
                    )
                    .height(SEEK_BAND_HEIGHT)
                    .semantics {
                        contentDescription = "拖动调整播放进度"
                        val p = playbackState.value
                        val posNow = progressOwnerPosition(p, item.queueId)
                        val effPos = if (!dragValue.isNaN()) {
                            (dragValue * durationMs).toLong()
                        } else {
                            pendingSeekMs ?: posNow
                        }
                        progressBarRangeInfo = ProgressBarRangeInfo(
                            progressFraction(effPos, durationMs),
                            0f..1f,
                        )
                        setProgress("seek") { v ->
                            miniSeekTargetMs(v, durationMs)?.let { target ->
                                pendingSeekMs = target
                                pendingSeekFromMs = progressOwnerPosition(playbackState.value, item.queueId)
                                // R5-02：item 闭包即键帧条目——旧组合的语义动作
                                // 携旧 queueId，QM 锁内校验拒动新条目
                                vm.seekTo(target, item.queueId)
                                true
                            } ?: false
                        }
                    }
                    // 点按：Initial pass 自算 fraction，命中才消费 up → 带区
                    // seek 抢占行内 tap/展开；不消费 down/move，
                    // waitForUpOrCancellation 的 Final-pass 消费检查让任意拖动
                    // 提前取消本检测（不误 seek）
                    .pointerInput(item.queueId) {
                        awaitEachGesture {
                            val down = awaitFirstDown(
                                requireUnconsumed = false,
                                pass = PointerEventPass.Initial,
                            )
                            val up = waitForUpOrCancellation(PointerEventPass.Initial)
                            // 长按放行：按住超阈值说明走行内长按/按住路径——
                            // 不 seek 不 consume，combinedClickable 拿到未消费
                            // up 正常收尾（防菜单弹出 + 误 seek）
                            val heldTooLong = up != null &&
                                up.uptimeMillis - down.uptimeMillis >
                                viewConfiguration.longPressTimeoutMillis
                            if (up != null && !heldTooLong && size.width > 0) {
                                miniSeekTargetMs(
                                    up.position.x / size.width,
                                    currentDurationMs,
                                )?.let { target ->
                                    up.consume()
                                    // 无拖动阶段：pending 即即时反馈
                                    pendingSeekMs = target
                                    // 发起侧水位
                                    pendingSeekFromMs = progressOwnerPosition(playbackState.value, item.queueId)
                                    currentOnSeek(target, item.queueId)
                                }
                            }
                        }
                    }
                    // 横拖：起拖阈值后进拖动态，拖动中 dragValue 驱动进度线
                    // 即时反馈，松手 target = pending + seek
                    .pointerInput(item.queueId) {
                        detectHorizontalDragGestures(
                            onDragStart = { offset ->
                                if (size.width > 0) {
                                    dragValue = (offset.x / size.width).coerceIn(0f, 1f)
                                    pendingSeekMs = null   // 覆盖残留 pending
                                    pendingSeekFromMs = null
                                }
                            },
                            onDragEnd = {
                                // 活读 state：pointerInput lambda 跨重组存活，
                                // 组合期 dragging 快照会陈
                                val endValue = dragValue
                                if (!endValue.isNaN()) {
                                    miniSeekTargetMs(endValue, currentDurationMs)
                                        ?.let { target ->
                                            // 钉住目标位，待轮询追平
                                            pendingSeekMs = target
                                            pendingSeekFromMs = progressOwnerPosition(playbackState.value, item.queueId)
                                            currentOnSeek(target, item.queueId)
                                        }
                                }
                                dragValue = Float.NaN
                            },
                            onDragCancel = { dragValue = Float.NaN },
                        ) { change, _ ->
                            change.consume()
                            if (!dragValue.isNaN() && size.width > 0) {
                                dragValue = (change.position.x / size.width)
                                    .coerceIn(0f, 1f)
                            }
                        }
                    },
            )
        }

        // v3 §0#8/§2+§1 评审增补：挂件迁入内容 Box 最末子节点——TopEnd 顶点齐
        // 内容顶（胶囊 bg 顶缘在槽内缩 4dp 之下，条体骑跨胶囊上缘并向上微探
        // =QQ 挂件语义）；end 14dp 让开右帽心；260×40 源按 Fit 收到 20dp 高
        //（宽随纵横比 ~130dp）。随 MiniPlayer 早退自动消亡；无胶囊有挂件时
        // 挂像素条上沿（评审裁决：挂件属迷你条 chrome，可接受）
        if (pendant != null) {
            Image(
                painter = pendant,
                contentDescription = null,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(end = 14.dp)
                    .height(20.dp),
                contentScale = ContentScale.Fit,
            )
        }
    }
    }

    menuTrack?.let { track ->
        TrackMenuSheet(
            track = track,
            isCurrent = track.id == trackId,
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

    // 「添加到歌单」picker：菜单点击已置本态 + dismiss TrackMenuSheet；
    // 行选 = vm.addToPlaylist 写路径（notice 走本件 Toast 管线），sheet 行点即关惯例
    addToPlaylistTarget?.let { t ->
        AddToPlaylistSheet(
            playlists = addablePlaylists,
            onPick = { vm.addToPlaylist(t, it.playlistId) },
            onDismiss = { addToPlaylistTarget = null },
            onCreateAndAdd = { name -> vm.createPlaylistAndAdd(name, t) },
        )
    }

    // 换源面板挂载点（player 屏同款——非 Closed 即挂，busy 关窗闸在 sheet 内）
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

private const val MINI_COVER_PX = 96

/** 细进度线手势带高：透明覆盖 3dp 进度线 + 下行顶 ~13dp */
private val SEEK_BAND_HEIGHT = 16.dp

// ── 槽几何常量链（行高加高后重锚；MiniPlayerSlot 侧 8/4 内缩、50% clip 不变——
//    槽实测高 = MINI_ROW_HEIGHT 由内容撑出，胶囊/帽径/封面同心几何随之推导）──

/** 内容行高 = 槽实测总高（56→64 加高；进度线/挂件叠层不占流高）。
 * AppScaffold 空队列画布垫（navbg-empty-band）复用本值——垫高须恒 =
 * 槽实测高，改行高时垫高自动跟随、带图画布比例不破 */
internal val MINI_ROW_HEIGHT = 64.dp

/** 胶囊左右内缩——镜像 MiniPlayerSlot Spacer 链 `padding(horizontal = 8)` */
internal val MINI_CAP_INSET = 8.dp

/** 胶囊端帽正圆半径 = (行高 − vertical 4×2) / 2 = 28dp */
internal val MINI_CAP_RADIUS = 28.dp

/** 封面边长：胶囊态正圆 R24 与端帽同心（环缝恒 4dp）；像素态 steps=2 切角 */
internal val MINI_COVER_SIZE = 48.dp

/**
 * 胶囊态进度线两端内缩 = 槽边距 8 + 帽半径 28 + 6dp 平顶余量 = 42dp——
 * 线段两端不探出正圆帽（帽径随行高同步：旧 38 = 8+24+6）
 */
internal val MINI_PROGRESS_INSET = 42.dp

// ── R2 横滑切歌 ──

/** 跳曲净水平位移阈值：未达阈松手不跳曲（无位移反馈——纯手势判定） */
private val SWIPE_SKIP_THRESHOLD = 48.dp

/**
 * pending 兜底超时：seek 未生效/轮询停滞时 1.5s 归还实时进度（同 SeekBar；
 * 追平容差窗 750ms 收在共享 `pendingSeekSettled` 内——PlayerScreen.kt）
 */
private const val PENDING_SEEK_TIMEOUT_MS = 1500L

/** 手势带 fraction → seek 目标 ms：fraction 夹取 [0,1]；duration 非正 → null（不 seek） */
internal fun miniSeekTargetMs(fraction: Float, durationMs: Long): Long? =
    if (durationMs <= 0L) {
        null
    } else {
        (fraction.coerceIn(0f, 1f) * durationMs).toLong()
    }

/**
 * v8 §3.3：胶囊 MiniPlayer 封面形状门控——[capsuleActive]（胶囊底图
 * painter Success，与 MiniPlayerSlot 同源同帧）→ `CircleShape` 正圆；
 * 非胶囊 → null（`CoverImage` 走 steps 像素推导）。返回值直通
 * `CoverImage`/`TrackCover` 的 `shape` 覆盖参数。
 */
internal fun miniCoverShape(capsuleActive: Boolean): Shape? =
    if (capsuleActive) CircleShape else null

/**
 * v9 §0#1：胶囊左帽同心封面左缘 = 帽心 x − 封面半径 = 槽内缩 [capInset] +
 * 帽半径 [capRadius] − 封面半径 [coverRadius]。同心时环缝全局恒
 * [capRadius]−[coverRadius]；槽常量 (8,28,24) → 12dp，缝 4dp——与非胶囊
 * 行缘基准 12dp 数值巧合相等（行高 56→64 重锚后仍收敛），调用点保两支分语义。
 */
internal fun miniCoverLeftInset(capInset: Dp, capRadius: Dp, coverRadius: Dp): Dp =
    capInset + capRadius - coverRadius

/** R2 横滑切歌判定结果：净水平位移过阈后的跳曲方向。 */
internal enum class MiniSwipeAction { NEXT, PREVIOUS }

/**
 * R2 横滑切歌映射（纯函数可测）：手势净水平位移 [totalDragPx]（左滑为负）
 * 达阈 [thresholdPx] 才跳曲——左滑 ≤−阈 → [MiniSwipeAction.NEXT]、
 * 右滑 ≥+阈 → [MiniSwipeAction.PREVIOUS]（标准方向）；阈内/阈值非正 →
 * null（不跳曲）。位移取物理方向，RTL 下口径不变。
 */
internal fun miniSwipeAction(totalDragPx: Float, thresholdPx: Float): MiniSwipeAction? {
    if (thresholdPx <= 0f) return null
    return when {
        totalDragPx <= -thresholdPx -> MiniSwipeAction.NEXT
        totalDragPx >= thresholdPx -> MiniSwipeAction.PREVIOUS
        else -> null
    }
}
