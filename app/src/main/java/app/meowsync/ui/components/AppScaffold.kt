package app.meowsync.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import app.meowsync.core.network.ServerReachability
import app.meowsync.core.network.SessionManager
import app.meowsync.core.playback.PlaybackController
import app.meowsync.feature.home.HomeTab
import app.meowsync.feature.home.HomeTabBar
import app.meowsync.feature.player.MINI_PLAYER_HIDDEN_ROUTES
import app.meowsync.ui.nav.MeowSyncNavHost
import app.meowsync.ui.nav.PendingNavigation
import app.meowsync.ui.nav.Routes
import app.meowsync.ui.nav.routeBase
import app.meowsync.ui.nav.shouldDeliverPending
import app.meowsync.ui.pixel.PixelBadge
import app.meowsync.ui.pixel.PixelColors
import app.meowsync.ui.pixel.PixelSnackbarHost
import app.meowsync.ui.pixel.PixelText
import app.meowsync.ui.pixel.PixelTypography
import app.meowsync.ui.pixel.pixelScanline
import kotlinx.coroutines.flow.onSubscription

/**
 * §13.2/§6.17 壳层：`Scaffold.bottomBar` = `MiniPlayerSlot` +（仅 home 路由）
 * `HomeTabBar`；`NavHost` 吃 content padding。
 *
 * 像素换皮：`pxBg` 底 + CRT 扫描线垫底（仅底衬层——内容含小字画在线层
 * 之上不糊，§5.15）；snackbar 宿主换 `PixelSnackbarHost`。insets 仍由
 * Scaffold 单层消费（D-9），底衬层不参与 inset 语义。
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
    // MiniPlayer 早退判据含 queueState.current==null（MiniPlayer.kt）——
    // 底槽空壳判定需同源 queue 流，否则空队列下 pxSurface 画空壳白带
    val queue by playbackController.queueState.collectAsStateWithLifecycle()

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
                    snackbarHostState.showSnackbar("登录已过期，请重新登录")
                }
            }
            prev = state
        }
    }

    // §8.8 播放错误统一出口
    LaunchedEffect(playbackController) {
        playbackController.playback.collect { p ->
            p.error?.let {
                snackbarHostState.showSnackbar(it)
                playbackController.clearError()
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
                    if (shouldDeliverPending(sessionManager.state.value, startDestination)) {
                        emit(held)
                    }
                }
            }
            .collect { route ->
                if (shouldDeliverPending(sessionManager.state.value, startDestination)) {
                    navController.navigate(route) { launchSingleTop = true }
                }
            }
    }

    Box(Modifier.fillMaxSize()) {
        // CRT 底衬：只垫 Scaffold 之下——透明 containerColor 透出
        // pxBg+扫描线；不叠任何文本/控件层（§5.15 仅底衬/大色块区）
        Spacer(
            Modifier
                .matchParentSize()
                .background(PixelColors.pxBg)
                .pixelScanline(),
        )
        Scaffold(
            containerColor = Color.Transparent,
            snackbarHost = { PixelSnackbarHost(snackbarHostState) },
            bottomBar = {
                // 底槽空壳 → 透底（与顶状态栏区同帧语言），否则画 pxSurface。空壳
                // 两种来源：隐藏路由（player/queue/lyrics/onboarding/login）下
                // MiniPlayer 早退；或非 home 路由 + 空队列（queue.current==null）时
                // MiniPlayer 同样早退，槽内仅剩 navPadding，画 pxSurface 会成一条
                // 与 pxBg+scanline 底衬割裂的白带。home 恒有 HomeTabBar → 不空。
                val route = routeBase(currentRoute)
                val bottomBarEmpty =
                    route != "home" && (route in MINI_PLAYER_HIDDEN_ROUTES || queue.current == null)
                Column(
                    Modifier
                        .fillMaxWidth()
                        .background(if (bottomBarEmpty) Color.Transparent else PixelColors.pxSurface)
                        .navigationBarsPadding(),
                ) {
                    MiniPlayerSlot(
                        currentRoute = currentRoute,
                        onExpand = { navController.navigate(Routes.Player) },
                    )
                    if (routeBase(currentRoute) == "home") {
                        HomeTabBar(
                            selected = homeTab,
                            onSelect = { homeTabName = it.name },
                        )
                    }
                }
            },
        ) { padding ->
            Column(
                Modifier
                    .fillMaxSize()
                    .padding(padding),
            ) {
                // 离线细条（审计 Q-⑤）：reachable==false（服务器不可达）时
                // content 顶部（Scaffold 已消费状态栏 inset）显示，恢复即隐
                if (!reachable) {
                    OfflineBanner()
                }
                MeowSyncNavHost(
                    navController = navController,
                    startDestination = startDestination,
                    homeTab = homeTab,
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                )
            }
        }
    }
}

/** 离线细条：同款 OnboardingScreen HTTP 明文警告行样式（PixelBadge + bodySm/pxWarn） */
@Composable
private fun OfflineBanner() {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(PixelColors.pxWarn.copy(alpha = 0.10f))
            .padding(horizontal = 12.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PixelBadge(label = "离线", color = PixelColors.pxWarn)
        Spacer(Modifier.width(8.dp))
        PixelText(
            text = "网络已断开——展示本地缓存内容",
            style = PixelTypography.bodySm,
            color = PixelColors.pxWarn,
        )
    }
}
