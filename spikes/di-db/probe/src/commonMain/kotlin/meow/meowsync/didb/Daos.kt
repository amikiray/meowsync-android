package meow.meowsync.didb

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query

/**
 * S4 spike 最小 DAO 面：六表各留 upsert + 主键查 + 清表，验证 KSP 对全部
 * 实体的 Kotlin codegen；`synced_kv`/`sync_meta` 的 `key` 列保留反引号转义
 *（key 为 SQL 关键字，与 Android 侧同写法）。
 * SchemaProbeDao 直查 sqlite_master —— 建表取证的一手来源。
 */

@Dao
interface SyncedPlaylistDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: SyncedPlaylistEntity)

    @Query("SELECT * FROM synced_playlist WHERE playlistId = :id")
    suspend fun byId(id: String): SyncedPlaylistEntity?

    @Query("SELECT * FROM synced_playlist WHERE deleted = 0 ORDER BY updatedAt DESC")
    suspend fun alive(): List<SyncedPlaylistEntity>

    @Query("DELETE FROM synced_playlist")
    suspend fun clear()
}

@Dao
interface SyncedKvDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: SyncedKvEntity)

    @Query("SELECT * FROM synced_kv WHERE `key` = :key")
    suspend fun get(key: String): SyncedKvEntity?

    @Query("DELETE FROM synced_kv")
    suspend fun clear()
}

@Dao
interface PlaylistTombstoneDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: PlaylistTombstoneEntity)

    @Query("SELECT * FROM playlist_tombstone WHERE playlistId = :id")
    suspend fun byId(id: String): PlaylistTombstoneEntity?

    @Query("SELECT * FROM playlist_tombstone WHERE pushed = 0")
    suspend fun unpushed(): List<PlaylistTombstoneEntity>

    @Query("DELETE FROM playlist_tombstone")
    suspend fun clear()
}

@Dao
interface QueueSnapshotDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: QueueSnapshotEntity)

    @Query("SELECT * FROM queue_snapshot WHERE id = 1")
    suspend fun get(): QueueSnapshotEntity?

    @Query("DELETE FROM queue_snapshot")
    suspend fun clear()
}

@Dao
interface DownloadDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: DownloadEntity)

    @Query("SELECT * FROM downloads WHERE trackId = :trackId")
    suspend fun byTrackId(trackId: String): DownloadEntity?

    @Query("SELECT * FROM downloads WHERE state IN (:states) ORDER BY updatedAt ASC")
    suspend fun byState(states: List<String>): List<DownloadEntity>

    @Query("DELETE FROM downloads")
    suspend fun clear()
}

@Dao
interface SyncMetaDao {
    @Query("SELECT value FROM sync_meta WHERE `key` = :key")
    suspend fun get(key: String): String?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun put(entity: SyncMetaEntity)

    @Query("DELETE FROM sync_meta")
    suspend fun clear()
}

/** 建表取证：sqlite_master 直查表名与 CREATE TABLE 原文。 */
@Dao
interface SchemaProbeDao {
    @Query("SELECT name FROM sqlite_master WHERE type = 'table' ORDER BY name")
    suspend fun tableNames(): List<String>

    @Query("SELECT sql FROM sqlite_master WHERE type = 'table' AND name = :name")
    suspend fun tableSql(name: String): String?
}
