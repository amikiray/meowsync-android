package io.github.aimkiray.meowsync.core.data

import androidx.room.ConstructedBy
import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.RoomDatabaseConstructor
import androidx.room.TypeConverters
import androidx.room.migration.Migration
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL

/**
 * `meowsync.db` ——六表：
 * synced_playlist / synced_kv / playlist_tombstone / queue_snapshot / downloads / sync_meta。
 *
 * v1（§7.1 初版）→ v2：downloads +title/+artist 展示快照列；
 * v2 → v3：downloads +durationMs 曲长快照（ms，DEF-02/05 桩补水源）；
 * v3 → v4：downloads +trackJson Track 凭据快照列（R1-F-01 恢复续跑凭据回填）；
 * v4 → v5：synced_playlist +localDirty 脏位列（`playlist:<id>` put 回推面，§12.3）。
 *
 * Room KMP：`@ConstructedBy` + expect `RoomDatabaseConstructor` 是非 Android 端的
 * 强制装配形态（无反射，impl 实例化走编译期生成的 actual constructor）；
 * `Migration.migrate` 在 common API 中收 `SQLiteConnection`（androidx.sqlite 2.5.x
 * KMP 接口），Android 侧旧 `SupportSQLiteDatabase` 重载由运行时桥转调，SQL 原文不变。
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
    version = 5,
    exportSchema = false,
)
// downloads.state 枚举密封的列面 codec（列仍 TEXT，schema 不变）
@TypeConverters(DownloadStateConverters::class)
@ConstructedBy(AppDatabaseConstructor::class)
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
            override fun migrate(connection: SQLiteConnection) {
                connection.execSQL("ALTER TABLE downloads ADD COLUMN title TEXT NOT NULL DEFAULT ''")
                connection.execSQL("ALTER TABLE downloads ADD COLUMN artist TEXT NOT NULL DEFAULT ''")
            }
        }

        /** v2→v3：downloads 增 durationMs INTEGER NOT NULL DEFAULT 0（存量行补 0 → 显示回退链） */
        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(connection: SQLiteConnection) {
                connection.execSQL("ALTER TABLE downloads ADD COLUMN durationMs INTEGER NOT NULL DEFAULT 0")
            }
        }

        /**
         * v3→v4：downloads 增 `trackJson TEXT`（R1-F-01 凭据持久化列）——
         * 可空无默认：存量行 NULL = 无凭据快照，按 id 前缀解析兜底（与
         * 纯内存 trackRefs 缺席同口径，无行为回退）。
         */
        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(connection: SQLiteConnection) {
                connection.execSQL("ALTER TABLE downloads ADD COLUMN trackJson TEXT")
            }
        }

        /**
         * v4→v5：synced_playlist 增 `localDirty INTEGER NOT NULL DEFAULT 0`——
         * `playlist:<id>` put 回推面脏位（§12.3，与 synced_kv.localDirty 同构
         * 模型：本地改过待推，applied/远端赢清位）。存量行补 0=未推待办无。
         */
        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(connection: SQLiteConnection) {
                connection.execSQL(
                    "ALTER TABLE synced_playlist ADD COLUMN localDirty INTEGER NOT NULL DEFAULT 0",
                )
            }
        }
    }
}

// actual 由各 target 的 Room KSP 任务生成（kspAndroid / kspIosArm64 / kspIosSimulatorArm64）。
@Suppress("KotlinNoActualForExpect")
expect object AppDatabaseConstructor : RoomDatabaseConstructor<AppDatabase> {
    override fun initialize(): AppDatabase
}

/**
 * 各端 `RoomDatabase.Builder` 工厂：
 * - androidMain：`context` 须传 `Context`（内部取 `applicationContext`），
 *   走 `Room.databaseBuilder` + `BundledSQLiteDriver`——不再用 framework
 *   `SQLiteConnectionPool`：该池在启动并发负载下存在 waiter 饥饿缺陷
 *   （suspend DAO 写静默挂死），切 bundled 驱动绕开（两端同栈，KMP 口径一致）；
 * - iosMain：`context` 忽略，DB 落 `NSDocumentDirectory/<NAME>`，BundledSQLiteDriver。
 *
 * 只出裸 builder——迁移链由 [buildAppDatabase] 统一注册（两端同构，schema 唯一事实源
 * 在 [AppDatabase] companion）。
 */
internal expect fun appDatabaseBuilder(context: Any? = null): RoomDatabase.Builder<AppDatabase>

/** 建库收口：builder + 迁移链注册 + build——Android DI 与 iOS 装配共用同一出口。 */
internal fun buildAppDatabase(context: Any? = null): AppDatabase =
    appDatabaseBuilder(context)
        .addMigrations(
            AppDatabase.MIGRATION_1_2, AppDatabase.MIGRATION_2_3,
            AppDatabase.MIGRATION_3_4, AppDatabase.MIGRATION_4_5,
        )
        .build()
