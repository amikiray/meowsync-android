package io.github.aimkiray.meowsync.di

import io.github.aimkiray.meowsync.core.data.AppDatabase
import io.github.aimkiray.meowsync.core.data.ConnectivityObserver
import io.github.aimkiray.meowsync.core.data.DownloadDao
import io.github.aimkiray.meowsync.core.data.LocalFileLocator
import io.github.aimkiray.meowsync.core.data.PendingServerSwitchResumer
import io.github.aimkiray.meowsync.core.data.PlayHistoryWriter
import io.github.aimkiray.meowsync.core.data.PlaylistCacheRepository
import io.github.aimkiray.meowsync.core.data.PlaylistTombstoneDao
import io.github.aimkiray.meowsync.core.data.QueueSnapshotDao
import io.github.aimkiray.meowsync.core.data.RoomSyncStore
import io.github.aimkiray.meowsync.core.data.ServerSwitchJanitor
import io.github.aimkiray.meowsync.core.data.SettingsRepository
import io.github.aimkiray.meowsync.core.data.SyncApplier
import io.github.aimkiray.meowsync.core.data.SyncMetaDao
import io.github.aimkiray.meowsync.core.data.SyncRepository
import io.github.aimkiray.meowsync.core.data.SyncStore
import io.github.aimkiray.meowsync.core.data.SyncedKvDao
import io.github.aimkiray.meowsync.core.data.SyncedPlaylistDao
import io.github.aimkiray.meowsync.core.download.ApiDownloadPlanResolver
import io.github.aimkiray.meowsync.core.download.DownloadPlanResolver
import io.github.aimkiray.meowsync.core.download.DownloadRefreshScanner
import io.github.aimkiray.meowsync.core.download.DownloadedCoverIndex
import io.github.aimkiray.meowsync.core.download.TrackDownloadManager
import io.github.aimkiray.meowsync.core.lyrics.LyricsRepository
import io.github.aimkiray.meowsync.core.network.CookieStore
import io.github.aimkiray.meowsync.core.network.KtorMeowSyncApi
import io.github.aimkiray.meowsync.core.network.MeowSyncApi
import io.github.aimkiray.meowsync.core.network.MusicRepository
import io.github.aimkiray.meowsync.core.network.ServerReachability
import io.github.aimkiray.meowsync.core.network.SessionCookieJar
import io.github.aimkiray.meowsync.core.network.SessionCookies
import io.github.aimkiray.meowsync.core.network.SessionManager
import io.github.aimkiray.meowsync.core.playback.PlayingTrackCoverHydrator
import io.github.aimkiray.meowsync.core.playback.QueueManager
import io.github.aimkiray.meowsync.core.playback.ServerArtifactProber
import io.github.aimkiray.meowsync.core.playback.StreamUrlResolver
import io.github.aimkiray.meowsync.core.playback.TrackRegistry
import io.github.aimkiray.meowsync.core.unlock.UnlockRepository
import io.github.aimkiray.meowsync.core.util.AppForegroundState
import io.github.aimkiray.meowsync.core.util.JsonUtil
import io.github.aimkiray.meowsync.core.util.platformIoDispatcher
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
import kotlin.time.Clock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.serialization.json.Json
import org.koin.core.Koin
import org.koin.core.module.Module
import org.koin.core.module.dsl.viewModel
import org.koin.core.qualifier.named
import org.koin.dsl.bind
import org.koin.dsl.module

/** 应用级协程作用域限定符（Android 与 iOS 共享） */
val applicationScopeQualifier = named("ApplicationScope")

private fun wallClockMillis(): Long = Clock.System.now().toEpochMilliseconds()

/** 跨端共享网络核心绑定（被 commonCoreModule 与平台 networkModule 复用，Koin 自动去重） */
val commonNetworkModule: Module =
    module {
        single { SessionCookies(get<CookieStore>(), ::wallClockMillis, initiallyReady = false) }
        single<MeowSyncApi> { KtorMeowSyncApi(get()) }
        single { SessionManager(get()) }
        factory { MusicRepository(get(), get()) }
        single {
            ServerReachability(
                pingRepository = { get() },
                serverUrlProvider = get(),
                connectivity = get(),
                scope = get(applicationScopeQualifier),
                isForeground = get<AppForegroundState>().isForeground,
                serverUrlChanges = get<SettingsRepository>().serverUrl,
            )
        }
    }

/**
 * 跨端共享核心 DI 图：DAO / 同步 / 换服 / 网络核心 / 播放核心 / 歌词 / 换源 / 下载引擎。
 * 平台侧模块仅提供宿主依赖（AppDatabase、DataStore、KeyValueStore、ThemePackStore、
 * ConnectivityObserver、HttpClient、PingRepository、PlaybackController、DownloadTransport 等）。
 */
val commonCoreModule: Module =
    module {
        includes(commonNetworkModule)
        single { AppForegroundState(initialForeground = false) }
        single<Json> { JsonUtil.json }

        single<CoroutineScope>(applicationScopeQualifier) {
            CoroutineScope(SupervisorJob() + Dispatchers.Default)
        }

        // DAO（Room 内部缓存保同实例）
        factory<SyncedPlaylistDao> { get<AppDatabase>().syncedPlaylistDao() }
        factory<SyncedKvDao> { get<AppDatabase>().syncedKvDao() }
        factory<PlaylistTombstoneDao> { get<AppDatabase>().playlistTombstoneDao() }
        factory<QueueSnapshotDao> { get<AppDatabase>().queueSnapshotDao() }
        factory<DownloadDao> { get<AppDatabase>().downloadDao() }
        factory<SyncMetaDao> { get<AppDatabase>().syncMetaDao() }

        single<SyncStore> { RoomSyncStore(get()) }
        single { SyncApplier() }

        single {
            PlaylistCacheRepository(
                playlistDao = get(),
                kvDao = get(),
                json = get<Json>(),
            )
        }

        single {
            SyncRepository(
                api = get(),
                store = get(),
                applier = get(),
                json = get(),
                connectivity = get(),
                appScope = get(applicationScopeQualifier),
                isForeground = get<AppForegroundState>().isForeground,
            )
        }

        single {
            PlayHistoryWriter(
                queueManager = get(),
                sync = get(),
                store = get(),
                json = get(),
                appScope = get(applicationScopeQualifier),
            )
        }

        single {
            ServerSwitchJanitor(
                settings = get(),
                syncRepository = get(),
                syncedPlaylistDao = get(),
                syncedKvDao = get(),
                playlistTombstoneDao = get(),
                syncMetaDao = get(),
                queueSnapshotDao = get(),
                queueManager = get(),
                downloadManager = get(),
                lyricsRepository = get(),
                sessionManager = get(),
            )
        }

        single {
            PendingServerSwitchResumer(
                settings = get(),
                janitor = get(),
                cookieJar = get(),
            )
        }

        // 播放 / 歌词 / 换源核心
        single { TrackRegistry() }
        single {
            QueueManager(
                snapshotDao = get(),
                json = get(),
                registry = get(),
                settings = get(),
                scope = get(applicationScopeQualifier),
            )
        }
        single {
            ServerArtifactProber(
                api = get(),
                bindings = get<UnlockRepository>(),
                serverUrlProvider = get(),
                settings = get(),
                clock = ::wallClockMillis,
                logger = get(),
            )
        }
        single {
            StreamUrlResolver(
                music = get(),
                downloads = get(),
                settings = get(),
                connectivity = get(),
                registry = get(),
                baseUrlStore = get(),
                prober = get(),
            )
        }
        single {
            PlayingTrackCoverHydrator(
                queueManager = get(),
                music = get(),
                connectivity = get(),
                appScope = get(applicationScopeQualifier),
                localCovers = get(),
            )
        }
        single {
            LyricsRepository(
                api = get(),
                music = get(),
                downloads = get(),
                json = get(),
                isServerReachable = {
                    get<ServerReachability>().reachable.value &&
                        get<ConnectivityObserver>().isOnlineNow()
                },
            )
        }
        single { UnlockRepository(api = get(), json = get()) }

        // 下载核心
        single {
            TrackDownloadManager(
                dao = get(),
                transport = get(),
                planResolver = get(),
                layout = get(),
                settings = get(),
                connectivity = get(),
                serviceController = get(),
                networkSignal = get(),
                scope = get(applicationScopeQualifier),
                workerDispatcher = platformIoDispatcher,
                clock = ::wallClockMillis,
                readyCredentialGeneration = get<SessionCookies>().readyCredentialGeneration,
                wakeLock = get(),
                logger = get(),
                artifactProber = get(),
                bindingEvents = get<UnlockRepository>().bindingEvents,
                ioDispatcher = platformIoDispatcher,
            ).also { mgr ->
                mgr.onServerSwitchPurge = { get<DownloadRefreshScanner>().cancel() }
            }
        } bind LocalFileLocator::class

        single {
            DownloadRefreshScanner(
                probe = get<UnlockRepository>(),
                downloads = get(),
                scope = get(applicationScopeQualifier),
                clock = ::wallClockMillis,
                logger = get(),
            )
        }

        single {
            get<TrackDownloadManager>().let { mgr ->
                DownloadedCoverIndex(
                    locator = mgr,
                    rows = mgr.downloads,
                    appScope = get(applicationScopeQualifier),
                )
            }
        }

        single { ApiDownloadPlanResolver(get(), get(), get(), get(), get(), get()) } bind DownloadPlanResolver::class
    }

/** 跨端共享全 12 屏 ViewModel 装配（Android 与 iOS 共用单源） */
val commonViewModelModule: Module =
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
                isForeground = get<AppForegroundState>().isForeground,
            )
        }
        viewModel {
            SourcePickerViewModel(
                unlock = get(),
                resolver = get(),
                controller = get(),
                serverUrlStore = get(),
                api = get(),
                appScope = get(applicationScopeQualifier),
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
                themePackStore = get(),
            )
        }
    }

/**
 * 跨端共享冷启预热：按依赖序拉起 SessionCookieJar → ServerReachability → SyncRepository →
 * PlayHistoryWriter → DownloadedCoverIndex → PlayingTrackCoverHydrator（均内部幂等）。
 * 返回 `SyncRepository?` 供宿主挂接回前台事件。
 */
fun warmUpCommonRuntime(
    koin: Koin,
    onStepFailure: (step: String, error: Throwable) -> Unit = { _, _ -> },
): SyncRepository? {
    runCatching { koin.get<SessionCookieJar>() }
        .onFailure { onStepFailure("SessionCookieJar", it) }
    runCatching { koin.get<ServerReachability>() }
        .onFailure { onStepFailure("ServerReachability", it) }
    val syncRepository = runCatching { koin.get<SyncRepository>() }
        .onFailure { onStepFailure("SyncRepository", it) }
        .getOrNull()
    runCatching { syncRepository?.start() }
        .onFailure { onStepFailure("SyncRepository.start", it) }
    runCatching { koin.get<PlayHistoryWriter>().start() }
        .onFailure { onStepFailure("PlayHistoryWriter.start", it) }
    // S8 本地封面索引须先于 PlayingTrackCoverHydrator 启动
    runCatching { koin.get<DownloadedCoverIndex>().start() }
        .onFailure { onStepFailure("DownloadedCoverIndex.start", it) }
    runCatching { koin.get<PlayingTrackCoverHydrator>().start() }
        .onFailure { onStepFailure("PlayingTrackCoverHydrator.start", it) }
    return syncRepository
}
