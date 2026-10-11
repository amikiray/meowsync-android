package meow.meowsync.didb

import androidx.room.ConstructedBy
import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.RoomDatabaseConstructor

/**
 * `meowsync.db` 形状的 KMP 复刻——六表：
 * synced_playlist / synced_kv / playlist_tombstone / queue_snapshot / downloads / sync_meta。
 * version=2 与 Android 侧现状对齐（v2 的 downloads +title/+artist 列已在实体中）。
 *
 * @ConstructedBy + expect RoomDatabaseConstructor 是 Room KMP 在非 Android 端的
 * 强制装配形态：无反射可用，impl 实例化走编译期生成的 actual constructor。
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
    version = 2,
    exportSchema = false,
)
@ConstructedBy(AppDatabaseConstructor::class)
abstract class AppDatabase : RoomDatabase() {
    abstract fun syncedPlaylistDao(): SyncedPlaylistDao
    abstract fun syncedKvDao(): SyncedKvDao
    abstract fun playlistTombstoneDao(): PlaylistTombstoneDao
    abstract fun queueSnapshotDao(): QueueSnapshotDao
    abstract fun downloadDao(): DownloadDao
    abstract fun syncMetaDao(): SyncMetaDao
    abstract fun schemaProbeDao(): SchemaProbeDao

    companion object {
        const val NAME = "meowsync.db"
    }
}

// actual 由各 target 的 Room KSP 任务生成。
@Suppress("KotlinNoActualForExpect")
expect object AppDatabaseConstructor : RoomDatabaseConstructor<AppDatabase> {
    override fun initialize(): AppDatabase
}
