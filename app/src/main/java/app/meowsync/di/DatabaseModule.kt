package app.meowsync.di

import android.content.Context
import android.content.SharedPreferences
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import app.meowsync.core.data.AppDatabase
import app.meowsync.core.data.ConnectivityManagerObserver
import app.meowsync.core.data.ConnectivityObserver
import app.meowsync.core.data.DownloadDao
import app.meowsync.core.data.KeyValueStore
import app.meowsync.core.data.PlaylistCacheRepository
import app.meowsync.core.data.PlaylistTombstoneDao
import app.meowsync.core.data.QueueSnapshotDao
import app.meowsync.core.data.RoomSyncStore
import app.meowsync.core.data.SettingsRepository
import app.meowsync.core.data.SyncApplier
import app.meowsync.core.data.SyncMetaDao
import app.meowsync.core.data.SyncStore
import app.meowsync.core.data.SyncedKvDao
import app.meowsync.core.data.SyncedPlaylistDao
import app.meowsync.core.data.buildAppDatabase
import app.meowsync.core.data.createSettingsDataStore
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton
import kotlinx.serialization.json.Json

/** U2 持久化层装配（§7）：Room / DataStore / 平台 KV */
@Module
@InstallIn(SingletonComponent::class)
object DatabaseModule {

    /**
     * Room KMP 化后（T3）：builder 工厂是平台 actual——Android 侧
     * `context.applicationContext` + `Room.databaseBuilder`（原配置逐字：
     * dbname/迁移链全保留，迁移注册收口在 `buildAppDatabase`）。
     */
    @Provides
    @Singleton
    fun appDatabase(@ApplicationContext context: Context): AppDatabase =
        buildAppDatabase(context.applicationContext)

    @Provides
    fun syncedPlaylistDao(db: AppDatabase): SyncedPlaylistDao = db.syncedPlaylistDao()

    @Provides
    fun syncedKvDao(db: AppDatabase): SyncedKvDao = db.syncedKvDao()

    @Provides
    fun playlistTombstoneDao(db: AppDatabase): PlaylistTombstoneDao = db.playlistTombstoneDao()

    @Provides
    fun queueSnapshotDao(db: AppDatabase): QueueSnapshotDao = db.queueSnapshotDao()

    @Provides
    fun downloadDao(db: AppDatabase): DownloadDao = db.downloadDao()

    @Provides
    fun syncMetaDao(db: AppDatabase): SyncMetaDao = db.syncMetaDao()

    @Provides
    @Singleton
    fun syncStore(db: AppDatabase): SyncStore = RoomSyncStore(db)

    /** §7.2 DataStore `settings`（PreferenceDataStoreFactory + 平台路径提供者；路径与原委托同位） */
    @Provides
    @Singleton
    fun settingsDataStore(@ApplicationContext context: Context): DataStore<Preferences> =
        createSettingsDataStore(context.applicationContext)

    /** 平台 KV（Android: `meowsync_prefs` SharedPreferences——AppModule 同文件实例） */
    @Provides
    @Singleton
    fun keyValueStore(prefs: SharedPreferences): KeyValueStore = KeyValueStore(prefs)

    // ── commonMain 化摘除 @Inject 后的显式装配（singleton 语义不变） ──

    @Provides
    @Singleton
    fun settingsRepository(
        dataStore: DataStore<Preferences>,
        kv: KeyValueStore,
    ): SettingsRepository = SettingsRepository(dataStore, kv)

    @Provides
    @Singleton
    fun syncApplier(): SyncApplier = SyncApplier()

    @Provides
    @Singleton
    fun playlistCacheRepository(
        playlistDao: SyncedPlaylistDao,
        kvDao: SyncedKvDao,
        json: Json,
    ): PlaylistCacheRepository = PlaylistCacheRepository(playlistDao, kvDao, json)

    @Provides
    @Singleton
    fun connectivityObserver(impl: ConnectivityManagerObserver): ConnectivityObserver = impl
}
