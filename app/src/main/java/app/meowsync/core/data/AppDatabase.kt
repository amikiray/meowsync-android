package app.meowsync.core.data

import androidx.room.Database
import androidx.room.RoomDatabase

/**
 * §7.1 `meowsync.db` version 1——六表：
 * synced_playlist / synced_kv / playlist_tombstone / queue_snapshot / downloads / sync_meta。
 */
@Database(
    entities = [
        SyncedPlaylistEntity::class,
        SyncedKvEntity::class,
        PlaylistTombstoneEntity::class,
        QueueSnapshotEntity::class,
        DownloadEntity::class,
        SyncMetaEntity::class,
    ],
    version = 1,
    exportSchema = false,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun syncedPlaylistDao(): SyncedPlaylistDao
    abstract fun syncedKvDao(): SyncedKvDao
    abstract fun playlistTombstoneDao(): PlaylistTombstoneDao
    abstract fun queueSnapshotDao(): QueueSnapshotDao
    abstract fun downloadDao(): DownloadDao
    abstract fun syncMetaDao(): SyncMetaDao

    companion object {
        const val NAME = "meowsync.db"
    }
}
