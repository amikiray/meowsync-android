package io.github.aimkiray.meowsync.core.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

/** §7.1 Room 实体——六表 DDL 逐字段按规格落地。 */

@Entity(tableName = "synced_playlist")
data class SyncedPlaylistEntity(
    @PrimaryKey val playlistId: String,        // key 去掉 "playlist:" 前缀后的 id
    val name: String,
    val coverImgUrl: String?,
    val trackCount: Int,
    val updatedAt: Long,                       // LWW 戳（value.updatedAt/行 seq 兜底）
    // 规格保留列（§7.1 DDL 字段）：当前恒 false——墓碑事实由 playlist_tombstone
    // 表承载，行一删即物理移除；本列仅为与规格表形对齐，勿以它为删判据
    val deleted: Boolean,
    val rawJson: String,                       // value 原文——渲染层再展开 tracks
    // v5 新增（MIGRATION_4_5）：本地改过待推——`playlist:<id>` put 回推面脏位，
    // 与 synced_kv.localDirty 完全同构语义（appendTrackToPlaylist/本地赢标脏置位，
    // 推送 applied/远端赢清位）
    @ColumnInfo(defaultValue = "0") val localDirty: Boolean = false,
)

@Entity(tableName = "synced_kv")
data class SyncedKvEntity(
    @PrimaryKey val key: String,               // 完整 key 原文：doc:xxx / lib:index
    val valueJson: String?,                    // 墓碑行恒 null（deleted=1）
    val updatedAt: Long,
    val deleted: Boolean,
    val localDirty: Boolean = false,           // 本地改过待推——lib:index 与 PUSHABLE_DOC_KEYS 内 doc 键用
)

@Entity(tableName = "playlist_tombstone")
data class PlaylistTombstoneEntity(
    @PrimaryKey val playlistId: String,
    val deletedAt: Long,
    val pushed: Boolean,
)

@Entity(tableName = "queue_snapshot")
data class QueueSnapshotEntity(
    @PrimaryKey val id: Int,                   // 恒 1（单快照）
    val json: String,
    val updatedAt: Long,
)

@Entity(tableName = "downloads")
data class DownloadEntity(
    @PrimaryKey val trackId: String,
    val playlistId: String?,                   // 发起下载的歌单上下文（可为 null）
    // v2 新增（MIGRATION_1_2）：曲名/艺人快照——下载屏渲染在行级自足，
    // 不依赖进程内 trackRefs（冷启后仍有据可渲）
    @ColumnInfo(defaultValue = "") val title: String = "",
    @ColumnInfo(defaultValue = "") val artist: String = "",
    // v3 新增（MIGRATION_2_3）：曲长快照（ms）——playDownloaded 桩补水与行展示
    // 回退链用；存量行迁移补 0 → 回退 registry/0 同 v2 空串口径
    @ColumnInfo(defaultValue = "0") val durationMs: Long = 0,
    // v4 新增（MIGRATION_3_4，R1-F-01）：整 Track 序列化快照——下载凭据
    // （neteaseId/qq.mid/mediaMid/bilibili.bvid+page/youtube.videoId/file 元
    // 数据/标题艺人曲长等解析+副工件全量依赖）随重排队写落库；进程重启
    // 或 FAILED 终态清凭据后 worker 摘头经此回填 trackRefs，恢复续跑行
    // track!=null 走完整解析（对齐试听侧队列快照恢复完整 Track 口径）。
    // 可空：存量行/直建行无凭据 → null，按 id 前缀解析兜底（旧行为）
    val trackJson: String? = null,
    val state: DownloadState,                  // §11.4 词表密封枚举（列仍 TEXT——codec 见 DownloadStateConverters）
    val progress: Float,                       // 0..1
    val filePath: String?,                     // 音频工件相对路径
    val bytes: Long,                           // 已落盘字节
    val totalBytes: Long?,                     // 预期字节（Content-Length 可得时）
    val coverPath: String?,
    val lyricsPath: String?,
    val downloadedAt: Long?,                   // 完成时刻
    val error: String?,                        // 最近失败原因
    val updatedAt: Long,
)

@Entity(tableName = "sync_meta")
data class SyncMetaEntity(
    @PrimaryKey val key: String,
    val value: String,
)                            // "since"/"lastPullAt"/"lastPushAt"

// §11.4 downloads.state 词表/迁移表/正交字段不变量 → DownloadState.kt
//（密封枚举 + wire codec；CANCELLED 幽灵态已自词表移除）
