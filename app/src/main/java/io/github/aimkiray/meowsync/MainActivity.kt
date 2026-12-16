package io.github.aimkiray.meowsync

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import io.github.aimkiray.meowsync.core.data.PendingServerSwitchResumer
import io.github.aimkiray.meowsync.core.data.SettingsRepository
import io.github.aimkiray.meowsync.core.download.DownloadNotifier
import io.github.aimkiray.meowsync.core.download.DownloadedCoverIndex
import io.github.aimkiray.meowsync.core.network.MeowSyncApi
import io.github.aimkiray.meowsync.core.network.ServerReachability
import io.github.aimkiray.meowsync.core.network.ServerUrlStore
import io.github.aimkiray.meowsync.core.network.SessionManager
import io.github.aimkiray.meowsync.core.playback.PlaybackController
import io.github.aimkiray.meowsync.core.themepack.ThemePackStore
import io.github.aimkiray.meowsync.ui.components.LocalServerUrlStore
import io.github.aimkiray.meowsync.ui.components.MeowSyncAppShell
import io.github.aimkiray.meowsync.ui.components.StartupSettingsFailure
import io.github.aimkiray.meowsync.ui.components.decideStartDestination
import io.github.aimkiray.meowsync.ui.nav.PendingNavigation
import io.github.aimkiray.meowsync.ui.nav.Routes
import io.github.aimkiray.meowsync.ui.nav.StartDestinationCodec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import org.koin.android.ext.android.inject

/**
 * §3.6/§13.2 应用壳 Activity：
 * - 共享 `MeowSyncAppShell`（外观偏好 + 启动失败恢复重订阅 `appearanceRevision` + `MeowSyncTheme` + `AppScaffold`）；
 * - 启动路由决策（§13.1）委托共享 `decideStartDestination`，并在 home 决策成立时消费通知 `navigate_to`；
 * - API 33+ `POST_NOTIFICATIONS`：约 home 首达时申请一次。
 */
class MainActivity : ComponentActivity() {

    private val sessionManager: SessionManager by inject()
    private val playbackController: PlaybackController by inject()
    private val serverReachability: ServerReachability by inject()
    private val settings: SettingsRepository by inject()
    private val api: MeowSyncApi by inject()
    private val serverUrlStore: ServerUrlStore by inject()
    private val json: Json by inject()
    private val downloadedCovers: DownloadedCoverIndex by inject()
    private val themePackStore: ThemePackStore by inject()
    private val pendingServerSwitchResumer: PendingServerSwitchResumer by inject()

    /** null = 决策中（闪屏态 LoadingBox） */
    private val startDestination = MutableStateFlow<Any?>(null)
    private val appearanceRevision = MutableStateFlow(0)
    private var navigationGeneration = 0
    private var startJob: Job? = null

    /** 通知 intent extra（`navigate_to=downloads|player`），启动决策时消费 */
    private var pendingNavigateTo: String? = null

    /** 通知权限本进程只申请一次（session 翻转与直达 home 两路共用去重） */
    private var notifPermissionAsked = false

    private var ipodFullscreenActive = false

    private val notifPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            // 拒绝也能播（§8.3）——无后续处理
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT),
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode =
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                    } else {
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                    }
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isNavigationBarContrastEnforced = false
        }
        consumeNavigateExtra(intent)

        val restoredDest = savedInstanceState
            ?.getString(KEY_START_DESTINATION)
            ?.let(StartDestinationCodec::decode)
        navigationGeneration = savedInstanceState?.getInt(KEY_NAVIGATION_GENERATION) ?: 0

        fun resolveStart() {
            val recoveringFromFailure = startDestination.value === StartupSettingsFailure
            startJob?.cancel()
            startDestination.value = null
            startJob = lifecycleScope.launch {
                val recovered = try {
                    pendingServerSwitchResumer.resumePendingServerSwitch()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    startDestination.value = StartupSettingsFailure
                    return@launch
                }
                if (recoveringFromFailure) {
                    // DataStore 首读瞬时失败会终结 appearancePrefs，重试恢复后递增 revision 重订阅
                    appearanceRevision.value++
                }
                if (recovered) navigationGeneration++ // Do not restore the previous server's nav stack.
                if (recovered || restoredDest == null) {
                    val decided = decideStartDestination(settings, api, json, sessionManager)
                    if (decided === StartupSettingsFailure) {
                        startDestination.value = StartupSettingsFailure
                        return@launch
                    }
                    startDestination.value = if (decided == Routes.Home) {
                        val pending = pendingNavigateTo
                        pendingNavigateTo = null
                        PendingNavigation.routeFor(pending) ?: decided
                    } else {
                        pendingNavigateTo = null
                        decided
                    }
                    return@launch
                }
                val pending = pendingNavigateTo
                pendingNavigateTo = null
                startDestination.value = restoredDest
                val sessionAuthed = when (sessionManager.state.value) {
                    SessionManager.SessionState.OPEN,
                    SessionManager.SessionState.LOGGED_IN -> true
                    SessionManager.SessionState.SETUP_REQUIRED,
                    SessionManager.SessionState.LOGGED_OUT -> false
                    SessionManager.SessionState.UNKNOWN ->
                        restoredDest !is Routes.Login && restoredDest !is Routes.Onboarding
                }
                if (sessionAuthed) {
                    PendingNavigation.routeFor(pending)?.let(PendingNavigation::holdForRestore)
                }
            }
        }
        resolveStart()

        lifecycleScope.launch {
            sessionManager.state.collect { s ->
                if (s == SessionManager.SessionState.OPEN ||
                    s == SessionManager.SessionState.LOGGED_IN
                ) {
                    maybeRequestNotificationPermission()
                }
            }
        }
        lifecycleScope.launch {
            startDestination.collect { d ->
                if (d == Routes.Home) maybeRequestNotificationPermission()
            }
        }

        setContent {
            val dest by startDestination.collectAsState()
            val rev by appearanceRevision.collectAsState()
            MeowSyncAppShell(
                settings = settings,
                themePackStore = themePackStore,
                serverUrlProvider = serverUrlStore,
                downloadedCovers = downloadedCovers,
                sessionManager = sessionManager,
                playbackController = playbackController,
                serverReachability = serverReachability,
                destination = dest,
                appearanceRevision = rev,
                navigationGeneration = navigationGeneration,
                paintBacking = false,
                onRetryStartup = ::resolveStart,
                onImmersiveFullscreenChanged = ::applyImmersiveFullscreen,
                extraLocals = { content ->
                    CompositionLocalProvider(LocalServerUrlStore provides serverUrlStore, content = content)
                },
            )
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && ipodFullscreenActive) {
            applyImmersiveFullscreen(true)
        }
    }

    private fun applyImmersiveFullscreen(fullscreen: Boolean) {
        ipodFullscreenActive = fullscreen
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        if (fullscreen) {
            controller.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars())
        } else {
            controller.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_DEFAULT
            controller.show(WindowInsetsCompat.Type.systemBars())
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return
        val target = intent.getStringExtra(DownloadNotifier.EXTRA_NAVIGATE_TO)
        intent.removeExtra(DownloadNotifier.EXTRA_NAVIGATE_TO)
        PendingNavigation.dispatchTarget(target)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(KEY_NAVIGATION_GENERATION, navigationGeneration)
        startDestination.value?.takeUnless { it === StartupSettingsFailure }?.let {
            outState.putString(KEY_START_DESTINATION, StartDestinationCodec.encode(it))
        }
    }

    private fun consumeNavigateExtra(intent: Intent?) {
        if (intent == null ||
            intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0
        ) return
        intent.getStringExtra(DownloadNotifier.EXTRA_NAVIGATE_TO)?.let { target ->
            pendingNavigateTo = target
            intent.removeExtra(DownloadNotifier.EXTRA_NAVIGATE_TO)
        }
    }

    private fun maybeRequestNotificationPermission() {
        if (notifPermissionAsked) return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            == PackageManager.PERMISSION_GRANTED
        ) return
        notifPermissionAsked = true
        notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    private companion object {
        private const val KEY_NAVIGATION_GENERATION = "startup_navigation_generation"
        const val KEY_START_DESTINATION = "meowsync_start_destination"
    }
}
