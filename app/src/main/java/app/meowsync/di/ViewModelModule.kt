package app.meowsync.di

import app.meowsync.feature.downloads.DownloadsViewModel
import app.meowsync.feature.history.HistoryViewModel
import app.meowsync.feature.home.HomeViewModel
import app.meowsync.feature.login.LoginViewModel
import app.meowsync.feature.onboarding.OnboardingViewModel
import app.meowsync.feature.player.LyricsViewModel
import app.meowsync.feature.player.PlayerViewModel
import app.meowsync.feature.player.QueueViewModel
import app.meowsync.feature.playlist.PlaylistViewModel
import app.meowsync.feature.search.SearchViewModel
import app.meowsync.feature.settings.SettingsViewModel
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
            )
        }
        viewModel {
            QueueViewModel(
                queueManager = get(),
                downloads = get(),
                serverUrlStore = get(),
                localCovers = get(),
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
        viewModel {
            PlaylistViewModel(
                savedStateHandle = get(),
                api = get(),
                music = get(),
                playlistCache = get(),
                sync = get(),
                downloads = get(),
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
            )
        }
    }
