package app.meowsync.core.data

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * `meowsync.db` ——六表：
 * synced_playlist / synced_kv / playlist_tombstone / queue_snapshot / downloads / sync_meta。
 *
 * v1（§7.1 初版）→ v2：downloads +title/+artist 展示快照列；
 * v2 → v3：downloads +durationMs 曲长快照（ms，DEF-02/05 桩补水源）。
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
    version = 3,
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

        /** v1→v2：downloads 增 title/artist TEXT NOT NULL DEFAULT ''（存量行补空串） */
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE downloads ADD COLUMN title TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE downloads ADD COLUMN artist TEXT NOT NULL DEFAULT ''")
            }
        }

        /** v2→v3：downloads 增 durationMs INTEGER NOT NULL DEFAULT 0（存量行补 0 → 显示回退链） */
        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE downloads ADD COLUMN durationMs INTEGER NOT NULL DEFAULT 0")
            }
        }
    }
}
