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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import io.github.aimkiray.meowsync.core.data.PendingServerSwitchResumer
import io.github.aimkiray.meowsync.core.data.ServerSwitchJanitor
import io.github.aimkiray.meowsync.core.data.SettingsRepository
import io.github.aimkiray.meowsync.core.download.DownloadedCoverIndex
import io.github.aimkiray.meowsync.core.download.DownloadNotifier
import io.github.aimkiray.meowsync.core.network.MeowSyncApi
import io.github.aimkiray.meowsync.core.network.ServerReachability
import io.github.aimkiray.meowsync.core.network.ServerUrlStore
import io.github.aimkiray.meowsync.core.network.SessionCookieJar
import io.github.aimkiray.meowsync.core.network.SessionManager
import io.github.aimkiray.meowsync.core.network.apiCall
import io.github.aimkiray.meowsync.core.playback.PlaybackController
import io.github.aimkiray.meowsync.core.themepack.ThemePackStore
import io.github.aimkiray.meowsync.ui.components.AppScaffold
import io.github.aimkiray.meowsync.ui.components.ErrorState
import io.github.aimkiray.meowsync.ui.components.LoadingBox
import io.github.aimkiray.meowsync.ui.ipod.StartupSurface
import io.github.aimkiray.meowsync.ui.ipod.startupSurface
import io.github.aimkiray.meowsync.ui.components.LocalDownloadedCovers
import io.github.aimkiray.meowsync.ui.components.LocalServerUrlProvider
import io.github.aimkiray.meowsync.ui.components.LocalServerUrlStore
import io.github.aimkiray.meowsync.ui.nav.PendingNavigation
import io.github.aimkiray.meowsync.ui.nav.Routes
import io.github.aimkiray.meowsync.ui.nav.StartDestinationCodec
import io.github.aimkiray.meowsync.ui.nav.StartServerUrlProbe
import io.github.aimkiray.meowsync.ui.theme.LocalThemePackSource
import io.github.aimkiray.meowsync.ui.theme.MeowSyncTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import org.koin.android.ext.android.inject

/**
 * §3.6/§13.2 应用壳 Activity：
 * - `MeowSyncTheme`（theme_mode 三态直通 SettingsRepository）+ `AppScaffold`；
 * - 启动路由决策（§13.1）：serverUrl 空 → `onboarding`；`/auth/status`
 *   setupRequired → `login?setup=true`；authEnabled 未认证 → `login`；
 *   其余/探针失败（离线）→ `home`；通知 intent `navigate_to`（downloads/
 *   player）在 home 决策成立时改写为对应路由起步（回退兜底见 DownloadsScreen）；
 * - SessionExpired 全局收口在 AppScaffold 内由 `SessionManager.state`
 *   派生消费（一次性 events 不可靠——无 collector 窗口丢事件，state 是真源）；
 * - API 33+ `POST_NOTIFICATIONS`：session 转入 OPEN/LOGGED_IN（≈home 首达，
 *   navController 归 AppScaffold 内部——目的流取不到，session 为域内最近似信号）
 *   或决策直达 home 时申请一次（拒绝照常播放，§8.3 口径）。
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
    private val serverSwitchJanitor: ServerSwitchJanitor by inject()
    private val cookieJar: SessionCookieJar by inject()

    /**
     * S3 截断续做唯一实现（与 `OnboardingViewModel.init` 共用）——启动钩子
     * 覆盖「进程被杀/返回键退出后重启直达 Home/Login、不构造 onboarding VM」
     * 的主场景。
     */
    private val pendingServerSwitchResumer =
        PendingServerSwitchResumer(settings, serverSwitchJanitor, cookieJar)

    /** null = 决策中（闪屏态 LoadingBox） */
    private val startDestination = MutableStateFlow<Any?>(null)
    private var navigationGeneration = 0
    private object StartupSettingsFailure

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
            startDestination.value = null
            lifecycleScope.launch {
                val recovered = try {
                    pendingServerSwitchResumer.resumePendingServerSwitch()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    startDestination.value = StartupSettingsFailure
                    return@launch
                }
                if (recovered) navigationGeneration++ // Do not restore the previous server's nav stack.
                if (recovered || restoredDest == null) {
                    startDestination.value = decideStartDestination()
                    return@launch
                }
                // config change/回收重建：复用已决路由，不重复 authStatus 探针。
                // icicle 残留而进程已杀（HyperOS 后台回收）时通知 tap 亦走此分支。
                // 注意：改写 startDestination 为 PI 目标无效——rememberNavController
                // 恢复的 back stack 会遮蔽它（onGraphCreated 忽略 startDestination），
                // 故鉴权后路径把 PI 目标挂起到 PendingNavigation，由 AppScaffold
                // collector 订阅激活时 drain，navigate 叠在恢复栈顶（可 back 回恢复屏）
                val pending = pendingNavigateTo
                pendingNavigateTo = null   // 消费即清，防残留目标在后续重建中被二次消费
                startDestination.value = restoredDest
                // auth 门槛（与 decideStartDestination 同义：未认证落地不劫持）取
                // SessionManager 活态而非 restoredDest——后者只是启动时刻决策的
                // icicle 残影：冷启未登录存 "login" → 用户登录（Login 已弹出栈）
                // → 被杀重建后恢复路由仍解码为 Login，旧门槛误拦 PI（S3 假阴性）。
                // OPEN/LOGGED_IN 放行；SETUP_REQUIRED/LOGGED_OUT 拦截；UNKNOWN
                // （进程被杀重建、本帧尚无探针结果——onCreate 不能挂起补探）回退
                // restoredDest 代理门槛，保守宁丢 PI 不把 PI 目标叠上未认证栈。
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
            // 主题包维度 theme_id（themepack-A §5.3/§5.4；与 theme_mode 三态正交）
            val themeId by settings.themeId
                .collectAsState(initial = SettingsRepository.DEFAULT_THEME_ID)
            // 像素特效开关（§7.3 扫描线默认开/§8.3 抖动默认关）→ LocalPixelEffects
            val pixelScanlines by settings.pixelScanlines
                .collectAsState(initial = SettingsRepository.DEFAULT_PIXEL_SCANLINES)
            val pixelDither by settings.pixelDither
                .collectAsState(initial = SettingsRepository.DEFAULT_PIXEL_DITHER)
            val uiChrome by produceState<String?>(null, settings) {
                settings.uiChrome.collect { value = it }
            }
            val deviceColor by produceState<String?>(null, settings) {
                settings.deviceColor.collect { value = it }
            }
            val ipodFullscreen by produceState<Boolean?>(null, settings) {
                settings.ipodFullscreen.collect { value = it }
            }
            LaunchedEffect(uiChrome, ipodFullscreen) {
                val resolvedChrome = uiChrome ?: return@LaunchedEffect
                val resolvedFullscreen = ipodFullscreen ?: return@LaunchedEffect
                applyImmersiveFullscreen(
                    resolvedChrome == SettingsRepository.UI_CHROME_IPOD && resolvedFullscreen,
                )
            }
            val dest by startDestination.collectAsState()
            // LocalThemePackSource 的消费者是 MeowSyncTheme 本体——provider 须包到
            // 其外侧（CompositionLocal 只向下游可见；挂进 content 块则主题层读到
            // 默认 null，包永不激活）。规格 §5.4 示意块按此纠偏落地。
            CompositionLocalProvider(LocalThemePackSource provides themePackStore) {
                MeowSyncTheme(
                    themeMode = themeMode,
                    themeId = themeId,
                    uiChrome = uiChrome ?: SettingsRepository.DEFAULT_UI_CHROME,
                    deviceColor = deviceColor ?: SettingsRepository.DEFAULT_DEVICE_COLOR,
                    scanlinesEnabled = pixelScanlines,
                    ditherEnabled = pixelDither,
                    applyPack = uiChrome == SettingsRepository.UI_CHROME_PIXEL,
                ) {
                    CompositionLocalProvider(
                        // common 读口（ServerUrlStore IS-A ServerUrlProvider 透传，
                        // 与 MainViewController 注入同位）+ android HttpUrl 读口并存；
                        // S8 本地封面索引同缝（trackCoverUrls 链首 file:// 源）
                        LocalServerUrlProvider provides serverUrlStore,
                        LocalServerUrlStore provides serverUrlStore,
                        LocalDownloadedCovers provides downloadedCovers,
                    ) {
                        val chromePrefsReady = uiChrome != null &&
                            deviceColor != null &&
                            ipodFullscreen != null
                        when (startupSurface(dest, chromePrefsReady, StartupSettingsFailure)) {
                            StartupSurface.Loading -> {
                                // Q8：探针长等（8s 超时窗）补文案——2.5s 未决即提示，
                                // 白屏期不再零反馈（轻量版：不加快捷跳过）
                                var showProbeHint by remember { mutableStateOf(false) }
                                LaunchedEffect(Unit) {
                                    delay(PROBE_HINT_DELAY_MS)
                                    showProbeHint = true
                                }
                                LoadingBox(
                                    hint = if (showProbeHint) "正在连接服务器…" else null,
                                )
                            }
                            StartupSurface.Failure -> ErrorState(
                                "无法读取或恢复服务器设置",
                                onRetry = ::resolveStart,
                            )
                            StartupSurface.Scaffold -> key(navigationGeneration) {
                                AppScaffold(
                                    startDestination = dest!!,
                                    sessionManager = sessionManager,
                                    playbackController = playbackController,
                                    serverReachability = serverReachability,
                                )
                            }
                        }
                    }
                }
            }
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
        // delivered-to-top 送达的 navigate_to（U-REG9 实测：icicle 重建时
        // 新 PI intent 只进 newIntents、不替换 r.intent——onCreate 拿到的
        // 是无 extra 的陈旧 intent，真实目标由此到达）。与
        // consumeNavigateExtra 同一 from-history 门槛（S2）；跳板转发的
        // 全新 intent 永不携带该 flag，防御性保留。经 dispatchTarget
        // 分流：有存活 AppScaffold collector 即时 navigate；重建帧中尚无
        // collector 则挂起 held 槽，由订阅激活时 drain 叠栈。
        // 不 seed pendingNavigateTo——该字段仅 onCreate 消费，此处 seed
        // 会残留至下次重建被误消费（陈旧目标误导航）。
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
        // S2：recents/任务恢复的 from-history 重投整体跳过——removeExtra 只改
        // 本端 Intent parcel，system_server 的 ActivityRecord 保留原 extras，
        // 每次杀进程后从 recents 重开都会把陈旧 navigate_to 重投回来；
        // 这类重投由系统打 FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY，而真实通知
        // tap（NavTrampolineActivity 显式 startActivity / onNewIntent 送达的
        // 全新 intent）永不携带——据此区分，seed 一并跳过。
        if (intent == null ||
            intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0
        ) return
        intent.getStringExtra(DownloadNotifier.EXTRA_NAVIGATE_TO)?.let { target ->
            pendingNavigateTo = target
            // 消费即从本 Activity intent 摘除：config-change relaunch 重投的是
            // 同一 Intent 对象，摘除防止陈旧 navigate_to 在后续重建中被二次消费
            // （通知再点经跳板投递的是全新 intent，不受影响）
            intent.removeExtra(DownloadNotifier.EXTRA_NAVIGATE_TO)
            // 此处只 seed 不投递：onCreate 阶段 AppScaffold 必然尚未订阅
            // （emit 直丢），且挂起 held 槽会绕过 decideStartDestination
            // 的鉴权门槛（未认证冷启也把 PI 目标叠上 login）——投递统一
            // 收口在 onNewIntent/NavTrampolineActivity 的 dispatchTarget
        }
    }

    /**
     * §13.1 启动路由决策。探针 8s 超时兜底+失败（服务不可达/超时）落 `home`——
     * 离线态本地已下载内容可用，各屏 ScreenState.Error 自带重试。
     */
    private suspend fun decideStartDestination(): Any {
        val configuredUrl = StartServerUrlProbe.read(settings.serverUrl, SERVER_URL_WAIT_MS)
            ?: return StartupSettingsFailure
        if (configuredUrl.isBlank()) return Routes.Onboarding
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
        // 通知落地：决策为 home（即鉴权门已过）才消费 navigate_to，
        // auth 门控优先——login/onboarding 落地时不劫持
        return if (decided == Routes.Home) {
            val pending = pendingNavigateTo
            pendingNavigateTo = null   // 消费即清——残留目标会在 icicle 重建分支被二次消费
            PendingNavigation.routeFor(pending) ?: decided
        } else {
            // Q1 死写对齐「消费即清」不变量：非 home 落地不消费 pending，
            // 但同样清零——残留目标会在下次 icicle 重建分支被误消费
            pendingNavigateTo = null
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

    // startDestination ↔ icicle 串编解码委托 ui.nav.StartDestinationCodec
    // （internal object，JVM 可测；decode 未知串兜底 Home——Q6）

    private companion object {
        private const val KEY_NAVIGATION_GENERATION = "startup_navigation_generation"
        const val KEY_START_DESTINATION = "meowsync_start_destination"
        const val PROBE_TIMEOUT_MS = 8_000L
        const val PROBE_HINT_DELAY_MS = 2_500L
        /** serverUrl 首值读取上限——超时按探针失败同口径落 home（≠ 未配置 onboarding） */
        const val SERVER_URL_WAIT_MS = 5_000L
    }
}
