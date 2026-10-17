package io.github.aimkiray.meowsync.ui.nav

import androidx.compose.animation.EnterTransition
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import io.github.aimkiray.meowsync.feature.downloads.DownloadsScreen
import io.github.aimkiray.meowsync.feature.history.HistoryScreen
import io.github.aimkiray.meowsync.feature.home.HomeScreen
import io.github.aimkiray.meowsync.feature.home.HomeTab
import io.github.aimkiray.meowsync.feature.login.LoginScreen
import io.github.aimkiray.meowsync.feature.onboarding.OnboardingScreen
import io.github.aimkiray.meowsync.feature.player.LyricsScreen
import io.github.aimkiray.meowsync.feature.player.PlayerScreen
import io.github.aimkiray.meowsync.feature.player.QueueScreen
import io.github.aimkiray.meowsync.feature.playlist.PlaylistScreen
import io.github.aimkiray.meowsync.feature.search.SearchScreen
import io.github.aimkiray.meowsync.feature.settings.SettingsScreen

/**
 * §13.1 全路由表装配。
 *
 * - U5 屏（home/playlist/search/history）直引实现；
 * - U7 屏（onboarding/login/settings/downloads）签名 = `(navController)`，
 *   跳转走其内部 `NavTarget` 字符串路由（与 `@SerialName` pattern 同名匹配）；
 * - U6 屏（player/queue/lyrics）签名 = `(nav)` 同理直引。
 */
@Composable
fun MeowSyncNavHost(
    navController: NavHostController,
    startDestination: Any,
    homeTab: HomeTab,
    modifier: Modifier = Modifier,
) {
    NavHost(
        navController = navController,
        startDestination = startDestination,
        modifier = modifier,
        // 顶缘对齐显式钉位：库默认本就是 TopStart（2.9.4 源码核实），此参数行为
        // 上为 no-op，仅防未来库默认变更、不依赖隐式行为——上弹根因实为容器
        // 尺寸动画默认行为（补间+裁剪），修复见下方 sizeTransform。
        contentAlignment = Alignment.TopStart,
        // 容器尺寸 snap + 不裁剪：容器高瞬时落定为终值（slideOutVertically 的 it
        // 恒定、滑距确定），且离场弹层保持全身下滑、越界部分照常绘制——
        // sheet 语义正确地盖在重现的 MiniPlayer/TabBar 上滑出。
        // 该 lambda 作用于全部转场，但仅两侧实测尺寸不等时才生效——当前所有
        // destination 等尺寸，对其他路由为 no-op；未来新增 wrap-content/对话框式
        // destination 可用 destination 级 sizeTransform 覆盖。
        // 注：容器骤缩残影的主修复在 AppScaffold 的 LocalSheetChromeSuppressed
        // （sheet 在场期间 chrome 延迟回归 → 容器不再收缩）；本 snap+clip=false
        // 改作 belt-and-suspenders，兜住其余容器尺寸骤变源。
        sizeTransform = {
            SizeTransform(clip = false, sizeAnimationSpec = { _, _ -> snap() })
        },
        // v5 C-13 滑入覆盖式：新页自右 1/4 屏幅滑入 + 160ms 淡入盖旧页、旧页
        // 160ms 淡出——透明容器下不再有双页文字原地叠印（v4 纯淡变在壁纸层上
        // 仍见叠影）；player/queue/lyrics 目的地级 slide+fade 覆盖不动
        enterTransition = {
            slideInHorizontally(tween(260, easing = LinearOutSlowInEasing)) { it / 4 } +
                fadeIn(tween(160))
        },
        exitTransition = { fadeOut(tween(160)) },
        // §13.4 弹层语义：player sheet popExit 下滑消失（280ms）期间，下层目的地
        // 须原位全亮显露——被 pop 侧为 player 时给 EnterTransition.None 静止，避免
        // sheet 走后内容仍半透明拖尾；其余 pop 随全局收敛到 160ms 淡入。
        popEnterTransition = {
            if (routeBase(initialState.destination.route) == "player") EnterTransition.None
            else fadeIn(tween(160))
        },
        popExitTransition = {
            slideOutHorizontally(tween(240, easing = FastOutSlowInEasing)) { it / 4 } +
                fadeOut(tween(200))
        },
    ) {
        composable<Routes.Onboarding> {
            OnboardingScreen(navController = navController)
        }
        composable<Routes.Login> {
            LoginScreen(navController = navController)
        }
        composable<Routes.Home> {
            HomeScreen(
                tab = homeTab,
                onOpenPlaylist = { navController.navigate(Routes.Playlist(it)) },
                onOpenSearch = { navController.navigate(Routes.Search) },
                onOpenHistory = { navController.navigate(Routes.History) },
                onOpenDownloads = { navController.navigate(Routes.Downloads) },
                onOpenSettings = { navController.navigate(Routes.Settings) },
                onOpenPlayer = { navController.navigate(Routes.Player) { launchSingleTop = true } },
            )
        }
        composable<Routes.Playlist> {
            PlaylistScreen(onBack = { navController.popBackStack() })
        }
        composable<Routes.Search> {
            SearchScreen(
                onBack = { navController.popBackStack() },
                onOpenPlaylist = { navController.navigate(Routes.Playlist(it)) },
            )
        }
        composable<Routes.History> {
            HistoryScreen(
                onBack = { navController.popBackStack() },
                onOpenPlaylist = { navController.navigate(Routes.Playlist(it)) },
            )
        }
        // §9/§13.4 player 底部弹层动效（Spotify/Apple Music/Finamp sheet 语义）：
        // 自底部滑入覆盖 miniplayer；被 queue/lyrics 前推时原地保层（不位移——
        // BOM 内 animation 无公开 ExitTransition.Hold（等价可达方式尚有 scope 级
        // 1.6+ 公开的 ExitTransition.KeepUntilTransitionsFinished，选 fadeOut(1f)
        // 是刻意简化），用 alpha 恒 1 的定长 fade
        // 等价占位：转场窗口内内容原样留在底层，且栈空 navigate-home 推送路径不
        // 重复滑出；700ms 定长保守保留，盖过全局已收敛 240ms 的 fadeIn
        // 窗口（v4 §0#5 前对齐旧默认））；自 queue/lyrics pop
        // 回时已在底层不再滑入；下拉解散/返回时向下持续滑出+轻衰减——pop 期间
        // outgoing entry 保持组合，下层 home 逐步显露，消除"松手整页瞬切"。
        composable<Routes.Player>(
            enterTransition = {
                slideInVertically(animationSpec = tween(260, easing = LinearOutSlowInEasing)) { it }
            },
            exitTransition = {
                fadeOut(animationSpec = tween(700, easing = LinearEasing), targetAlpha = 1f)
            },
            popEnterTransition = { EnterTransition.None },
            popExitTransition = {
                slideOutVertically(animationSpec = tween(280, easing = FastOutSlowInEasing)) { it } +
                    fadeOut(animationSpec = tween(280, easing = LinearEasing), targetAlpha = 0.7f)
            },
        ) {
            PlayerScreen(nav = navController)
        }
        // v4 §0#5/#6：queue/lyrics 属弹层家族——目的地级 enter 以上滑覆盖为主
        //（1/6 屏幅、260ms LinearOutSlowIn）+ 220ms 短淡辅助；popExit 对称下滑
        // 消失。语义=上覆盖下、消 700ms fadeIn 叠在保层封面上的叠影窗
        composable<Routes.Queue>(
            enterTransition = {
                slideInVertically(tween(260, easing = LinearOutSlowInEasing)) { it / 6 } +
                    fadeIn(tween(220))
            },
            popExitTransition = {
                slideOutVertically(tween(260)) { it / 6 } +
                    fadeOut(tween(220))
            },
        ) {
            QueueScreen(nav = navController)
        }
        composable<Routes.Lyrics>(
            enterTransition = {
                slideInVertically(tween(260, easing = LinearOutSlowInEasing)) { it / 6 } +
                    fadeIn(tween(220))
            },
            popExitTransition = {
                slideOutVertically(tween(260)) { it / 6 } +
                    fadeOut(tween(220))
            },
        ) {
            LyricsScreen(nav = navController)
        }
        composable<Routes.Downloads> {
            DownloadsScreen(navController = navController)
        }
        composable<Routes.Settings> {
            SettingsScreen(navController = navController)
        }
    }
}
