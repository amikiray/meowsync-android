package app.meowsync.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import app.meowsync.core.network.SessionManager
import app.meowsync.core.playback.PlaybackController
import app.meowsync.feature.home.HomeTab
import app.meowsync.feature.home.HomeTabBar
import app.meowsync.ui.nav.MeowSyncNavHost
import app.meowsync.ui.nav.PendingNavigation
import app.meowsync.ui.nav.Routes
import app.meowsync.ui.nav.routeBase
import app.meowsync.ui.pixel.PixelColors
import app.meowsync.ui.pixel.PixelSnackbarHost
import app.meowsync.ui.pixel.pixelScanline
import kotlinx.coroutines.flow.SharedFlow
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
 * - `SessionManager.events` → SessionExpired：snackbar「登录已过期」+
 *   `navigate(login) { popUpTo(0) }`（§6.8 收口点——U7 SessionGate 之外的本层接线）；
 * - `PlaybackController.playback.error` → 全局 snackbar 消费 + `clearError`（§8.8 出口）。
 */
@Composable
fun AppScaffold(
    startDestination: Any,
    sessionEvents: SharedFlow<SessionManager.SessionEvent>,
    playbackController: PlaybackController,
) {
    val navController = rememberNavController()
    val snackbarHostState = remember { SnackbarHostState() }
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route
    var homeTabName by rememberSaveable { mutableStateOf(HomeTab.LIBRARY.name) }
    val homeTab = HomeTab.entries.firstOrNull { it.name == homeTabName } ?: HomeTab.LIBRARY

    // §6.8 会话失效全局跳转（SessionGate 接线点在 NavHost 层）
    LaunchedEffect(navController) {
        sessionEvents.collect { event ->
            when (event) {
                SessionManager.SessionEvent.SessionExpired -> {
                    navController.navigate(Routes.Login()) {
                        popUpTo(0) { inclusive = true }
                        launchSingleTop = true
                    }
                    snackbarHostState.showSnackbar("登录已过期，请重新登录")
                }
            }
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
    // 叠栈顶（改写 startDestination 会被恢复栈遮蔽，故走 navigate）
    LaunchedEffect(navController) {
        PendingNavigation.events
            .onSubscription { PendingNavigation.consumeHeld()?.let { emit(it) } }
            .collect { route ->
                navController.navigate(route) { launchSingleTop = true }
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
                Column {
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
            MeowSyncNavHost(
                navController = navController,
                startDestination = startDestination,
                homeTab = homeTab,
                modifier = Modifier.padding(padding),
            )
        }
    }
}
