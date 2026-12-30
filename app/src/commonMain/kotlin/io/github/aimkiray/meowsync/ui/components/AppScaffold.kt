package io.github.aimkiray.meowsync.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.currentStateAsState
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import io.github.aimkiray.meowsync.core.network.ServerReachability
import io.github.aimkiray.meowsync.core.network.SessionManager
import io.github.aimkiray.meowsync.core.playback.PlaybackController
import io.github.aimkiray.meowsync.core.playback.PlaybackUiState
import io.github.aimkiray.meowsync.core.playback.playingIntent
import io.github.aimkiray.meowsync.feature.home.HomeNavRail
import io.github.aimkiray.meowsync.feature.home.HomeTab
import io.github.aimkiray.meowsync.feature.home.HomeTabBar
import io.github.aimkiray.meowsync.feature.player.MINI_PLAYER_HIDDEN_ROUTES
import io.github.aimkiray.meowsync.feature.player.MINI_ROW_HEIGHT
import io.github.aimkiray.meowsync.ui.adaptive.LocalWindowWidthClass
import io.github.aimkiray.meowsync.ui.adaptive.WindowWidthClass
import io.github.aimkiray.meowsync.ui.adaptive.currentWindowWidthClass
import io.github.aimkiray.meowsync.ui.nav.MeowSyncNavHost
import io.github.aimkiray.meowsync.ui.nav.PendingNavigation
import io.github.aimkiray.meowsync.ui.nav.Routes
import io.github.aimkiray.meowsync.ui.nav.routeBase
import io.github.aimkiray.meowsync.ui.nav.shouldDeliverPending
import io.github.aimkiray.meowsync.ui.ipod.IpodClickWheel
import io.github.aimkiray.meowsync.ui.ipod.IpodDeviceFrame
import io.github.aimkiray.meowsync.ui.ipod.IpodHomePageHolder
import io.github.aimkiray.meowsync.ui.ipod.IpodMenuController
import io.github.aimkiray.meowsync.ui.ipod.LocalDeviceColor
import io.github.aimkiray.meowsync.ui.ipod.LocalIpodColors
import io.github.aimkiray.meowsync.ui.ipod.LocalIpodHomePageHolder
import io.github.aimkiray.meowsync.ui.ipod.LocalIpodMenuController
import io.github.aimkiray.meowsync.ui.ipod.LocalIpodPlaying
import io.github.aimkiray.meowsync.ui.ipod.LocalUiChrome
import io.github.aimkiray.meowsync.ui.ipod.ipodFrameEnabled
import io.github.aimkiray.meowsync.ui.ipod.isIpodChrome
import io.github.aimkiray.meowsync.ui.ipod.uiChromeForRoute
import io.github.aimkiray.meowsync.ui.ipod.ipodShellLayout
import coil3.compose.AsyncImagePainter
import io.github.aimkiray.meowsync.ui.pixel.LocalPixelDecor
import io.github.aimkiray.meowsync.ui.pixel.PixelBadge
import io.github.aimkiray.meowsync.ui.pixel.PixelColors
import io.github.aimkiray.meowsync.ui.pixel.PixelSnackbarHost
import io.github.aimkiray.meowsync.ui.pixel.PixelText
import io.github.aimkiray.meowsync.ui.pixel.PixelTypography
import io.github.aimkiray.meowsync.ui.pixel.navBgContentInsetPx
import io.github.aimkiray.meowsync.ui.pixel.paintDecorFitHeightTile
import io.github.aimkiray.meowsync.ui.pixel.pixelDecorBackdrop
import io.github.aimkiray.meowsync.ui.pixel.pixelScanline
import io.github.aimkiray.meowsync.ui.pixel.platformNavBottomPadding
import io.github.aimkiray.meowsync.ui.pixel.rememberDecorPainter
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.launch
import kotlin.time.TimeSource

/**
 * §13.2/§6.17 壳层：`Scaffold.bottomBar` = `MiniPlayerSlot` +（仅 home 路由）
 * `HomeTabBar`；`NavHost` 吃 content padding。
 * Expanded + home：左侧 `HomeNavRail` 替代底部 `HomeTabBar`，MiniPlayer 仍在
 * 底部通栏；`LocalWindowWidthClass` 在此注入。
 *
 * 像素换皮：`pxBg` 底 + CRT 扫描线垫底（仅底衬层——内容含小字画在线层
 * 之上不糊，§5.15）；snackbar 宿主换 `PixelSnackbarHost`。
 * themepack-visual-v5 C-1 常驻 edge-to-edge（D-9 反转）：Scaffold
 * `contentWindowInsets` 永久置零，inset 所有权下放各条栏自持（顶栏
 * statusBarsPadding / 底栏与各屏底条 platformNavBottomPadding——iOS 侧
 * navigationBars 底边经 PixelInsets 截顶收口），底衬层不参与
 * inset 语义——按路由门控 inset 会在转场首帧翻转两端页面上下跳变，常驻 0
 * 无任何翻转点。
 *
 * 全局接线：
 * - `SessionManager.state` → LOGGED_OUT：`navigate(login) { popUpTo(0) }`
 *   + snackbar「登录已过期」（§6.8 收口点——U7 SessionGate 之外的本层接线。
 *   原 `events` 一次性 SharedFlow 在无 collector 窗口——冷启探针期 /
 *   icicle 恢复帧——丢事件后永久卡未认证 home（S2-1），故完全切到 state
 *   派生：state 是真源，订阅即评估存量值，丢失的过期事件由存量 LOGGED_OUT
 *   补回）；
 * - `ServerReachability.reachable` → 服务器不可达时 content 顶部 `pxWarn`
 *   细条（本 app「离线」= 服务器不可达，非系统 VALIDATED——VALIDATED 抖动 /
 *   VPN / captive-portal 下 LAN 服务器照常可达，见 ServerReachability KDoc）；
 * - `PlaybackController.playback.error` → 全局 snackbar 消费 + `clearError`（§8.8 出口）。
 */
@Composable
fun AppScaffold(
    startDestination: Any,
    sessionManager: SessionManager,
    playbackController: PlaybackController,
    serverReachability: ServerReachability,
) {
    val navController = rememberNavController()
    val snackbarHostState = remember { SnackbarHostState() }
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route
    var homeTabName by rememberSaveable { mutableStateOf(HomeTab.LIBRARY.name) }
    val homeTab = HomeTab.entries.firstOrNull { it.name == homeTabName } ?: HomeTab.LIBRARY
    // StateFlow 初值 true 乐观防首帧闪横幅；首个探测失败会即时纠正
    val reachable by serverReachability.reachable.collectAsStateWithLifecycle()
    // §13.2 底槽分带：nav_bg 合带图（迷你区+TabBar 一体设计）按列高
    // 等比铺——空队列时 MiniPlayer 早退槽高塌 0，整带图被压到
    // TabBar+垫高，带内按钮顶出设计带面；据此垫住迷你区画布
    val hasCurrent by remember(playbackController) {
        playbackController.queueState.map { it.current != null }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = playbackController.queueState.value.current != null)
    val widthClass = currentWindowWidthClass()
    // sheet（player/login/onboarding 等隐藏路由屏）在场信号 → bottomBar/NavRail
    // 隐藏口径，见 LocalSheetChromeSuppressed（v5 C-4 集合语义——非空即抑制）
    val sheetChromeSuppressed = remember { mutableStateOf(emptySet<Any>()) }

    // §6.8 会话失效全局跳转（SessionGate 接线点在 NavHost 层）——state 派生：
    // 订阅即判存量态；StateFlow 自身 conflate+去重（等价 distinctUntilChanged——
    // 该算子对 StateFlow 已废弃、operator fusion 下无效）防重复导航。
    // SETUP_REQUIRED 不劫持——保持原 events 口径（setup
    // 落地由启动决策 decideStartDestination 负责，本层只收口 LOGGED_OUT）。
    // base!=null：navController 图未就位帧（currentDestination 尚 null）
    // 不导航——此时 navigate 会撞「graph 未设置」崩溃。
    LaunchedEffect(navController) {
        var prev: SessionManager.SessionState? = null
        sessionManager.state.collect { state ->
            val base = routeBase(navController.currentDestination?.route)
            if (state == SessionManager.SessionState.LOGGED_OUT &&
                base != null && base !in setOf("login", "onboarding")
            ) {
                navController.navigate(Routes.Login()) {
                    popUpTo(0) { inclusive = true }
                    launchSingleTop = true
                }
                // snackbar 仅 LOGGED_OUT 转换沿弹；订阅时存量 LOGGED_OUT
                // 视作沿（丢事件的补偿提示）。当前路由非 login/onboarding
                // 已由外层条件保证——兼修「已在 login 页仍弹过期提示」。
                // consumeVoluntaryLogoutEdge：主动登出（settings→logout）
                // 不发 SessionExpired，但其 LOGGED_OUT 沿与被踢不可区分——
                // 沿标记命中时仍 navigate（等效路径）仅跳过过期文案
                if (prev != SessionManager.SessionState.LOGGED_OUT &&
                    !sessionManager.consumeVoluntaryLogoutEdge()
                ) {
                    launch { snackbarHostState.showSnackbar("登录已过期，请重新登录") }
                }
            }
            prev = state
        }
    }

    // §8.8 播放错误统一出口（S1 修复）：「取值 + 立即清」压进同一无挂起块，
    // 再经无界 Channel 串行喂 snackbar——展示窗口（Short=4s）内后到的错误由
    // StateFlow 下一次发射再次摘取入队，不再被展示尾部的盲清连带抹掉。
    // 旧式 `showSnackbar(it); clearError()` 在挂起期间让后到错误 conflate 进
    // 状态，醒后无参 clearError 盲清当前值 → §8.8 连续失败停播终态通知被吞。
    LaunchedEffect(playbackController) {
        val errors = Channel<String>(Channel.UNLIMITED)
        // B-1/B-3 采集侧最小去重槽（每 collector 一枚）：combine 心跳可能在
        // clearError 写回前重发射同一条 error、PAUSE_NETWORK 退避重试亦连发
        // 同文案——同文案且距上条入队 <1s 时清源照做、跳过入队，防串行
        // snackbar 堆叠陈旧文案
        val dedup = PlaybackErrorDedup()
        coroutineScope {
            launch {
                // 仅监听 error 字段变更，避免 500ms 位置心跳持续唤醒本协程（含后台期）
                playbackController.playback
                    .map { it.error }
                    .distinctUntilChanged()
                    .collect { error ->
                        if (error != null) {
                            drainPlaybackError(
                                state = playbackController.playback.value,
                                clearError = playbackController::clearError,
                                channel = errors,
                                dedup = dedup,
                            )
                        }
                    }
            }
            launch {
                // 串行展示：一条播完再取下一条；采集点不阻塞在 showSnackbar 上
                for (error in errors) snackbarHostState.showSnackbar(error)
            }
        }
    }

    // 跨屏提示总线（pop 后置提示——屏级 snackbar 随销毁丢消息）
    LaunchedEffect(snackbarHostState) {
        AppNotices.events.collect { snackbarHostState.showSnackbar(it) }
    }

    // D-10 通知热路径：App 存活时点通知 → MainActivity.onNewIntent →
    // PendingNavigation → 此处 navigate；singleTop 防同路由连击叠栈。
    // onSubscription drain 恢复挂起槽：icicle+navigate_to 同帧时
    // MainActivity 先 holdForRestore，此处订阅激活即放出——恢复栈就位后
    // 叠栈顶（改写 startDestination 会被恢复栈遮蔽，故走 navigate）。
    // drain 前过 session 门槛（S2-2）：未认证会话 consumeHeld 取出后
    // 不 navigate 即吞（取出即清）——不把 PI 目标叠上未认证栈。
    // emit 热路径同门槛（与 drain 同义、双路一处口径）：LOGGED_OUT 用户
    // 处 login 页时点通知不再裸 navigate 叠栈。
    LaunchedEffect(navController) {
        PendingNavigation.events
            .onSubscription {
                PendingNavigation.consumeHeld()?.let { held ->
                    val curRoute = routeBase(navController.currentDestination?.route)
                    if (longMenuHomeAllowed(curRoute, sessionManager.state.value, startDestination)) {
                        emit(held)
                    }
                }
            }
            .collect { route ->
                val curRoute = routeBase(navController.currentDestination?.route)
                if (longMenuHomeAllowed(curRoute, sessionManager.state.value, startDestination)) {
                    navController.navigate(route) { launchSingleTop = true }
                }
            }
    }

    CompositionLocalProvider(
        LocalWindowWidthClass provides widthClass,
        LocalSheetChromeSuppressed provides sheetChromeSuppressed,
    ) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val routeBaseNow = routeBase(currentRoute)
            val density = LocalDensity.current
            val layoutDir = LocalLayoutDirection.current
            val bars = WindowInsets.systemBars.union(WindowInsets.displayCutout)
            val usableW = maxWidth - with(density) {
                (bars.getLeft(this, layoutDir) + bars.getRight(this, layoutDir)).toDp()
            }
            val usableH = maxHeight - with(density) {
                (bars.getTop(this) + bars.getBottom(this)).toDp()
            }
            val shell = ipodShellLayout(usableW.coerceAtLeast(0.dp), usableH.coerceAtLeast(0.dp))
            val compact = shell.compact
            val persistedChrome = LocalUiChrome.current
            val framed = ipodFrameEnabled(persistedChrome)
            val deviceColor = LocalDeviceColor.current
            val showWheel = framed && !compact
            val wheelScope = rememberCoroutineScope()
            val navLatest = rememberUpdatedState(navController)
            val playbackLatest = rememberUpdatedState(playbackController)
            val menuController = remember { IpodMenuController() }
            val homePageHolder = rememberSaveable(saver = IpodHomePageHolder.Saver) {
                IpodHomePageHolder()
            }
            val menuLatest = rememberUpdatedState(menuController)
            val homeHolderLatest = rememberUpdatedState(homePageHolder)
            CompositionLocalProvider(
                LocalUiChrome provides uiChromeForRoute(persistedChrome, routeBaseNow),
                LocalIpodMenuController provides menuController,
                LocalIpodHomePageHolder provides homePageHolder,
            ) {
                ProvideIpodPlaying(enabled = framed, playback = playbackController.playback) {
                IpodDeviceFrame(
                    enabled = framed,
                    showWheel = showWheel,
                    deviceColor = deviceColor,
                    lcdHeight = shell.lcdHeight,
                    scale = shell.scale,
                    wheel = {
                        IpodWheelPlayingSlot(
                            deviceColor = deviceColor,
                            diameter = shell.wheelDiameter,
                            selectDiameter = shell.selectDiameter,
                            onMenuClick = {
                                if (menuLatest.value.localBack()) return@IpodWheelPlayingSlot
                                val nav = navLatest.value
                                val cur = routeBase(
                                    nav.currentBackStackEntry?.destination?.route,
                                )
                                val prev = routeBase(
                                    nav.previousBackStackEntry?.destination?.route,
                                )
                                if (ipodMenuCanPopBack(cur, prev)) {
                                    nav.popBackStack()
                                }
                            },
                            onMenuLongClick = {
                                if (menuLatest.value.hasOverlayOwner) {
                                    menuLatest.value.localBack()
                                    return@IpodWheelPlayingSlot
                                }
                                val nav = navLatest.value
                                val route = routeBase(nav.currentBackStackEntry?.destination?.route)
                                if (!longMenuHomeAllowed(route, sessionManager.state.value, startDestination)) {
                                    return@IpodWheelPlayingSlot
                                }
                                homeHolderLatest.value.resetToMain()
                                if (route == "home") {
                                    return@IpodWheelPlayingSlot
                                }
                                if (!nav.popBackStack(Routes.Home, inclusive = false)) {
                                    nav.navigate(Routes.Home) {
                                        popUpTo(0) { inclusive = true }
                                        launchSingleTop = true
                                    }
                                }
                            },
                            onSelectClick = {
                                menuLatest.value.activate()
                            },
                            onSelectLongClick = {
                                menuLatest.value.longActivate()
                            },
                            onRotate = { rotation ->
                                // Keep the tick raw through the frame owner pipeline. Velocity
                                // expansion belongs to row-selection owners only; Cover Flow and
                                // scrub ownership consume one tick as exactly one step.
                                menuLatest.value.step(rotation)
                            },
                            onPlayPauseClick = {
                                wheelScope.launch { playbackLatest.value.togglePlayPause() }
                            },
                            onPreviousClick = {
                                wheelScope.launch { playbackLatest.value.previous() }
                            },
                            onNextClick = {
                                wheelScope.launch { playbackLatest.value.next() }
                            },
                        )
                    },
                ) {
        Box(Modifier.fillMaxSize()) {
            // CRT 底衬：只垫 Scaffold 之下——透明 containerColor 透出
            // pxBg+扫描线；不叠任何文本/控件层（§5.15 仅底衬/大色块区）。
            // themepack-visual-v3 §0#2/§4：main_bg painter 上提到本层持有——
            // Success（主题壁纸=完成稿）时 pixelDecorBackdrop 内叠 pxBg@0.16
            // 薄纱染层（原 0.45 黑罩压脏壁纸），CRT 扫描线同帧让位不画；
            // 加载中/失败/无壁纸照旧 opaque pxBg+扫描线（backdrop 内部
            // Success 门控——非 Success 不画图不染层，透出垫底 pxBg）。
            // 空壳/摘组语义同 nav_bg painter：?.let 分支随 mainBgPath 整体
            // 进出组合，摘组取消订阅、回组靠 coil 内存缓存瞬时回图
            val mainBgPath = LocalPixelDecor.current.mainBgPath
            val mainBgPainter = mainBgPath?.let { rememberDecorPainter(it) }
            val mainBgActive = mainBgPainter?.state?.collectAsState()?.value is
                AsyncImagePainter.State.Success
            Spacer(
                Modifier
                    .matchParentSize()
                    .background(
                        if (framed) LocalIpodColors.current.background else PixelColors.pxBg,
                    )
                    .then(
                        if (!framed && mainBgPainter != null) {
                            Modifier.pixelDecorBackdrop(mainBgPainter)
                        } else {
                            Modifier
                        },
                    )
                    .then(
                        if (!framed && !mainBgActive) Modifier.pixelScanline() else Modifier,
                    ),
            )
            // 差量 chrome（TabBar/NavRail）显隐按 v5 C-5 拆分语义应用：
            // 挂载（want→true）仍闸栈顶 RESUMED——路由在 pop/push 开始帧即
            // 翻转，而转场尚在跑，此时挂载会骤变 bottomBar 高度、把 MiniPlayer
            // 顶起与转场同刻重叠（实测 pop 首段 MiniPlayer 单帧 -71px 弹起）。
            // 栈顶 entry 转场期间 lifecycle 封顶 STARTED、落定
            //（markTransitionComplete）后升 RESUMED——currentStateAsState
            // 观察该翻转。卸载（want→false）当帧生效——chrome 150ms shrink
            // 与导航滑入并行跑完不再等 RESUMED（v5 §0#13：子页底槽被迟退的
            // TabBar 遮底）。
            val navIdle = backStackEntry
                ?.lifecycle?.currentStateAsState()?.value == Lifecycle.State.RESUMED
            val wantDeltaChrome = if (framed) {
                false to false
            } else {
                showsHomeTabBar(routeBaseNow, widthClass) to
                    showsHomeNavRail(routeBaseNow, widthClass)
            }
            var appliedDeltaChrome by remember { mutableStateOf(wantDeltaChrome) }
            LaunchedEffect(wantDeltaChrome, navIdle) {
                // 防御复检：navIdle 为组合期快照，协程内再读 currentState——
                // 免疫未来库内 effect 发射序变更（快照→执行间状态可再翻转）；
                // 已挂载 chrome 在 STARTED（弹窗/分屏/切后台）下保持挂载，
                // 仅对「从无到有」的新挂载加 RESUMED 闸（卸载当帧立即生效）。
                val resumed = navIdle &&
                    backStackEntry?.lifecycle?.currentState == Lifecycle.State.RESUMED
                appliedDeltaChrome = nextDeltaChrome(
                    applied = appliedDeltaChrome,
                    want = wantDeltaChrome,
                    resumed = resumed,
                )
            }
            val sheetActive = sheetChromeSuppressed.value.isNotEmpty()
            Scaffold(
                containerColor = Color.Transparent,
                // v5 C-1 常驻 edge-to-edge（D-9 反转）：壳层 inset 永久置零、
                // 所有权下放各条栏自持——顶栏 PixelTopBar 自持 statusBars、
                // 底槽/各屏底条自持 navigationBars（见 C-2/C-3）；按路由门控
                // inset 会在转场首帧翻转两端页面上下跳变，常驻 0 无翻转点
                contentWindowInsets = WindowInsets(0, 0, 0, 0),
                // 非 sheet 路由下 bottomBar 已占导航栏手势区，snackbarHost 为兄弟节点不受
                // consumeWindowInsets 影响，仅在 sheetActive（bottomBar 零高）时自持底垫避免双垫
                snackbarHost = { PixelSnackbarHost(snackbarHostState, bottomNavPadding = sheetActive) },
                bottomBar = {
                    // v6 #2（B-1）底槽分带重构：外层 Column 恒透明——nav_bg 收敛到
                    // 仅 TabBar 挂载时存在的带容器（铺满 TabBar+手势区），不再铺
                    // 「MiniPlayer+TabBar」整列；MiniPlayer 区恒透 → 胶囊/pendant
                    // 直接压 main_bg（QQ 浮丸语义），非 TabBar 路由全屏零 nav_bg
                    // 像素。空壳语义由结构自然达成：隐藏路由/空队列下 MiniPlayer
                    // 早退、透明 Spacer 垫仍透底，无 pxSurface 白带。
                    // 差量 chrome（TabBar/NavRail）显隐走 AnimatedVisibility 布局过渡
                    // （DELTA_CHROME_*）——挂载在栈顶 RESUMED 后应用、卸载当帧生效
                    // （v5 C-5 拆分，navIdle 闸见上）：chrome 动效与导航转场解耦，
                    // 不再互相顶出残差位移。
                    // sheet 存活窗口（含退场动画）内维持隐藏路由口径：整槽零高度
                    // 无 chrome 占位（外层 AnimatedVisibility 不挂内容即无垫），
                    // NavHost 容器高度恒定，退场层全身下滑不被框架居中残差位移
                    // themepack-decor-v2 §5.4 + v6 #2：nav_bg 订阅门控取
                    // wantDeltaChrome.first（路由意愿，非闸后挂载态）——home 转场
                    // 起步即暖缓存：want 在 RESUMED 前已 true，applied 挂载帧
                    // 大概率已 Success；子页路由不订阅不解码。Success 门控链
                    // 不动——(path, painter) 对经 collectAsState 订阅重组；
                    // Loading/Error → null → 带容器回落 pxSurface（§8 逐格）。
                    //（?.let 分支随 navBgPath+want 整体进出组合，remember 调用序
                    // 稳定；摘组时 painter 取消订阅，回组时靠 coil 内存缓存瞬时回图）
                    val navBg = LocalPixelDecor.current.navBgPath
                        ?.takeIf { wantDeltaChrome.first }
                        ?.let { path ->
                            rememberDecorPainter(path)
                                .takeIf {
                                    it.state.collectAsState().value is
                                        AsyncImagePainter.State.Success
                                }
                                ?.let { path to it }
                        }
                    // 外层列恒透明（v6 #2）：原 bg when 链（空壳/nav_bg/pxSurface）
                    // 与 navpad 条件块全删——底图/底色归内层各带自持
                    Column(Modifier.fillMaxWidth()) {
                        AnimatedVisibility(
                            visible = !sheetActive && !(framed && showWheel),
                            enter = fadeIn(tween(CHROME_RETURN_MS)) +
                                expandVertically(tween(CHROME_RETURN_MS), expandFrom = Alignment.Bottom),
                            exit = ExitTransition.None,
                        ) {
                            Column(
                                Modifier
                                    .fillMaxWidth()
                                    // navbg-tile：nav_bg 平铺带整列重画——内容框高等比缩放至
                                    // 列高、沿 X 逐 tile 平铺（v7 九点拉伸口径退役，渲染口径
                                    // 不分流）；冠顶=MiniPlayer 槽顶、粉底灌底至
                                    // 手势垫，胶囊浮于带内（QQ 原生合带语义）。绘制门=
                                    // appliedDeltaChrome.first：nav_bg 可见 ⟺ TabBar 已挂载；
                                    // 非 home/Expanded/未解码成功/sheet 帧恒透明零 nav_bg
                                    //（v6 语义不回归）
                                    .then(
                                        if (navBg != null && appliedDeltaChrome.first) {
                                            Modifier.paintDecorFitHeightTile(
                                                navBg.second,
                                                // fix-round1 F-1：引导环内缩量按 npTc 在场性
                                                // 折叠——spec 在场 ⟺ aapt 成品（位图已无环）
                                                // → 0；spec 缺席的 raw .9.png 原件（环仍在
                                                // 四缘）→ 1px；非 .9.png → 0。npTc 在场性
                                                // 即「环已剥」元数据，非渲染分流
                                                contentInsetPx = navBgContentInsetPx(
                                                    isNinePatch = navBg.first.endsWith(".9.png"),
                                                    specPresent = LocalPixelDecor.current
                                                        .navBgNinePatch != null,
                                                ),
                                            )
                                        } else {
                                            Modifier
                                        },
                                    ),
                            ) {
                                val navBgPainted = navBg != null && appliedDeltaChrome.first
                                MiniPlayerSlot(
                                    currentRoute = currentRoute,
                                    onExpand = {
                                        navController.navigate(Routes.Player) { launchSingleTop = true }
                                    },
                                    navBgPainted = navBgPainted,
                                )
                                // 空队列画布垫（navbg-empty-band）：带图解码成功且
                                // current 缺席 → MiniPlayer 早退槽高塌 0，整列
                                // 塌到 TabBar+垫、253px 合带图被压扁——设计里的
                                // 蕾丝带区同缩薄，tab 按钮顶出带面。垫住
                                // MINI_ROW_HEIGHT 迷你区画布让带图保住设计比例；
                                // nav_bg 缺席/像素态不垫（壳层口径零回归），
                                // current 回填当帧胶囊无缝顶替（总高恒定）。
                                // 判据镜像 MiniPlayer 渲染条件（current==null）——
                                // 彼处新增渲染态时本垫须同步。
                                if (miniCanvasPadVisible(
                                        navBgReady = navBg != null,
                                        tabBarMounted = appliedDeltaChrome.first,
                                        hasCurrent = hasCurrent,
                                    )
                                ) {
                                    Spacer(
                                        Modifier
                                            .fillMaxWidth()
                                            .height(MINI_ROW_HEIGHT),
                                    )
                                }
                                // TabBar 挂载/卸载跟随 appliedDeltaChrome——栈顶
                                // RESUMED 后才翻转，enter/exit 与转场解耦（外层
                                // AnimatedVisibility 只管 sheet 抑制；本层挂载即
                                // visible=true，不重复播入场动画）
                                AnimatedVisibility(
                                    visible = appliedDeltaChrome.first,
                                    enter = fadeIn(tween(DELTA_CHROME_MS)) +
                                        expandVertically(
                                            tween(DELTA_CHROME_MS),
                                            expandFrom = Alignment.Bottom,
                                        ),
                                    exit = fadeOut(tween(DELTA_CHROME_EXIT_MS)) +
                                        shrinkVertically(
                                            tween(DELTA_CHROME_EXIT_MS),
                                            shrinkTowards = Alignment.Bottom,
                                        ),
                                ) {
                                    // 带容器底色兜底收窄（v7）：仅 navBg 缺席时 pxSurface；
                                    // 在场时透明透出列底平铺带（父级 drawBehind 先绘、
                                    // 天然垫底）。platformNavBottomPadding 原位保留——垫区
                                    // 在列内、被列图覆盖，非挂载期整容器不存在 → 子页零 nav_bg；
                                    // iOS 底边截顶（PixelInsets 收口），TabBar 不悬于手势条上
                                    Column(
                                        Modifier
                                            .fillMaxWidth()
                                            .then(
                                                if (navBg == null) {
                                                    Modifier.background(PixelColors.pxSurface)
                                                } else {
                                                    Modifier
                                                },
                                            )
                                            .platformNavBottomPadding(),
                                    ) {
                                        HomeTabBar(
                                            selected = homeTab,
                                            onSelect = { homeTabName = it.name },
                                        )
                                    }
                                }
                                // 非 TabBar 路由手势垫（v6 #2，替代旧外层列
                                // navPadding）：恒透明——MiniPlayerSlot 底缘抬过
                                // 手势条；像素主题子页垫区透 pxBg+扫描线
                                //（有意变更，与空壳透底同语言，记回归面）。
                                // iOS 底边截顶（PixelInsets 收口）——丸底不再悬空
                                if (!appliedDeltaChrome.first) {
                                    Spacer(Modifier.platformNavBottomPadding())
                                }
                            }
                        }
                    }
                },
            ) { padding ->
                val sheetActive = sheetChromeSuppressed.value.isNotEmpty()
                Row(
                    Modifier
                        .fillMaxSize()
                        .padding(padding)
                        // v5 §0#11-C：标记 padding 已消费的 inset 份额——下游
                        // imePadding/navigationBarsPadding 只补真实差值
                        //（否则 ime 顶起时与底槽 padding 双扣出空洞）
                        .consumeWindowInsets(padding),
                ) {
                    // 同差量 chrome 口径：Expanded 下 rail 挂载会把内容列整体右移
                    // ~88dp——appliedDeltaChrome 在栈顶 RESUMED 后翻转，横向
                    // expand/shrink+fade 与转场解耦；落定闸与 sheet 抑制闸并入
                    // 同一可见性，任一关闭即退场
                    AnimatedVisibility(
                        visible = appliedDeltaChrome.second && !sheetActive,
                        enter = fadeIn(tween(DELTA_CHROME_MS)) +
                            expandHorizontally(
                                tween(DELTA_CHROME_MS),
                                expandFrom = Alignment.Start,
                            ),
                        exit = fadeOut(tween(DELTA_CHROME_EXIT_MS)) +
                            shrinkHorizontally(
                                tween(DELTA_CHROME_EXIT_MS),
                                shrinkTowards = Alignment.Start,
                            ),
                    ) {
                        HomeNavRail(
                            selected = homeTab,
                            onSelect = { homeTabName = it.name },
                        )
                    }
                    // v5 C-1 修订：Box 叠层回流内 Column——banner 自占顶条版面
                    // （叠层盖各屏快捷卡/列表首行/搜索栏顶缘不可接受，须零重叠）；
                    // v6 #3：statusBarsPadding 移入 OfflineBanner 内部
                    // background 之后——pxWarn 染色连通状态栏区，消三层夹心。
                    // 连通性翻转时 banner 挂载/撤出即整页一体下移/回弹（瞬时态）
                    Column(
                        Modifier
                            .weight(1f)
                            .fillMaxHeight(),
                    ) {
                        // 离线细条（审计 Q-⑤）：reachable==false（服务器不可达）
                        // 时流内占顶条显示，恢复即撤、不占布局；
                        // v6 #3：sheet 在场（player/queue/lyrics/onboarding/login，
                        // 与 MINI_PLAYER_HIDDEN_ROUTES 同集）不挂载——全屏页
                        // 壁纸铺满 y=0，无琥珀条/亮壁纸断层
                        if (!reachable && !sheetActive) {
                            OfflineBanner(Modifier.fillMaxWidth())
                        }
                        MeowSyncNavHost(
                            navController = navController,
                            startDestination = startDestination,
                            homeTab = homeTab,
                            onSelectHomeTab = { homeTabName = it.name },
                            // banner 已占状态栏区（垫在染色内）→ 条件消费
                            // statusBars：各屏顶栏 statusBarsPadding/
                            // windowInsetsPadding 量到 0，顶栏内容直接落
                            // banner 下缘——无双垫、零重叠；否则不消费（常驻
                            // 0-inset 下顶栏照常自持状态区垫）。v6 #3：consume
                            // 与挂载同闸 `!sheetActive`——引用同一个 sheetActive
                            // val（本 lambda 顶部声明），同帧一致不各自重算
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f)
                                .then(
                                    if (!reachable && !sheetActive) {
                                        Modifier.consumeWindowInsets(WindowInsets.statusBars)
                                    } else {
                                        Modifier
                                    },
                                ),
                        )
                    }
                }
            }
        }
                }
                }
            }
        }
    }
}

@Composable
private fun ProvideIpodPlaying(
    enabled: Boolean,
    playback: StateFlow<PlaybackUiState>,
    content: @Composable () -> Unit,
) {
    // Keep a single CompositionLocalProvider call site so toggling Pixel<->iPod or
    // framed<->unframed never tears down IpodDeviceFrame / NavHost subtree state.
    val playing = if (enabled) {
        remember(playback) {
            playback.map { it.playingIntent }.distinctUntilChanged()
        }.collectAsStateWithLifecycle(initialValue = playback.value.playingIntent).value
    } else {
        false
    }
    CompositionLocalProvider(LocalIpodPlaying provides playing, content = content)
}

/**
 * S1 播放错误泵：把「读取 [state].error + 调用 [clearError]」压进同一
 * **无挂起**块，再非阻塞投递到 [channel] 交展示端串行消费。
 *
 * 原子性口径：[clearError] 是 `PlaybackController` 唯一清源出口且无参数
 * （盲清当前值）；本函数在读与清之间不交还调度器——错误发布（主线程约定）
 * 无法插入其间，展示窗口内后到的错误不会被本次清除。后到错误由 StateFlow
 * 下一次发射再次摘取；`Channel.UNLIMITED` 保证采集点永不阻塞在 snackbar
 * 展示上，连续多条错误全部入队、按序展示。
 *
 * [dedup] 非 null 时做采集侧最小去重（评审 B-1/B-3）：与上一条**已入队**
 * 文案相同且距其入队时刻 < [dedupWindowMs] → 清源照做、跳过入队。覆盖两
 * 个重复源——combine 心跳在 clearError 写回前重发射同一条 error、
 * PAUSE_NETWORK 退避重试连发同文案（「网络中断，稍后自动重试」×N）——
 * 避免串行 snackbar 堆叠陈旧文案。去重只压展示侧入队：读清原子块不变、
 * 全程无挂起点。
 *
 * @param dedupWindowMs 去重窗（默认 1s），测试可注入
 * @return 本次摘取的文案（含去重跳过的——清源事实仍成立）；无错误 → null
 * （不触碰 [clearError]）。
 */
internal fun drainPlaybackError(
    state: PlaybackUiState,
    clearError: () -> Unit,
    channel: SendChannel<String>,
    dedup: PlaybackErrorDedup? = null,
    dedupWindowMs: Long = PLAYBACK_ERROR_DEDUP_WINDOW_MS,
): String? {
    val error = state.error ?: return null
    clearError()
    if (dedup != null && !dedup.shouldEnqueue(error, dedupWindowMs)) return error
    channel.trySend(error)
    return error
}

/**
 * [drainPlaybackError] 默认去重窗：同文案距上条入队不足 1s → 跳过入队。
 */
private const val PLAYBACK_ERROR_DEDUP_WINDOW_MS = 1_000L

/**
 * 播放错误泵采集端去重簿记——每 collector 持一枚，记录上一条**已入队**
 * 文案与入队时刻（毫秒）。非线程安全——调用约定同采集协程（单点调用）。
 *
 * @param nowMs 时钟注入——默认 `TimeSource.Monotonic` 单调钟（只关心跨调用
 *   差值；注入面与 `TransientRetryTracker` 的 `nowMs` 同型，测试喂假时钟
 *   断言超窗路径）。
 */
internal class PlaybackErrorDedup(
    private val nowMs: () -> Long = defaultDedupClock(),
) {
    private var lastText: String? = null
    private var lastAtMs: Long = Long.MIN_VALUE

    /**
     * 与上一条已入队文案相同且距其入队 < [windowMs] → false（跳过入队）；
     * 否则更新簿记（文案+入队时刻）并放行。
     */
    fun shouldEnqueue(text: String, windowMs: Long): Boolean {
        val now = nowMs()
        if (text == lastText && now - lastAtMs < windowMs) return false
        lastText = text
        lastAtMs = now
        return true
    }

    private companion object {
        // 单调钟：锚定构造时刻取 elapsedNow——簿记只用差值（1s 窗）
        fun defaultDedupClock(): () -> Long {
            val mark = TimeSource.Monotonic.markNow()
            val clock: () -> Long = { mark.elapsedNow().inWholeMilliseconds }
            return clock
        }
    }
}

/**
 * 全屏 sheet（player/login/onboarding 等隐藏路由屏）仍组合在场（含 pop 退场动画
 * 窗口——AnimatedContent 让离场内容组合至转场结束才销毁）→ AppScaffold 底部
 * chrome/NavRail 维持隐藏口径：NavHost 容器高不骤缩，退场层不被转场机制的居中
 * 残差位移、马赛克底衬不重采样闪变；转场结束后 chrome 以
 * expandVertically/expandHorizontally+fadeIn 优雅回归。
 * v5 C-4 集合语义：各屏 DisposableEffect 挂载私有 token 入集、dispose 时摘出
 * ——嵌套 sheet（player 上再压 queue/lyrics，且 queue/lyrics 退场时 player 已
 * 重组回来）多持有者共存各持一枚，退场旧层迟到清理只摘自己 token，不误伤在场
 * 持有者（v4 单持有者 Any? 会被新写入覆盖丢旧 holder）；集合回落空集当帧
 * chrome 回归。
 */
/**
 * Isolates [PlaybackUiState.playingIntent] so the 500ms position heartbeat
 * recomposes only the wheel, not AppScaffold / NavHost.
 */
@Composable
private fun IpodWheelPlayingSlot(
    deviceColor: String,
    diameter: Dp,
    selectDiameter: Dp,
    onMenuClick: () -> Unit,
    onMenuLongClick: () -> Unit,
    onSelectClick: () -> Unit,
    onSelectLongClick: () -> Unit,
    onPlayPauseClick: () -> Unit,
    onPreviousClick: () -> Unit,
    onNextClick: () -> Unit,
    onRotate: (io.github.aimkiray.meowsync.ui.ipod.IpodWheelRotation) -> Unit = {},
) {
    // 复用外层 ProvideIpodPlaying 提供的单份 playingIntent，避免二次订阅 playback 流
    val playing = LocalIpodPlaying.current
    IpodClickWheel(
        deviceColor = deviceColor,
        playing = playing,
        diameter = diameter,
        selectDiameter = selectDiameter,
        onMenuClick = onMenuClick,
        onMenuLongClick = onMenuLongClick,
        onSelectClick = onSelectClick,
        onSelectLongClick = onSelectLongClick,
        onPlayPauseClick = onPlayPauseClick,
        onPreviousClick = onPreviousClick,
        onNextClick = onNextClick,
        onRotate = onRotate,
    )
}

private val AUTH_ROUTE_BASES = setOf("login", "onboarding")

/** Long-MENU may return Home only when the current route and the normal auth gate allow Home. */
internal fun longMenuHomeAllowed(
    route: String?,
    state: SessionManager.SessionState,
    startDestination: Any,
): Boolean =
    route !in AUTH_ROUTE_BASES &&
        shouldDeliverPending(state, startDestination, currentRoute = route)

/**
 * ClickWheel MENU pops the NavHost back stack unless popping from an app screen
 * would expose an auth screen (`login`/`onboarding`). Navigating between auth
 * screens (`Login <-> Onboarding`) still allows MENU back navigation.
 */
internal fun ipodMenuCanPopBack(
    currentRoute: String?,
    previousRoute: String?,
): Boolean {
    if (previousRoute == null) return false
    return previousRoute !in AUTH_ROUTE_BASES || currentRoute in AUTH_ROUTE_BASES
}

internal val LocalSheetChromeSuppressed =
    compositionLocalOf<MutableState<Set<Any>>?> { null }

/**
 * sheet 屏在自身组合根部调用一次即可：token 入集即抑制、dispose 摘出；
 * null local（预览/测试）自动 no-op。
 */
@Composable
internal fun SuppressSheetChrome() {
    val chromeSuppressed = LocalSheetChromeSuppressed.current
    val token = remember { Any() }
    DisposableEffect(chromeSuppressed, token) {
        chromeSuppressed?.let { it.value = it.value + token }
        onDispose { chromeSuppressed?.let { it.value = it.value - token } }
    }
}

/**
 * sheet 退场层 dispose 后 chrome 回归过渡时长（expand + fadeIn）。
 * 已知取舍：回归窗口内发起的导航转场会看到渐变收缩的容器（残差从 0 起坡
 * 而非 snap −176）——接受为轻微过渡不完美，优于恢复骤缩。
 */
private const val CHROME_RETURN_MS = 180

/**
 * 路由翻转驱动的差量 chrome（TabBar 挂载·卸载 / NavRail 挂载·卸载）过渡时长：
 * enter 与 CHROME_RETURN_MS 同档；exit 略快——离场 chrome 占位的收缩先收口，
 * 转入屏入场位移尽早稳定。
 */
private const val DELTA_CHROME_MS = 180
private const val DELTA_CHROME_EXIT_MS = 150

/**
 * Transitions delta chrome (`tabBar to navRail`) without collapsing already-mounted chrome
 * when lifecycle momentarily drops to `STARTED` (e.g., dialog, split-screen, or pause).
 * Unmounts (`!want`) apply immediately; new mounts from unmounted (`!mounted && want`)
 * wait for `RESUMED`, while `TabBar <-> NavRail` swaps across split-screen resizes remain live.
 */
internal fun nextDeltaChrome(
    applied: Pair<Boolean, Boolean>,
    want: Pair<Boolean, Boolean>,
    resumed: Boolean,
): Pair<Boolean, Boolean> {
    val mounted = applied.first || applied.second
    return (want.first && (mounted || resumed)) to
        (want.second && (mounted || resumed))
}

/** home 路由且非 Expanded → 底部 HomeTabBar。 */
internal fun showsHomeTabBar(route: String?, widthClass: WindowWidthClass): Boolean =
    route == "home" && widthClass != WindowWidthClass.Expanded

/** home 路由且 Expanded → 左侧 HomeNavRail。 */
internal fun showsHomeNavRail(route: String?, widthClass: WindowWidthClass): Boolean =
    route == "home" && widthClass == WindowWidthClass.Expanded

/**
 * navbg-empty-band 空队列画布垫门控：`nav_bg` 合带图（QQ「迷你条+底栏」
 * 一体设计，如 750×253@xhdpi）经 `paintDecorFitHeightTile` 按列高 `s=dstH/ch`
 * 等比铺——列高即画布高度契约。空队列时 MiniPlayer 早退槽高塌 0、整列塌到
 * TabBar+垫高（~1/3 设计高），带内蕾丝条区同比缩薄、tab 按钮顶出带面。
 * 门控 = 绘制门（navBgReady && tabBarMounted）&& !hasCurrent——垫区挂载
 * ⟹ 带图在画，永不出现「垫了高而没画图」帧；隐藏路由/非 home 下
 * tabBarMounted 恒 false，像素态/nav_bg 缺席 navBgReady 恒 false，双重锁死。
 */
internal fun miniCanvasPadVisible(
    navBgReady: Boolean,
    tabBarMounted: Boolean,
    hasCurrent: Boolean,
): Boolean = navBgReady && tabBarMounted && !hasCurrent

/**
 * 底槽空壳判定：chromeSuppressed（sheet 在场抑制）恒透底；否则槽内既无 TabBar、
 * MiniPlayer 又早退（隐藏路由或无当前曲）→ 透底。
 * `tabBarMounted` 取槽内 TabBar 闸后实际挂载态（appliedDeltaChrome.first），而非
 * 路由意愿 [showsHomeTabBar]——pop→home + 空队列时路由在转场首帧即翻转、TabBar
 * 待栈顶 RESUMED 才挂载，按即时路由判会提前 ~400ms 给空槽裸画 pxSurface；取闸后
 * 口径则底衬与 chrome 挂载同闸、随挂载态同帧翻转（NavRail 不占底槽，无需入参）。
 * 落定态（`tabBarMounted == showsHomeTabBar(route, widthClass)`）下 Compact/Medium
 * 与原式 `route != "home" && (hidden || current == null)` 逐值等价；
 * Expanded home（无 TabBar）空队列时同样透底（裁决稿 §B1）。
 * v6 起不再被 bottomBar 消费（B-1 底槽分带重构后透底语义由结构自然达成：
 * 外层列恒透明、非 TabBar 路由垫透明 Spacer）——语义留存备查，
 * AppScaffoldLogicTest 仍直接断言本函数。
 */
internal fun isBottomBarEmpty(
    route: String?,
    widthClass: WindowWidthClass,
    hasCurrent: Boolean,
    chromeSuppressed: Boolean = false,
    tabBarMounted: Boolean,
): Boolean =
    chromeSuppressed ||
        (!tabBarMounted &&
            (route in MINI_PLAYER_HIDDEN_ROUTES || !hasCurrent))

/** 离线细条：同款 OnboardingScreen HTTP 明文警告行样式（PixelBadge + bodySm/pxWarn） */
@Composable
private fun OfflineBanner(modifier: Modifier = Modifier) {
    val lcd = if (isIpodChrome()) LocalIpodColors.current else null
    val warn = lcd?.text ?: PixelColors.pxWarn
    Row(
        modifier = modifier
            .fillMaxWidth()
            .background(warn.copy(alpha = 0.10f))
            // v6 #3：statusBarsPadding 由调用点移入本链 background 之后——
            // 染色覆盖状态栏区（消「黑绿扫描线→琥珀条→深绿顶栏」三层夹心）；
            // 内容 padding 仍在垫后，行内容区口径不变
            .statusBarsPadding()
            .padding(horizontal = 12.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PixelBadge(label = "离线", color = warn)
        Spacer(Modifier.width(8.dp))
        PixelText(
            text = "网络已断开——展示本地缓存内容",
            style = PixelTypography.bodySm,
            color = warn,
        )
    }
}
