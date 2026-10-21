package io.github.aimkiray.meowsync

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.ComposeUIViewController
import io.github.aimkiray.meowsync.core.data.PendingServerSwitchResumer
import io.github.aimkiray.meowsync.core.data.ServerSwitchJanitor
import io.github.aimkiray.meowsync.core.data.SettingsRepository
import io.github.aimkiray.meowsync.core.download.DownloadedCoverIndex
import io.github.aimkiray.meowsync.core.network.MeowSyncApi
import io.github.aimkiray.meowsync.core.network.ServerReachability
import io.github.aimkiray.meowsync.core.network.ServerUrlProvider
import io.github.aimkiray.meowsync.core.network.SessionCookieJar
import io.github.aimkiray.meowsync.core.network.SessionManager
import io.github.aimkiray.meowsync.core.network.apiCall
import io.github.aimkiray.meowsync.core.playback.IosPlaybackHost
import io.github.aimkiray.meowsync.core.playback.IosQueuePlayer
import io.github.aimkiray.meowsync.core.playback.PlaybackController
import io.github.aimkiray.meowsync.core.themepack.ThemePackStore
import io.github.aimkiray.meowsync.core.util.iosNsLog
import io.github.aimkiray.meowsync.di.startIosKoin
import io.github.aimkiray.meowsync.ui.components.AppScaffold
import io.github.aimkiray.meowsync.ui.components.LoadingBox
import io.github.aimkiray.meowsync.ui.components.LocalDownloadedCovers
import io.github.aimkiray.meowsync.ui.components.LocalServerUrlProvider
import io.github.aimkiray.meowsync.ui.nav.Routes
import io.github.aimkiray.meowsync.ui.nav.StartServerUrlProbe
import io.github.aimkiray.meowsync.ui.pixel.PixelColors
import io.github.aimkiray.meowsync.ui.pixel.PixelPanel
import io.github.aimkiray.meowsync.ui.pixel.PixelText
import io.github.aimkiray.meowsync.ui.pixel.PixelTypography
import io.github.aimkiray.meowsync.ui.theme.LocalThemePackSource
import io.github.aimkiray.meowsync.ui.theme.MeowSyncTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import org.koin.core.Koin
import platform.UIKit.UIViewController

/**
 * §3.6/§13.2 iOS 应用壳入口——根仓 `iosApp/` SwiftUI 壳经
 * `MainViewControllerKt.MainViewController()` 托管（ContentView
 * `UIViewControllerRepresentable`）。组装语义逐段对齐
 * `MainActivity.setContent`：
 * - `startIosKoin`（幂等）→ 播放域暖机（`attachPlayer` + `PlaybackController`
 *   init 拉起 prefetch/500ms 轮询）→ [IosShellDeps] 壳依赖解析。各屏
 *   ViewModel 由其内部 `koinViewModel` 自取（DI 图装配在 p3a 收口——本函数
 *   只取壳层直需 bean）；navController 归 `AppScaffold` 内部
 *   `rememberNavController`，不经外部注入；
 * - `MeowSyncTheme`（theme_mode/scanlines/dither 三流直通 SettingsRepository，
 *   与 MainActivity 同三条 collect）→ `LocalServerUrlProvider` 注入
 *  （file_ 封面服务端 base——android `LocalServerUrlStore` 的 iOS 同位接缝）
 *   → 起步路由决策（[decideStartDestination]，§13.1）→ `AppScaffold`；
 * - DI/壳装配失败 → [IosBootErrorScreen] 降级（论证：Koin 图崩则 19 屏无一
 *   可渲染，留错误屏优于白屏/裸崩溃；G1 品牌取证屏使命完成退役——字体与
 *   像素组件树已由全量壳接管验证）。
 *
 * iOS 侧无 PendingIntent/深链 trampoline：通知/URL 直达导航入口统一为
 * `PendingNavigation.dispatchTarget(target)`（`ROUTE_DOWNLOADS`/
 * `ROUTE_PLAYER` 常量两端同源）。P5a 起接线已落地：通知 tap 经
 * `IosDownloadNotifier`（`UNUserNotificationCenterDelegateProtocol`，
 * `startIosKoin` 预热段挂 delegate + dao 批次完成沿观察）直投
 * `dispatchTarget`；深链 `open url` 仍待 Swift 壳补挂（记档）。无
 * collector 时 `dispatchTarget` 自动落 held 槽，`AppScaffold` 订阅激活时
 * 过会话门槛 drain 叠栈——与 android「鉴权后叠栈」同语义，起步路由自身
 * 不掺 pending 消费（无双导航）。
 *
 * `StartDestinationCodec` icicle 编解码 iOS 不消费——`ComposeUIViewController`
 * 无 savedInstanceState 等价物：VC 重建 = 全量重探针（等价 android 无
 * icicle 的 fresh `onCreate`），无「恢复栈遮蔽起步路由」问题，故
 * `holdForRestore` 在 iOS 仅服务「通知先于订阅到达」窗口。
 * 通知权限申请（`UNUserNotificationCenter.requestAuthorization`）归
 * `IosDownloadNotifier`——时机=首个活跃批到达（非冷启硬弹，对齐 spec
 * 「appropriate time」口径；拒绝静默降级）。
 */
fun MainViewController(): UIViewController {
    var bootError: String? = null
    val deps = runCatching {
        val koin = startIosKoin()
        // 播放域暖机（W2a 语义保留）：显式 attach ≈ android
        // `PlaybackController.init → MediaController` 连接拉起 service 的
        // 语义——AVAudioSession/锁屏命令/快照恢复提前激活，miniplayer
        // 「上次队列」态可用。attach 重入会重放队列打断在播，
        // `host.player == null` 守卫（SwiftUI 可多次回调
        // makeUIViewController）。
        val host = koin.get<IosPlaybackHost>()
        if (host.player == null) host.attachPlayer(koin.get<IosQueuePlayer>())
        // init 起 prefetch + 500ms playback 轮询（内部 ensureAttached 幂等兜底）
        koin.get<PlaybackController>()
        IosShellDeps(koin)
    }.onFailure {
        bootError = it.message ?: it.toString()
        iosNsLog("iOS 壳装配失败：$bootError")
    }.getOrNull()
    return ComposeUIViewController {
        val d = deps
        if (d == null) {
            IosBootErrorScreen(bootError)
        } else {
            IosAppRoot(d)
        }
    }
}

/**
 * 壳层直需 bean 解析单点——任一 `koin.get` 失败（DI 图未就绪/缺装配）整体
 * 归入外层 runCatching → 降级屏；屏级 ViewModel 不在此取（各屏
 * `koinViewModel` 自取）。
 */
private class IosShellDeps(koin: Koin) {
    val settings: SettingsRepository = koin.get()
    val api: MeowSyncApi = koin.get()
    val json: Json = koin.get()
    val sessionManager: SessionManager = koin.get()
    val playbackController: PlaybackController = koin.get()
    val serverReachability: ServerReachability = koin.get()
    val serverUrlProvider: ServerUrlProvider = koin.get()
    val downloadedCovers: DownloadedCoverIndex = koin.get()
    val themePackStore: ThemePackStore = koin.get()
    val serverSwitchJanitor: ServerSwitchJanitor = koin.get()
    val cookieJar: SessionCookieJar = koin.get()
}

/**
 * `MainActivity.setContent` 段的 iOS 组合：主题三流 + server provider local +
 * 起步决策态（null=闪屏）+ AppScaffold。
 *
 * 起步决策用 `produceState`（MainActivity `MutableStateFlow<Any?>` 同位）：
 * VC 重建即重探针，与 android 无 icicle 的 fresh onCreate 同口径；探针期
 * 外层 `pxBg` 垫底（ComposeUIViewController 默认 UIView 白底——闪屏须
 * 壳内底色，android 侧由 windowBackground/app theme 承担）。
 */
@Composable
private fun IosAppRoot(deps: IosShellDeps) {
    val themeMode by deps.settings.themeMode
        .collectAsState(initial = SettingsRepository.DEFAULT_THEME_MODE)
    // 主题包维度 theme_id（themepack-A §5.3/§5.4；与 theme_mode 三态正交）——
    // android MainActivity 同缝；iOS 导入通道开后本流驱动 pack 激活
    val themeId by deps.settings.themeId
        .collectAsState(initial = SettingsRepository.DEFAULT_THEME_ID)
    val pixelScanlines by deps.settings.pixelScanlines
        .collectAsState(initial = SettingsRepository.DEFAULT_PIXEL_SCANLINES)
    val pixelDither by deps.settings.pixelDither
        .collectAsState(initial = SettingsRepository.DEFAULT_PIXEL_DITHER)
    val dest by produceState<Any?>(initialValue = null, deps) {
        // S3 启动期续做（与 OnboardingViewModel.init / android MainActivity
        // 同一实现）：VC 冷启 = 进程冷启，直达 Home/Login 时不构造 onboarding
        // VM；标记只能在此消费。线程分段归 resumer 内部：读标记落 IO（不阻塞
        // Compose 主线程），janitor.migrate 落主队列（AVPlayer 主线程契约）——
        // 此处不得再包 IO 上下文，否则迁移的 player stop/clear 会在 worker 线程
        // 触碰 AVPlayer。无标记时仅一次本地 DataStore 读——无网络请求、不改
        // 起始目的地判定。
        PendingServerSwitchResumer(
            settings = deps.settings,
            janitor = deps.serverSwitchJanitor,
            cookieJar = deps.cookieJar,
        ).resumePendingServerSwitch()
        value = decideStartDestination(deps)
    }
    // LocalThemePackSource 的消费者是 MeowSyncTheme 本体——provider 须包到
    // 其外侧（CompositionLocal 只向下游可见；android MainActivity 同位记档）。
    // iOS 导入通道开后本装配使 `pack:<id>` 激活链可达（Theme.kt produceState 消费端）
    CompositionLocalProvider(LocalThemePackSource provides deps.themePackStore) {
        MeowSyncTheme(
            themeMode = themeMode,
            themeId = themeId,
            scanlinesEnabled = pixelScanlines,
            ditherEnabled = pixelDither,
        ) {
            CompositionLocalProvider(
                // S8 本地封面索引与 server provider 同缝（trackCoverUrls 消费面）
                LocalServerUrlProvider provides deps.serverUrlProvider,
                LocalDownloadedCovers provides deps.downloadedCovers,
            ) {
                Box(Modifier.fillMaxSize().background(PixelColors.pxBg)) {
                    when (val d = dest) {
                        null -> {
                            // Q8 同款：探针长等 2.5s 未决补「连接中」文案
                            var showProbeHint by remember { mutableStateOf(false) }
                            LaunchedEffect(Unit) {
                                delay(PROBE_HINT_DELAY_MS)
                                showProbeHint = true
                            }
                            LoadingBox(
                                hint = if (showProbeHint) "正在连接服务器…" else null,
                            )
                        }
                        else -> AppScaffold(
                            startDestination = d,
                            sessionManager = deps.sessionManager,
                            playbackController = deps.playbackController,
                            serverReachability = deps.serverReachability,
                        )
                    }
                }
            }
        }
    }
}

/**
 * §13.1 起步路由决策——`MainActivity.decideStartDestination` 逐字口径移植：
 * serverUrl 空 → `onboarding`；`/auth/status` 8s 超时兜底+失败（服务不可达）
 * 落 `home`（离线态本地已下载内容可用，各屏 ScreenState.Error 自带重试）；
 * `setupRequired` → `login?setup=true`；authEnabled 未认证 → `login`；
 * 探针命中即 `applyStatus`（SessionManager.state 是 AppScaffold LOGGED_OUT
 * 收口与 PendingNavigation drain 门槛的真源）。
 *
 * serverUrl 首值读取走 common `StartServerUrlProbe`（5s 上限 + 上游抛错同走
 * null）——裸 `first()` 无超时无 catch 的原缺陷：DataStore 挂住即无界钉死
 * LoadingBox、上游抛错（CorruptionException/IOException）直通 produceState
 * 裸崩。null（探针失败）≠ 空串（未配置）：本地配置读不出时送 onboarding
 * 也写不进新配置，按探针失败同口径跳过 authStatus 直落 home 兜底。
 *
 * iOS 差异：无 `pendingNavigateTo` 起步改写——android 的通知 PI 冷启消费在
 * iOS 由 `PendingNavigation.dispatchTarget` 热路径一体覆盖（无 collector
 * → held 槽挂起，AppScaffold 订阅激活时过 `shouldDeliverPending` 会话门槛
 * drain 叠栈）；起步路由自身不做 PI 改写，无双导航。
 */
private suspend fun decideStartDestination(deps: IosShellDeps): Any {
    val configuredUrl = StartServerUrlProbe.read(deps.settings.serverUrl, SERVER_URL_WAIT_MS)
    if (configuredUrl != null && configuredUrl.isBlank()) return Routes.Onboarding
    val status = try {
        if (configuredUrl == null) {
            // 首值超时/上游抛错——跳过 authStatus 直落 home（android 同口径）
            null
        } else {
            withTimeoutOrNull(PROBE_TIMEOUT_MS) {
                apiCall(deps.json) { deps.api.authStatus() }.takeIf { it.code == 200 }?.data
            }
        }
    } catch (e: CancellationException) {
        throw e    // 协程取消不可吞——produceState 取消须传播
    } catch (e: Exception) {
        null
    }
    if (status != null) deps.sessionManager.applyStatus(status)
    return when {
        status == null -> Routes.Home
        status.setupRequired -> Routes.Login(setup = true)
        status.authEnabled && !status.authenticated -> Routes.Login()
        else -> Routes.Home
    }
}

/**
 * DI/壳装配失败降级屏（G1 品牌取证屏退役后的最小兜底）——钉 dark 同壳
 * 基准态；此屏展示即代表 Koin 图未建/壳依赖缺 bean，细节见 NSLog
 * 「iOS 壳装配失败」。
 */
@Composable
private fun IosBootErrorScreen(message: String?) {
    MeowSyncTheme(themeMode = "dark") {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(PixelColors.pxBg),
            contentAlignment = Alignment.Center,
        ) {
            PixelPanel(elevated = true) {
                Column(
                    modifier = Modifier.padding(horizontal = 28.dp, vertical = 22.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    PixelText(
                        "MEOWSYNC",
                        style = PixelTypography.display,
                        color = PixelColors.pxPrimary,
                    )
                    Spacer(Modifier.height(10.dp))
                    PixelText(
                        "启动装配失败",
                        style = PixelTypography.body,
                        color = PixelColors.pxError,
                    )
                    if (!message.isNullOrBlank()) {
                        Spacer(Modifier.height(6.dp))
                        PixelText(
                            message,
                            style = PixelTypography.caption,
                            color = PixelColors.pxTextDim,
                        )
                    }
                }
            }
        }
    }
}

private const val PROBE_TIMEOUT_MS = 8_000L
private const val PROBE_HINT_DELAY_MS = 2_500L

/** serverUrl 首值读取上限——超时按探针失败同口径落 home（≠ 未配置 onboarding） */
private const val SERVER_URL_WAIT_MS = 5_000L
