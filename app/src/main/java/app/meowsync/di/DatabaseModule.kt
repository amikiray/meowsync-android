package app.meowsync.di

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.room.Room
import app.meowsync.core.data.AppDatabase
import app.meowsync.core.data.ConnectivityManagerObserver
import app.meowsync.core.data.ConnectivityObserver
import app.meowsync.core.data.DownloadDao
import app.meowsync.core.data.PlaylistTombstoneDao
import app.meowsync.core.data.QueueSnapshotDao
import app.meowsync.core.data.RoomSyncStore
import app.meowsync.core.data.SyncMetaDao
import app.meowsync.core.data.SyncedKvDao
import app.meowsync.core.data.SyncedPlaylistDao
import app.meowsync.core.data.SyncStore
import app.meowsync.core.data.settingsDataStore
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/** U2 持久化层装配（§7）：Room / DataStore */
@Module
@InstallIn(SingletonComponent::class)
object DatabaseModule {

    @Provides
    @Singleton
    fun appDatabase(@ApplicationContext context: Context): AppDatabase =
        Room.databaseBuilder(context, AppDatabase::class.java, AppDatabase.NAME)
            .addMigrations(AppDatabase.MIGRATION_1_2, AppDatabase.MIGRATION_2_3)
            .build()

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

    /** §7.2 DataStore `settings`（preferencesDataStore 委托实例） */
    @Provides
    @Singleton
    fun settingsDataStore(@ApplicationContext context: Context): DataStore<Preferences> =
        context.settingsDataStore

    @Provides
    @Singleton
    fun connectivityObserver(impl: ConnectivityManagerObserver): ConnectivityObserver = impl
}
