package app.meowsync

import android.Manifest
import android.content.Intent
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
import app.meowsync.core.download.DownloadNotifier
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json

/**
 * §3.6/§13.2 应用壳 Activity：
 * - `MeowSyncTheme`（theme_mode 三态直通 SettingsRepository）+ `AppScaffold`；
 * - 启动路由决策（§13.1）：serverUrl 空 → `onboarding`；`/auth/status`
 *   setupRequired → `login?setup=true`；authEnabled 未认证 → `login`；
 *   其余/探针失败（离线）→ `home`；通知 intent `navigate_to=downloads`
 *   在 home 决策成立时改写为 `downloads` 起步（回退兜底见 DownloadsScreen）；
 * - `SessionManager.events` 的 SessionExpired 全局收口在 AppScaffold 内消费；
 * - API 33+ `POST_NOTIFICATIONS`：session 转入 OPEN/LOGGED_IN（≈home 首达，
 *   navController 归 AppScaffold 内部——目的流取不到，session 为域内最近似信号）
 *   或决策直达 home 时申请一次（拒绝照常播放，§8.3 口径）。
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

    /** §11.2 下载通知 intent extra（`navigate_to=downloads`），启动决策时消费 */
    private var pendingNavigateTo: String? = null

    /** 通知权限本进程只申请一次（session 翻转与直达 home 两路共用去重） */
    private var notifPermissionAsked = false

    private val notifPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            // 拒绝也能播（§8.3）——无后续处理
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        consumeNavigateExtra(intent)

        val restoredDest = savedInstanceState
            ?.getString(KEY_START_DESTINATION)
            ?.let(::decodeDestination)
        if (restoredDest != null) {
            // config change/回收重建：复用已决路由，不重复 authStatus 探针
            startDestination.value = restoredDest
        } else {
            lifecycleScope.launch {
                startDestination.value = decideStartDestination()
            }
        }

        // ≈「home 首达」申请通知权限：onboarding/login 完成后的 home 落地必经
        // OPEN/LOGGED_IN——此时申请覆盖决策直达之外的全部入 home 路径；
        // startDestination==home 兜底覆盖探针失败离线直落 home（session 仍 UNKNOWN）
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

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        consumeNavigateExtra(intent)
        // 已装配后到达的 navigate_to：navController 归 AppScaffold 内部（ui 域外
        // 不可达）——当前 PendingIntent 按默认 launchMode 恒走新实例 onCreate；
        // 若未来 manifest 改 singleTask，需要 ui 层提供目的流/导航句柄收口
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        startDestination.value?.let { outState.putString(KEY_START_DESTINATION, encodeDestination(it)) }
    }

    private fun consumeNavigateExtra(intent: Intent?) {
        intent?.getStringExtra(DownloadNotifier.EXTRA_NAVIGATE_TO)
            ?.let { pendingNavigateTo = it }
    }

    /**
     * §13.1 启动路由决策。探针 8s 超时兜底+失败（服务不可达/超时）落 `home`——
     * 离线态本地已下载内容可用，各屏 ScreenState.Error 自带重试。
     */
    private suspend fun decideStartDestination(): Any {
        if (settings.serverUrl.first().isBlank()) return Routes.Onboarding
        val status = try {
            withTimeoutOrNull(PROBE_TIMEOUT_MS) {
                apiCall(json) { api.authStatus() }.takeIf { it.code == 200 }?.data
            }
        } catch (e: CancellationException) {
            throw e    // 协程取消不可吞——withTimeoutOrNull 之外的 scope 取消须传播
        } catch (e: Exception) {
            null
        }
        if (status != null) sessionManager.applyStatus(status)
        val decided = when {
            status == null -> Routes.Home
            status.setupRequired -> Routes.Login(setup = true)
            status.authEnabled && !status.authenticated -> Routes.Login()
            else -> Routes.Home
        }
        // §11.2 通知落地：决策为 home（即鉴权门已过）才消费 navigate_to，
        // auth 门控优先——login/onboarding 落地时不劫持
        return if (decided == Routes.Home &&
            pendingNavigateTo == DownloadNotifier.ROUTE_DOWNLOADS
        ) {
            Routes.Downloads
        } else {
            decided
        }
    }

    /** §8.3 API33+ 通知运行时权限：约 home 首达（session 有效态）申请一次 */
    private fun maybeRequestNotificationPermission() {
        if (notifPermissionAsked) return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            == PackageManager.PERMISSION_GRANTED
        ) return
        notifPermissionAsked = true
        notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    private fun encodeDestination(dest: Any): String = when (dest) {
        Routes.Onboarding -> "onboarding"
        is Routes.Login -> "login?setup=${dest.setup}"
        Routes.Downloads -> "downloads"
        else -> "home"
    }

    private fun decodeDestination(raw: String): Any = when (raw) {
        "onboarding" -> Routes.Onboarding
        "downloads" -> Routes.Downloads
        "home" -> Routes.Home
        else -> Routes.Login(setup = raw.substringAfter("setup=", "false") == "true")
    }

    private companion object {
        const val KEY_START_DESTINATION = "meowsync_start_destination"
        const val PROBE_TIMEOUT_MS = 8_000L
    }
}
