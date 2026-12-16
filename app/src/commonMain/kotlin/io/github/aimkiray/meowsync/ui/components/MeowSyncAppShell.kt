package io.github.aimkiray.meowsync.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import io.github.aimkiray.meowsync.core.data.SettingsRepository
import io.github.aimkiray.meowsync.core.download.DownloadedCoverIndex
import io.github.aimkiray.meowsync.core.network.MeowSyncApi
import io.github.aimkiray.meowsync.core.network.ServerReachability
import io.github.aimkiray.meowsync.core.network.ServerUrlProvider
import io.github.aimkiray.meowsync.core.network.SessionManager
import io.github.aimkiray.meowsync.core.network.apiCall
import io.github.aimkiray.meowsync.core.playback.PlaybackController
import io.github.aimkiray.meowsync.core.themepack.ThemePackStore
import io.github.aimkiray.meowsync.ui.ipod.StartupSurface
import io.github.aimkiray.meowsync.ui.ipod.startupSurface
import io.github.aimkiray.meowsync.ui.nav.Routes
import io.github.aimkiray.meowsync.ui.nav.StartServerUrlProbe
import io.github.aimkiray.meowsync.ui.pixel.PixelColors
import io.github.aimkiray.meowsync.ui.theme.LocalThemePackSource
import io.github.aimkiray.meowsync.ui.theme.MeowSyncTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json

/** 启动阶段 DataStore/换服恢复失败哨兵，供 Android/iOS 共享。 */
object StartupSettingsFailure

private const val STARTUP_PROBE_TIMEOUT_MS = 8_000L
private const val STARTUP_PROBE_HINT_DELAY_MS = 2_500L
private const val STARTUP_SERVER_URL_WAIT_MS = 5_000L

/**
 * §13.1 跨端统一启动路由决策：
 * - `serverUrl` 读取超时 → [StartupSettingsFailure]
 * - `serverUrl` 为空 → [Routes.Onboarding]
 * - `/auth/status` 8s 超时或异常（离线态）→ [Routes.Home]
 * - `setupRequired` → `Routes.Login(setup = true)`
 * - `authEnabled && !authenticated` → `Routes.Login()`
 * - 其余 → [Routes.Home]
 */
suspend fun decideStartDestination(
    settings: SettingsRepository,
    api: MeowSyncApi,
    json: Json,
    sessionManager: SessionManager,
): Any {
    val configuredUrl = StartServerUrlProbe.read(settings.serverUrl, STARTUP_SERVER_URL_WAIT_MS)
        ?: return StartupSettingsFailure
    if (configuredUrl.isBlank()) return Routes.Onboarding
    val status = try {
        withTimeoutOrNull(STARTUP_PROBE_TIMEOUT_MS) {
            apiCall(json) { api.authStatus() }.takeIf { it.code == 200 }?.data
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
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

/**
 * 跨端共享根壳：统一外观偏好订阅（含启动失败恢复后的 [appearanceRevision] 重订阅）、
 * `MeowSyncTheme` 装配、共享 CompositionLocal 注入与 `Loading / Failure / Scaffold` 三态切屏。
 */
@Composable
fun MeowSyncAppShell(
    settings: SettingsRepository,
    themePackStore: ThemePackStore,
    serverUrlProvider: ServerUrlProvider,
    downloadedCovers: DownloadedCoverIndex,
    sessionManager: SessionManager,
    playbackController: PlaybackController,
    serverReachability: ServerReachability,
    destination: Any?,
    appearanceRevision: Int,
    navigationGeneration: Int = 0,
    paintBacking: Boolean = false,
    onRetryStartup: () -> Unit,
    onImmersiveFullscreenChanged: (Boolean) -> Unit = {},
    extraLocals: @Composable (content: @Composable () -> Unit) -> Unit = { it() },
) {
    val themeMode by key(appearanceRevision) {
        settings.themeMode.collectAsState(initial = SettingsRepository.DEFAULT_THEME_MODE)
    }
    val themeId by key(appearanceRevision) {
        settings.themeId.collectAsState(initial = SettingsRepository.DEFAULT_THEME_ID)
    }
    val pixelScanlines by key(appearanceRevision) {
        settings.pixelScanlines.collectAsState(initial = SettingsRepository.DEFAULT_PIXEL_SCANLINES)
    }
    val pixelDither by key(appearanceRevision) {
        settings.pixelDither.collectAsState(initial = SettingsRepository.DEFAULT_PIXEL_DITHER)
    }
    val uiChrome by produceState<String?>(null, settings, appearanceRevision) {
        settings.uiChrome.collect { value = it }
    }
    val deviceColor by produceState<String?>(null, settings, appearanceRevision) {
        settings.deviceColor.collect { value = it }
    }
    val ipodFullscreen by produceState<Boolean?>(null, settings, appearanceRevision) {
        settings.ipodFullscreen.collect { value = it }
    }
    LaunchedEffect(uiChrome, ipodFullscreen) {
        val resolvedChrome = uiChrome ?: return@LaunchedEffect
        val resolvedFullscreen = ipodFullscreen ?: return@LaunchedEffect
        onImmersiveFullscreenChanged(
            resolvedChrome == SettingsRepository.UI_CHROME_IPOD && resolvedFullscreen,
        )
    }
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
                LocalServerUrlProvider provides serverUrlProvider,
                LocalDownloadedCovers provides downloadedCovers,
            ) {
                extraLocals {
                    val chromePrefsReady = uiChrome != null &&
                        deviceColor != null &&
                        ipodFullscreen != null
                    val containerModifier = if (paintBacking) {
                        Modifier.fillMaxSize().background(PixelColors.pxBg)
                    } else {
                        Modifier.fillMaxSize()
                    }
                    Box(containerModifier) {
                        when (startupSurface(destination, chromePrefsReady, StartupSettingsFailure)) {
                            StartupSurface.Loading -> {
                                var showProbeHint by remember { mutableStateOf(false) }
                                LaunchedEffect(Unit) {
                                    delay(STARTUP_PROBE_HINT_DELAY_MS)
                                    showProbeHint = true
                                }
                                LoadingBox(
                                    hint = if (showProbeHint) "正在连接服务器…" else null,
                                )
                            }
                            StartupSurface.Failure -> ErrorState(
                                "无法读取或恢复服务器设置",
                                onRetry = onRetryStartup,
                            )
                            StartupSurface.Scaffold -> key(navigationGeneration) {
                                AppScaffold(
                                    startDestination = destination!!,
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
}
