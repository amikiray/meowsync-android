package meow.meowsync.didb

import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import kotlinx.coroutines.Dispatchers
import org.koin.core.qualifier.named
import org.koin.dsl.module

/** DB 文件路径解析——appleMain actual（NSTemporaryDirectory）。 */
expect fun probeDbPath(): String

/** 建库前清场（保证 DbCallback.onCreate 必然触发——非既有库复开）。 */
expect fun purgeProbeDb(path: String)

/**
 * Room KMP 装配形态（与官方 KMP 路径一致）：
 * common 侧 `Room.databaseBuilder<T>(name)` + BundledSQLiteDriver（bundled
 * SQLite 随包编译，跨端一致）；@ConstructedBy 生成物回接实例化。
 */
fun buildProbeDatabase(): AppDatabase =
    Room.databaseBuilder<AppDatabase>(name = probeDbPath())
        .setDriver(BundledSQLiteDriver())
        .setQueryCoroutineContext(Dispatchers.Default)
        .addCallback(
            object : RoomDatabase.Callback() {
                override fun onCreate(connection: SQLiteConnection) {
                    println("[ROOM] DbCallback.onCreate fired —— 六表 DDL 在本连接执行")
                }

                override fun onOpen(connection: SQLiteConnection) {
                    println("[ROOM] DbCallback.onOpen fired")
                }
            },
        )
        .build()

/**
 * Koin 最小图（commonMain 装配，各 darwin target 同形）：
 * 接口→实现→消费点全链；singleton + scope 两语义闭环。
 */
val probeModule =
    module {
        // singleton：接口→平台实现（appleMain actual 工厂）
        single<SessionStore> { createSessionStore() }
        // singleton：Room KMP 库——DI 直接装配 DB 实例（Phase 1 T5 形态预演）
        single<AppDatabase> { buildProbeDatabase() }
        // singleton：DB→repo→header 消费链
        single<PlaylistRepository> { RoomPlaylistRepository(get()) }
        single<ApiHeaders> { CookieApiHeaders(get()) }
        // scope：一轮同步一份上下文，scoped 实例随 scope close 释放
        scope(named("syncRound")) {
            scoped { SyncRoundContext(get()) }
        }
    }
