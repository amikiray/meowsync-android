package io.github.aimkiray.meowsync.di

import android.content.SharedPreferences
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import io.github.aimkiray.meowsync.core.data.AppDatabase
import io.github.aimkiray.meowsync.core.data.ConnectivityManagerObserver
import io.github.aimkiray.meowsync.core.data.ConnectivityObserver
import io.github.aimkiray.meowsync.core.data.DownloadDao
import io.github.aimkiray.meowsync.core.data.KeyValueStore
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
import io.github.aimkiray.meowsync.core.data.buildAppDatabase
import io.github.aimkiray.meowsync.core.data.createSettingsDataStore
import io.github.aimkiray.meowsync.core.themepack.ThemePackStore
import io.github.aimkiray.meowsync.core.themepack.themePacksRoot
import io.github.aimkiray.meowsync.core.themepack.themePacksScratch
import kotlinx.serialization.json.Json
import okio.FileSystem
import org.koin.android.ext.koin.androidContext
import org.koin.dsl.bind
import org.koin.dsl.module

/** U2 持久化层装配（§7）：Room / DataStore / 平台 KV + data 域单体 */
val databaseModule =
    module {
        /**
         * Room KMP 化后（T3）：builder 工厂是平台 actual——Android 侧
         * `applicationContext` + `Room.databaseBuilder`（原配置逐字：
         * dbname/迁移链全保留，迁移注册收口在 `buildAppDatabase`）。
         */
        single<AppDatabase> { buildAppDatabase(androidContext().applicationContext) }

        // DAO 原属 unscoped @Provides（Room 内部缓存保同实例）→ factory 对位
        factory<SyncedPlaylistDao> { get<AppDatabase>().syncedPlaylistDao() }
        factory<SyncedKvDao> { get<AppDatabase>().syncedKvDao() }
        factory<PlaylistTombstoneDao> { get<AppDatabase>().playlistTombstoneDao() }
        factory<QueueSnapshotDao> { get<AppDatabase>().queueSnapshotDao() }
        factory<DownloadDao> { get<AppDatabase>().downloadDao() }
        factory<SyncMetaDao> { get<AppDatabase>().syncMetaDao() }

        single<SyncStore> { RoomSyncStore(get()) }

        /** §7.2 DataStore `settings`（PreferenceDataStoreFactory + 平台路径提供者；路径与原委托同位） */
        single<DataStore<Preferences>> {
            createSettingsDataStore(androidContext().applicationContext)
        }

        /** 平台 KV（Android: `meowsync_prefs` SharedPreferences——appModule 同文件实例） */
        single<KeyValueStore> { KeyValueStore(get()) }

        // ── commonMain 化摘除 @Inject 后的显式装配（singleton 语义不变） ──

        single { SettingsRepository(get<DataStore<Preferences>>(), get<KeyValueStore>()) }
        single { SyncApplier() }

        /** 主题包存取（themepack-A §5.2）：FileSystem.SYSTEM + filesDir/themes + cacheDir/themepack-scratch */
        single {
            ThemePackStore(
                FileSystem.SYSTEM,
                themePacksRoot(androidContext()),
                themePacksScratch(androidContext()),
            )
        }

        single {
            PlaylistCacheRepository(
                playlistDao = get(),
                kvDao = get(),
                json = get<Json>(),
            )
        }

        // ── data 域 @Singleton @Inject 构造器类（T5 Koin 收口，singleton 语义不变） ──

        single {
            SyncRepository(
                api = get(),
                store = get(),
                applier = get(),
                json = get(),
                connectivity = get(),
                appScope = get(applicationScopeQualifier),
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

        single { ConnectivityManagerObserver(androidContext()) } bind ConnectivityObserver::class
    }
