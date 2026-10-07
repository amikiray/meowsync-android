package app.meowsync

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import app.meowsync.core.data.SettingsRepository
import app.meowsync.core.network.MeowSyncApi
import app.meowsync.core.network.ServerUrlStore
import app.meowsync.core.network.SessionManager
import app.meowsync.core.network.apiCall
import app.meowsync.core.playback.PlaybackController
import app.meowsync.ui.components.AppScaffold
import app.meowsync.ui.components.LoadingBox
import app.meowsync.ui.components.LocalServerUrlStore
import app.meowsync.ui.nav.Routes
import app.meowsync.ui.theme.MeowSyncTheme
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json

/**
 * §3.6/§13.2 应用壳 Activity：
 * - `MeowSyncTheme`（theme_mode 三态直通 SettingsRepository）+ `AppScaffold`；
 * - 启动路由决策（§13.1）：serverUrl 空 → `onboarding`；`/auth/status`
 *   setupRequired → `login?setup=true`；authEnabled 未认证 → `login`；
 *   其余/探针失败（离线）→ `home`；
 * - `SessionManager.events` 的 SessionExpired 全局收口在 AppScaffold 内消费；
 * - API 33+ `POST_NOTIFICATIONS` 运行时申请（拒绝照常播放，§8.3 口径）。
 */
@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    @Inject lateinit var sessionManager: SessionManager
    @Inject lateinit var playbackController: PlaybackController
    @Inject lateinit var settings: SettingsRepository
    @Inject lateinit var api: MeowSyncApi
    @Inject lateinit var serverUrlStore: ServerUrlStore
    @Inject lateinit var json: Json

    /** null = 决策中（闪屏态 LoadingBox） */
    private val startDestination = MutableStateFlow<Any?>(null)

    private val notifPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            // 拒绝也能播（§8.3）——无后续处理
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        lifecycleScope.launch {
            val dest = decideStartDestination()
            startDestination.value = dest
            if (dest is Routes.Home) maybeRequestNotificationPermission()
        }

        setContent {
            val themeMode by settings.themeMode
                .collectAsState(initial = SettingsRepository.DEFAULT_THEME_MODE)
            val dest by startDestination.collectAsState()
            MeowSyncTheme(themeMode = themeMode) {
                CompositionLocalProvider(LocalServerUrlStore provides serverUrlStore) {
                    when (val d = dest) {
                        null -> LoadingBox()
                        else -> AppScaffold(
                            startDestination = d,
                            sessionEvents = sessionManager.events,
                            playbackController = playbackController,
                        )
                    }
                }
            }
        }
    }

    /**
     * §13.1 启动路由决策。探针失败（服务不可达/超时）落 `home`——
     * 离线态本地已下载内容可用，各屏 ScreenState.Error 自带重试。
     */
    private suspend fun decideStartDestination(): Any {
        if (settings.serverUrl.first().isBlank()) return Routes.Onboarding
        val status = try {
            apiCall(json) { api.authStatus() }.takeIf { it.code == 200 }?.data
        } catch (e: Exception) {
            null
        }
        if (status != null) sessionManager.applyStatus(status)
        return when {
            status == null -> Routes.Home
            status.setupRequired -> Routes.Login(setup = true)
            status.authEnabled && !status.authenticated -> Routes.Login()
            else -> Routes.Home
        }
    }

    /** §8.3 API33+ 通知运行时权限：进 home（即「首次播放前」的最早壳层时机）申请一次 */
    private fun maybeRequestNotificationPermission() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            == PackageManager.PERMISSION_GRANTED
        ) return
        notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
}
