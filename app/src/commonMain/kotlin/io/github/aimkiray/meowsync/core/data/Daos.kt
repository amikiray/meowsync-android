package io.github.aimkiray.meowsync.core.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.immediateTransaction
import androidx.room.useWriterConnection
import kotlinx.coroutines.flow.Flow

/**
 * §7.1 DAO 面：常规 REPLACE upsert + Flow 查询。
 * 合并/LWW 决策全部在 SyncApplier（纯逻辑，JVM 可测），DAO 只留 CRUD；
 * SyncStore 是合并引擎对持久层的最小依赖口，单测用 fake 实现。
 */

@Dao
interface SyncedPlaylistDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: SyncedPlaylistEntity)

    @Query("SELECT * FROM synced_playlist WHERE playlistId = :id")
    suspend fun byId(id: String): SyncedPlaylistEntity?

    @Query("SELECT * FROM synced_playlist WHERE playlistId = :id")
    fun observeById(id: String): Flow<SyncedPlaylistEntity?>

    /** 存活集（未墓碑化）——lib:index 重建与 library tab 用 */
    @Query("SELECT * FROM synced_playlist WHERE deleted = 0 ORDER BY updatedAt DESC")
    fun observeAlive(): Flow<List<SyncedPlaylistEntity>>

    @Query("SELECT * FROM synced_playlist WHERE deleted = 0 ORDER BY updatedAt DESC")
    suspend fun alive(): List<SyncedPlaylistEntity>

    @Query("UPDATE synced_playlist SET localDirty = :dirty WHERE playlistId = :id")
    suspend fun setLocalDirty(id: String, dirty: Boolean)

    /** §12.3 推送面：全部 localDirty=1 待推歌单行（`playlist:<id>` put 回推通道） */
    @Query("SELECT * FROM synced_playlist WHERE localDirty = 1")
    suspend fun dirty(): List<SyncedPlaylistEntity>

    /**
     * §12.2 reset 自愈清表用：只清干净行——localDirty=1 的待推歌单
     * （本地未推 playlist 变更）跨 reset 留存，与 synced_kv.clearPristine 同口径
     */
    @Query("DELETE FROM synced_playlist WHERE localDirty = 0")
    suspend fun clearPristine()

    @Query("DELETE FROM synced_playlist WHERE playlistId = :id")
    suspend fun deleteById(id: String)

    @Query("DELETE FROM synced_playlist")
    suspend fun clear()
}

@Dao
interface SyncedKvDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: SyncedKvEntity)

    @Query("SELECT * FROM synced_kv WHERE `key` = :key")
    suspend fun get(key: String): SyncedKvEntity?

    @Query("SELECT * FROM synced_kv WHERE `key` = :key")
    fun observe(key: String): Flow<SyncedKvEntity?>

    @Query("UPDATE synced_kv SET localDirty = :dirty WHERE `key` = :key")
    suspend fun setLocalDirty(key: String, dirty: Boolean)

    /** §12.3 推送面：全部 localDirty=1 待推行（lib:index 与白名单 doc:* 共用一份查询） */
    @Query("SELECT * FROM synced_kv WHERE localDirty = 1")
    suspend fun dirty(): List<SyncedKvEntity>

    /**
     * §12.2 reset 自愈清表用：只清干净行——localDirty=1 的待推值
     * （lib:index 本地未推变更）跨 reset 留存，否则回推知识丢失
     */
    @Query("DELETE FROM synced_kv WHERE localDirty = 0")
    suspend fun clearPristine()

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

    @Query("UPDATE playlist_tombstone SET pushed = 1 WHERE playlistId = :id")
    suspend fun markPushed(id: String)

    @Query("DELETE FROM playlist_tombstone WHERE playlistId = :id")
    suspend fun deleteById(id: String)

    @Query("SELECT COUNT(*) FROM playlist_tombstone")
    suspend fun count(): Int

    @Query(
        "DELETE FROM playlist_tombstone WHERE playlistId IN (" +
            "SELECT playlistId FROM playlist_tombstone ORDER BY deletedAt ASC, playlistId ASC LIMIT :excess)",
    )
    suspend fun deleteOldest(excess: Int)

    @Query("DELETE FROM playlist_tombstone")
    suspend fun clear()

    /** §12.4 表有界 cap：超出挤最旧戳（与 Web PL_TOMB_CAP 同口径） */
    @Transaction
    suspend fun trimTo(cap: Int) {
        val excess = count() - cap
        if (excess > 0) deleteOldest(excess)
    }
}

@Dao
interface QueueSnapshotDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: QueueSnapshotEntity)

    @Query("SELECT * FROM queue_snapshot WHERE id = 1")
    suspend fun get(): QueueSnapshotEntity?

    /** §7.1 写路径事务收口：单快照恒 id=1 */
    @Transaction
    suspend fun save(json: String, updatedAt: Long) {
        upsert(QueueSnapshotEntity(id = 1, json = json, updatedAt = updatedAt))
    }

    @Query("DELETE FROM queue_snapshot")
    suspend fun clear()
}

@Dao
interface DownloadDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: DownloadEntity)

    @Query("SELECT * FROM downloads WHERE trackId = :trackId")
    suspend fun byTrackId(trackId: String): DownloadEntity?

    @Query("SELECT * FROM downloads WHERE trackId = :trackId AND state = 'COMPLETED'")
    suspend fun completed(trackId: String): DownloadEntity?

    /**
     * FIFO（updatedAt 升序）：QUEUED 取行由 pump `.firstOrNull` 摘头——
     * DESC 会让最新入队插队、老任务饿死；PAUSED/FAILED 调用方全量迭代无序要求
     */
    @Query("SELECT * FROM downloads WHERE state IN (:states) ORDER BY updatedAt ASC")
    suspend fun byState(states: List<DownloadState>): List<DownloadEntity>

    @Query("SELECT * FROM downloads ORDER BY updatedAt DESC")
    fun observeAll(): Flow<List<DownloadEntity>>

    @Query("SELECT * FROM downloads ORDER BY updatedAt DESC")
    suspend fun all(): List<DownloadEntity>

    /** 冷启动恢复：RUNNING 残留一律回 QUEUED（§11.4 recoverStaleStates） */
    @Query("UPDATE downloads SET state = 'QUEUED', updatedAt = :updatedAt WHERE state = 'RUNNING'")
    suspend fun recoverStaleRunning(updatedAt: Long)

    // ── 条件更新（§11.4 状态机 CAS 面）：WHERE 钉死前置状态，返回影响行数——
    // 0 = 行已被外部转移（pause/cancel/他 worker），调用方据此放弃落位 ──

    /** QUEUED→RUNNING 夺行：pump 摘头与 worker 起跑间的 pause/cancel 竞态收口 */
    @Query(
        "UPDATE downloads SET state = 'RUNNING', error = NULL, updatedAt = :now " +
            "WHERE trackId = :trackId AND state = 'QUEUED'",
    )
    suspend fun markRunningIfQueued(trackId: String, now: Long): Int

    /**
     * RUNNING 中进度落库：totalBytes 未知（null）时保留已学到的长度不清零。
     * **不 bump updatedAt**——它是 observeAll/all 的 DESC 排序键（下载管理
     * UI 行序），每 ~256KB/300ms 的进度写搅动会让并行 RUNNING 行每 tick
     * 换位闪烁；排序键只在真实状态迁移（enqueue/RUNNING/COMPLETED/
     * PAUSED/FAILED）时动。
     */
    @Query(
        "UPDATE downloads SET progress = :progress, bytes = :bytes, " +
            "totalBytes = COALESCE(:totalBytes, totalBytes) " +
            "WHERE trackId = :trackId AND state = 'RUNNING'",
    )
    suspend fun updateProgressIfRunning(
        trackId: String,
        progress: Float,
        bytes: Long,
        totalBytes: Long?,
    ): Int

    /** RUNNING→COMPLETED 收口：三件式路径 + 完成戳；totalBytes 缺省回退实收 bytes */
    @Query(
        "UPDATE downloads SET state = 'COMPLETED', progress = 1.0, filePath = :filePath, " +
            "coverPath = :coverPath, lyricsPath = :lyricsPath, bytes = :bytes, " +
            "totalBytes = COALESCE(:totalBytes, :bytes), downloadedAt = :now, updatedAt = :now " +
            "WHERE trackId = :trackId AND state = 'RUNNING'",
    )
    suspend fun completeIfRunning(
        trackId: String,
        filePath: String,
        coverPath: String?,
        lyricsPath: String?,
        bytes: Long,
        totalBytes: Long?,
        now: Long,
    ): Int

    /**
     * worker 失败记账：RUNNING→:state（FAILED 或断网 PAUSED）。
     * WHERE 只钉 RUNNING（D1 收窄——原含 QUEUED）：worker 对行的所有权
     * 声明止于 RUNNING（markRunningIfQueued CAS 夺行）；行已变 QUEUED
     * 必然是被 pause→resume 等外部路径转移过所有权，陈旧 worker 的迟到
     * 失败帧不得盖掉新排队（QUEUED 无合法写入目标）。
     */
    @Query(
        "UPDATE downloads SET state = :state, error = :error, updatedAt = :now " +
            "WHERE trackId = :trackId AND state = 'RUNNING'",
    )
    suspend fun failIfActive(trackId: String, state: DownloadState, error: String?, now: Long): Int

    /** 活跃态（QUEUED/RUNNING）→ PAUSED；COMPLETED/FAILED 行不被回拨 */
    @Query(
        "UPDATE downloads SET state = 'PAUSED', updatedAt = :now " +
            "WHERE trackId = :trackId AND state IN ('QUEUED', 'RUNNING')",
    )
    suspend fun pauseIfActive(trackId: String, now: Long): Int

    /**
     * 用户 pause 收口（D5）：worker 的断网 `PAUSED(NETWORK)` 可能先于用户
     * pause 落库——`error='NETWORK'` 残留会让 `onOnline` 把用户明确要停的
     * 行当断网自动暂停复活。PAUSED 行 error 域只产 null/NETWORK，条件
     * 清零无损；非 PAUSED/非 NETWORK 行 WHERE 不中。
     */
    @Query(
        "UPDATE downloads SET error = NULL " +
            "WHERE trackId = :trackId AND state = 'PAUSED' AND error = 'NETWORK'",
    )
    suspend fun clearNetworkErrorIfPaused(trackId: String): Int

    /**
     * COMPLETED 稳定态行补登副工件失败备注（D6）：条件写——行被外部删除
     * 时 0 命中不复活（替代旧「读-改-写」upsert，读与写之间 delete 可插队
     * 复活整行）。不 bump updatedAt（对齐旧 REPLACE 语义）。
     */
    @Query(
        "UPDATE downloads SET error = :error " +
            "WHERE trackId = :trackId AND state = 'COMPLETED'",
    )
    suspend fun noteErrorIfCompleted(trackId: String, error: String): Int

    /**
     * QUEUED/RUNNING 行补登 playlistId（S19）：歌单批量下载时先行入队的
     * 单曲原不漏登记，「已下载 x」徽标漏计。条件写仅填空位
     * （`playlistId IS NULL` 钉死），与 worker 条件写无竞；**不动
     * updatedAt**——QUEUED FIFO 序按 `updatedAt ASC` 排，bump 会把已
     * 排队行挤到队尾。
     */
    @Query(
        "UPDATE downloads SET playlistId = :playlistId " +
            "WHERE trackId = :trackId AND playlistId IS NULL " +
            "AND state IN ('QUEUED', 'RUNNING')",
    )
    suspend fun backfillPlaylistIdIfActive(trackId: String, playlistId: String): Int

    @Query("DELETE FROM downloads WHERE trackId = :trackId")
    suspend fun deleteById(trackId: String)

    @Query("DELETE FROM downloads")
    suspend fun clear()

    /**
     * 换服迁移（`TrackDownloadManager.purgeForServerSwitch`，S2-3）：
     * COMPLETED 行 `playlistId` 置空——srv_/lib_ 歌单编码属旧服域，留原值
     * 会把下载行错接到新服同编码歌单；内容寻址的音频工件跨服可用，行保留。
     */
    @Query("UPDATE downloads SET playlistId = NULL WHERE state = 'COMPLETED' AND playlistId IS NOT NULL")
    suspend fun clearCompletedPlaylistIds(): Int
}

@Dao
interface SyncMetaDao {
    @Query("SELECT value FROM sync_meta WHERE `key` = :key")
    suspend fun get(key: String): String?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun put(entity: SyncMetaEntity)

    @Query("DELETE FROM sync_meta WHERE `key` = :key")
    suspend fun delete(key: String)

    /**
     * 换服迁移（`ServerSwitchJanitor.migrate`，S1-2）：sync_meta 全键删——
     * since 水位与 lastPull/lastPush 戳全属旧服 seq 域，留存会让新服
     * 从旧水位续拉丢变更（区别于 reset 自愈的只删 since）。
     */
    @Query("DELETE FROM sync_meta")
    suspend fun clear()

    /** §12.2 since 水位线事务收口；非法存量（负数/非数字）按 0 兜底 */
    @Transaction
    suspend fun getSince(): Long = get(KEY_SINCE)?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L

    @Transaction
    suspend fun setSince(value: Long) {
        put(SyncMetaEntity(KEY_SINCE, value.coerceAtLeast(0L).toString()))
    }

    companion object {
        const val KEY_SINCE = "since"
        const val KEY_LAST_PULL_AT = "lastPullAt"
        const val KEY_LAST_PUSH_AT = "lastPushAt"
    }
}

/**
 * SyncApplier/SyncRepository 对持久层的最小依赖面。
 * RoomSyncStore 委托 DAO + db.withTransaction；单测用内存 fake。
 */
interface SyncStore {
    suspend fun <T> inTransaction(block: suspend () -> T): T

    suspend fun playlist(playlistId: String): SyncedPlaylistEntity?
    suspend fun upsertPlaylist(entity: SyncedPlaylistEntity)
    suspend fun deletePlaylistRow(playlistId: String)
    suspend fun alivePlaylists(): List<SyncedPlaylistEntity>
    /** localDirty=1 全部待推歌单行（`playlist:<id>` put 回推面） */
    suspend fun dirtyPlaylists(): List<SyncedPlaylistEntity>
    suspend fun setPlaylistDirty(playlistId: String, dirty: Boolean)

    suspend fun kv(key: String): SyncedKvEntity?
    suspend fun upsertKv(entity: SyncedKvEntity)
    suspend fun setKvDirty(key: String, dirty: Boolean)
    /** localDirty=1 全部待推 kv 行（lib:index + 白名单 doc:* 共用查询面） */
    suspend fun dirtyKvs(): List<SyncedKvEntity>

    suspend fun tombstone(playlistId: String): PlaylistTombstoneEntity?
    suspend fun putTombstone(entity: PlaylistTombstoneEntity)
    suspend fun dropTombstone(playlistId: String)
    suspend fun unpushedTombstones(): List<PlaylistTombstoneEntity>
    suspend fun markTombstonePushed(playlistId: String)
    suspend fun trimTombstones(cap: Int)

    suspend fun meta(key: String): String?
    suspend fun putMeta(key: String, value: String)
    suspend fun since(): Long
    suspend fun putSince(value: Long)

    /**
     * §12.2 reset=true 自愈：清 synced_playlist + synced_kv 干净行 + 水位归零。
     * **保留** `playlist_tombstone` 整表与两表 `localDirty=1` 行（Web plTomb/
     * 脏 playlist 跨 reset 留存同口径）——本端未推删除/变更不丢，
     * 防已删歌单借全量页复活、未推 put 知识被水位越顶清掉。
     */
    suspend fun clearSyncTables()
}

/** Room 持久层实现——DB 事务边界即合并原子性边界。 */
class RoomSyncStore(private val db: AppDatabase) : SyncStore {
    // Room KMP 口径：androidx.room.withTransaction（room-ktx/JVM 侧 API）的 common
    // 等价物 = useWriterConnection + immediateTransaction（官方迁移文档明示）。
    override suspend fun <T> inTransaction(block: suspend () -> T): T =
        db.useWriterConnection { it.immediateTransaction { block() } }

    override suspend fun playlist(playlistId: String): SyncedPlaylistEntity? =
        db.syncedPlaylistDao().byId(playlistId)

    override suspend fun upsertPlaylist(entity: SyncedPlaylistEntity) =
        db.syncedPlaylistDao().upsert(entity)

    override suspend fun deletePlaylistRow(playlistId: String) =
        db.syncedPlaylistDao().deleteById(playlistId)

    override suspend fun alivePlaylists(): List<SyncedPlaylistEntity> =
        db.syncedPlaylistDao().alive()

    override suspend fun dirtyPlaylists(): List<SyncedPlaylistEntity> =
        db.syncedPlaylistDao().dirty()

    override suspend fun setPlaylistDirty(playlistId: String, dirty: Boolean) =
        db.syncedPlaylistDao().setLocalDirty(playlistId, dirty)

    override suspend fun kv(key: String): SyncedKvEntity? =
        db.syncedKvDao().get(key)

    override suspend fun upsertKv(entity: SyncedKvEntity) =
        db.syncedKvDao().upsert(entity)

    override suspend fun setKvDirty(key: String, dirty: Boolean) =
        db.syncedKvDao().setLocalDirty(key, dirty)

    override suspend fun dirtyKvs(): List<SyncedKvEntity> = db.syncedKvDao().dirty()

    override suspend fun tombstone(playlistId: String): PlaylistTombstoneEntity? =
        db.playlistTombstoneDao().byId(playlistId)

    override suspend fun putTombstone(entity: PlaylistTombstoneEntity) =
        db.playlistTombstoneDao().upsert(entity)

    override suspend fun dropTombstone(playlistId: String) =
        db.playlistTombstoneDao().deleteById(playlistId)

    override suspend fun unpushedTombstones(): List<PlaylistTombstoneEntity> =
        db.playlistTombstoneDao().unpushed()

    override suspend fun markTombstonePushed(playlistId: String) =
        db.playlistTombstoneDao().markPushed(playlistId)

    override suspend fun trimTombstones(cap: Int) =
        db.playlistTombstoneDao().trimTo(cap)

    override suspend fun meta(key: String): String? =
        db.syncMetaDao().get(key)

    override suspend fun putMeta(key: String, value: String) =
        db.syncMetaDao().put(SyncMetaEntity(key, value))

    override suspend fun since(): Long = db.syncMetaDao().getSince()

    override suspend fun putSince(value: Long) = db.syncMetaDao().setSince(value)

    override suspend fun clearSyncTables() {
        // 只清干净行：localDirty=1 的未推 playlist 变更跨 reset 留存（kv 同口径）
        db.syncedPlaylistDao().clearPristine()
        db.syncedKvDao().clearPristine()
        // playlist_tombstone 不清：本端删除知识跨 reset 续推/防复活
        db.syncMetaDao().delete(SyncMetaDao.KEY_SINCE)
    }
}
