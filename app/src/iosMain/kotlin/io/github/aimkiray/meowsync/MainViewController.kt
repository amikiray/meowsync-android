package io.github.aimkiray.meowsync

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.ComposeUIViewController
import io.github.aimkiray.meowsync.core.data.PendingServerSwitchResumer
import io.github.aimkiray.meowsync.core.data.SettingsRepository
import io.github.aimkiray.meowsync.core.download.DownloadedCoverIndex
import io.github.aimkiray.meowsync.core.network.MeowSyncApi
import io.github.aimkiray.meowsync.core.network.ServerReachability
import io.github.aimkiray.meowsync.core.network.ServerUrlProvider
import io.github.aimkiray.meowsync.core.network.SessionManager
import io.github.aimkiray.meowsync.core.util.iosNsLog
import io.github.aimkiray.meowsync.core.playback.IosPlaybackHost
import io.github.aimkiray.meowsync.core.playback.IosQueuePlayer
import io.github.aimkiray.meowsync.core.playback.PlaybackController
import io.github.aimkiray.meowsync.core.themepack.ThemePackStore
import io.github.aimkiray.meowsync.di.startIosKoin
import io.github.aimkiray.meowsync.ui.components.MeowSyncAppShell
import io.github.aimkiray.meowsync.ui.components.StartupSettingsFailure
import io.github.aimkiray.meowsync.ui.components.decideStartDestination
import io.github.aimkiray.meowsync.ui.pixel.PixelColors
import io.github.aimkiray.meowsync.ui.pixel.PixelPanel
import io.github.aimkiray.meowsync.ui.pixel.PixelText
import io.github.aimkiray.meowsync.ui.pixel.PixelTypography
import io.github.aimkiray.meowsync.ui.theme.IosStatusBarAppearance
import io.github.aimkiray.meowsync.ui.theme.MeowSyncTheme
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import org.koin.core.Koin
import platform.UIKit.UIViewController

/**
 * iOS 顶层根容器工厂——供 SwiftUI `UIViewControllerRepresentable` 调用。
 * 委托跨端共享 `MeowSyncAppShell` 与 `decideStartDestination`。
 */
fun MainViewController(): UIViewController {
    var bootError: String? = null
    val deps = runCatching {
        val koin = startIosKoin()
        val host = koin.get<IosPlaybackHost>()
        if (host.player == null) host.attachPlayer(koin.get<IosQueuePlayer>())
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
    val pendingServerSwitchResumer: PendingServerSwitchResumer = koin.get()
}

@Composable
private fun IosAppRoot(deps: IosShellDeps) {
    var appearanceRevision by remember(deps) { mutableIntStateOf(0) }
    var startupAttempt by remember(deps) { mutableIntStateOf(0) }
    var hadFailure by remember(deps) { mutableIntStateOf(0) }

    DisposableEffect(Unit) {
        onDispose { IosStatusBarAppearance.updateFullscreen(false) }
    }

    val dest by produceState<Any?>(initialValue = null, deps, startupAttempt) {
        value = null
        try {
            deps.pendingServerSwitchResumer.resumePendingServerSwitch()
            // 仅在从启动失败恢复时递增 appearanceRevision，避免正常冷启二次读盘
            if (hadFailure > 0) {
                hadFailure = 0
                appearanceRevision++
            }
            val decided = decideStartDestination(deps.settings, deps.api, deps.json, deps.sessionManager)
            if (decided === StartupSettingsFailure) hadFailure++
            value = decided
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            hadFailure++
            value = StartupSettingsFailure
        }
    }

    MeowSyncAppShell(
        settings = deps.settings,
        themePackStore = deps.themePackStore,
        serverUrlProvider = deps.serverUrlProvider,
        downloadedCovers = deps.downloadedCovers,
        sessionManager = deps.sessionManager,
        playbackController = deps.playbackController,
        serverReachability = deps.serverReachability,
        destination = dest,
        appearanceRevision = appearanceRevision,
        paintBacking = true,
        onRetryStartup = { startupAttempt++ },
        onImmersiveFullscreenChanged = IosStatusBarAppearance::updateFullscreen,
    )
}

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
