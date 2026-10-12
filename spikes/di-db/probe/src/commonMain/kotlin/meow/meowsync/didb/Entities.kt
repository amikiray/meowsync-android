package meow.meowsync.didb

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * S4 spike 六表——实体定义与 `app/.../core/data/Entities.kt` 逐字段对齐：
 * 表名、主键、字段名/类型/可空性、@ColumnInfo defaultValue 全部忠实照抄
 *（仅裁注释与 `DownloadStates` 常量对象——状态机常量非 schema 面，
 * Phase 1 随下载域整迁）。这是 Phase 1 持久层迁移的形状验收面。
 */

@Entity(tableName = "synced_playlist")
data class SyncedPlaylistEntity(
    @PrimaryKey val playlistId: String,
    val name: String,
    val coverImgUrl: String?,
    val trackCount: Int,
    val updatedAt: Long,
    val deleted: Boolean,
    val rawJson: String,
)

@Entity(tableName = "synced_kv")
data class SyncedKvEntity(
    @PrimaryKey val key: String,
    val valueJson: String?,
    val updatedAt: Long,
    val deleted: Boolean,
    val localDirty: Boolean = false,
)

@Entity(tableName = "playlist_tombstone")
data class PlaylistTombstoneEntity(
    @PrimaryKey val playlistId: String,
    val deletedAt: Long,
    val pushed: Boolean,
)

@Entity(tableName = "queue_snapshot")
data class QueueSnapshotEntity(
    @PrimaryKey val id: Int,
    val json: String,
    val updatedAt: Long,
)

@Entity(tableName = "downloads")
data class DownloadEntity(
    @PrimaryKey val trackId: String,
    val playlistId: String?,
    @ColumnInfo(defaultValue = "") val title: String = "",
    @ColumnInfo(defaultValue = "") val artist: String = "",
    val state: String,
    val progress: Float,
    val filePath: String?,
    val bytes: Long,
    val totalBytes: Long?,
    val coverPath: String?,
    val lyricsPath: String?,
    val downloadedAt: Long?,
    val error: String?,
    val updatedAt: Long,
)

@Entity(tableName = "sync_meta")
data class SyncMetaEntity(
    @PrimaryKey val key: String,
    val value: String,
)
