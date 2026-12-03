package io.github.aimkiray.meowsync.di

import io.github.aimkiray.meowsync.feature.downloads.DownloadsViewModel
import io.github.aimkiray.meowsync.feature.history.HistoryViewModel
import io.github.aimkiray.meowsync.feature.home.HomeViewModel
import io.github.aimkiray.meowsync.feature.login.LoginViewModel
import io.github.aimkiray.meowsync.feature.onboarding.OnboardingViewModel
import io.github.aimkiray.meowsync.feature.player.LyricsViewModel
import io.github.aimkiray.meowsync.feature.player.PlayerViewModel
import io.github.aimkiray.meowsync.feature.player.QueueViewModel
import io.github.aimkiray.meowsync.feature.player.SourcePickerViewModel
import io.github.aimkiray.meowsync.feature.playlist.PlaylistViewModel
import io.github.aimkiray.meowsync.feature.search.SearchViewModel
import io.github.aimkiray.meowsync.feature.settings.SettingsViewModel
import org.koin.core.module.dsl.viewModel
import org.koin.dsl.module

/**
 * U5+ 各屏 ViewModel 装配（原 @HiltViewModel 构造注入 → Koin `viewModel{}`）。
 * `SavedStateHandle` 由 koin-androidx 在 ViewModel 创建期注入参数链（`get()` 即取）。
 */
val viewModelModule =
    module {
        viewModel {
            DownloadsViewModel(
                downloadsManager = get(),
                settings = get(),
                trackRegistry = get(),
                playbackController = get(),
            )
        }
        viewModel {
            HistoryViewModel(
                playlistCache = get(),
                controller = get(),
                queueManager = get(),
                downloads = get(),
                settings = get(),
                json = get(),
                // 候选规格 B §E 一致性扩展：行 ⋮「添加到歌单」写口
                sync = get(),
            )
        }
        viewModel {
            HomeViewModel(
                api = get(),
                playlistCache = get(),
                tombstones = get(),
                sync = get(),
                downloads = get(),
                controller = get(),
                music = get(),
                settings = get(),
                json = get(),
                appScope = get(applicationScopeQualifier),
            )
        }
        viewModel {
            LoginViewModel(
                api = get(),
                sessionManager = get(),
                json = get(),
                settings = get(),
                savedStateHandle = get(),
            )
        }
        viewModel {
            OnboardingViewModel(
                pingRepository = get(),
                settings = get(),
                api = get(),
                sessionManager = get(),
                cookieJar = get(),
                janitor = get(),
                json = get(),
            )
        }
        viewModel {
            PlayerViewModel(
                controller = get(),
                queueManager = get(),
                settings = get(),
                downloads = get(),
                serverUrlStore = get(),
                localCovers = get(),
                // 候选规格 B §E：菜单「添加到歌单」picker 数据源 + 写口
                playlistCache = get(),
                sync = get(),
            )
        }
        viewModel {
            QueueViewModel(
                queueManager = get(),
                downloads = get(),
                serverUrlStore = get(),
                localCovers = get(),
                // 候选规格 B §E 一致性扩展：行 ⋮「添加到歌单」picker 数据源 + 写口
                playlistCache = get(),
                sync = get(),
            )
        }
        viewModel {
            LyricsViewModel(
                controller = get(),
                lyrics = get(),
                serverUrlStore = get(),
                settings = get(),
                appScope = get(applicationScopeQualifier),
                localCovers = get(),
            )
        }
        // unlock-manual §6.4：换源面板 VM——宿主屏各持实例（player/mini/queue
        // 三入口的 koinViewModel() 天然 per-entry，非全局单件）
        viewModel {
            SourcePickerViewModel(
                unlock = get(),
                resolver = get(),
                controller = get(),
                serverUrlStore = get(),
                api = get(),   // D7 直绑远端解析只读口（/unlock/resolve-media）
            )
        }
        viewModel {
            PlaylistViewModel(
                savedStateHandle = get(),
                api = get(),
                music = get(),
                playlistCache = get(),
                sync = get(),
                downloads = get(),
                // download-refresh §5.1：检查音源更新扫描器（appScope 单例）
                refresher = get(),
                controller = get(),
                queueManager = get(),
                settings = get(),
                json = get(),
                appScope = get(applicationScopeQualifier),
            )
        }
        viewModel {
            SearchViewModel(
                music = get(),
                controller = get(),
                queueManager = get(),
                downloads = get(),
                settings = get(),
                // 候选规格 B §E：行 ⋮「添加到歌单」picker 数据源 + 写口
                playlistCache = get(),
                sync = get(),
            )
        }
        viewModel {
            SettingsViewModel(
                settings = get(),
                api = get(),
                sessionManager = get(),
                pingRepository = get(),
                json = get(),
                appScope = get(applicationScopeQualifier),
                // themepack-A §5.5：Android 注入真 store（databaseModule 注册）；
                // iOS 同位接线（iosViewModelModule——iosDataModule 单件）
                themePackStore = get(),
            )
        }
    }
