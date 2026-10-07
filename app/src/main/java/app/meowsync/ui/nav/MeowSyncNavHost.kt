package app.meowsync.ui.nav

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import app.meowsync.feature.downloads.DownloadsScreen
import app.meowsync.feature.history.HistoryScreen
import app.meowsync.feature.home.HomeScreen
import app.meowsync.feature.home.HomeTab
import app.meowsync.feature.login.LoginScreen
import app.meowsync.feature.onboarding.OnboardingScreen
import app.meowsync.feature.player.LyricsScreen
import app.meowsync.feature.player.PlayerScreen
import app.meowsync.feature.player.QueueScreen
import app.meowsync.feature.playlist.PlaylistScreen
import app.meowsync.feature.search.SearchScreen
import app.meowsync.feature.settings.SettingsScreen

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
        composable<Routes.Player> {
            PlayerScreen(nav = navController)
        }
        composable<Routes.Queue> {
            QueueScreen(nav = navController)
        }
        composable<Routes.Lyrics> {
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
