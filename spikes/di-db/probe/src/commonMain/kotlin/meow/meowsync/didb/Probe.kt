package meow.meowsync.didb

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import org.koin.core.context.startKoin
import org.koin.core.qualifier.named

/** 调用线程标签——appleMain actual（NSThread.currentThread 描述）。 */
expect fun currentThreadLabel(): String

private val expectedTables =
    listOf(
        "synced_playlist",
        "synced_kv",
        "playlist_tombstone",
        "queue_snapshot",
        "downloads",
        "sync_meta",
    )

private const val COOKIE_FIXTURE = "s4-sync-cookie-token-2026"

/**
 * S4 探针主流程——三段取证：
 * ① Koin 最小图 resolve（singleton 同实例 / scope 隔离且共享 singleton）；
 * ② Room KMP 建库（DbCallback.onCreate → sqlite_master 六表 + DDL 原文 + 读写回环）；
 * ③ cookie 同步读（非 suspend 函数体内同线程直取已存值，逐实现回环）。
 */
suspend fun runProbe() {
    println("[S4] probe start; dbPath=${probeDbPath()}; callThread=${currentThreadLabel()}")
    purgeProbeDb(probeDbPath()) // 清场：保证 onCreate 建表回调必然触发

    // ── ① Koin 最小图 ──────────────────────────────────────────────
    val koin = startKoin { modules(probeModule) }.koin
    val storeA = koin.get<SessionStore>()
    val storeB = koin.get<SessionStore>()
    println(
        "[KOIN] SessionStore resolved impl=${storeA.storeName} " +
            "singletonSameInstance=${storeA === storeB}",
    )
    val repo = koin.get<PlaylistRepository>()
    println("[KOIN] PlaylistRepository resolved (interface->RoomPlaylistRepository, db injected)")
    val headers = koin.get<ApiHeaders>()
    println("[KOIN] ApiHeaders resolved (CookieApiHeaders<-SessionStore 消费链闭环)")
    val scope1 = koin.createScope("round-1", named("syncRound"))
    val scope2 = koin.createScope("round-2", named("syncRound"))
    val ctx1: SyncRoundContext = scope1.get()
    val ctx2: SyncRoundContext = scope2.get()
    println(
        "[KOIN] scoped SyncRoundContext: ${ctx1.tag} vs ${ctx2.tag} " +
            "distinct=${ctx1 !== ctx2} sharesSingletonRepo=${ctx1.repo === repo && ctx2.repo === repo}",
    )
    val ctx1b: SyncRoundContext = scope1.get()
    println("[KOIN] same-scope re-get sameInstance=${ctx1 === ctx1b}")
    scope1.close()
    scope2.close()
    println("[KOIN] scopes closed")

    // ── ② Room 六表建库 ────────────────────────────────────────────
    val db = koin.get<AppDatabase>()
    // 首个 DAO 调用触发 open→DbCallback.onCreate→六表 DDL
    repo.put(
        SyncedPlaylistEntity(
            playlistId = "pl-001",
            name = "S4歌单",
            coverImgUrl = null,
            trackCount = 3,
            updatedAt = 1760000000000,
            deleted = false,
            rawJson = """{"trackCount":3}""",
        ),
    )
    val tables = db.schemaProbeDao().tableNames()
    println("[ROOM] sqlite_master tables = $tables")
    val missing = expectedTables.filter { it !in tables }
    println("[ROOM] sixTablesPresent=${missing.isEmpty()} missing=$missing")
    for (t in expectedTables) {
        println("[ROOM-DDL] $t :: ${db.schemaProbeDao().tableSql(t)}")
    }
    println("[ROOM] roundtrip byId('pl-001') = ${repo.byId("pl-001")}")
    println("[ROOM] aliveCount = ${repo.aliveCount()}")
    // 独立旁证：绕过 Room，用 BundledSQLiteDriver 直开同一文件再查一遍
    rawSqliteMasterDump()
    db.close()

    // ── ③ cookie 同步读 ────────────────────────────────────────────
    val defaultStore = koin.get<SessionStore>()
    defaultStore.save(COOKIE_FIXTURE)
    val header = headers.cookieHeader()
    println(
        "[SYNC-READ] request-build path: ApiHeaders.cookieHeader() -> '$header' " +
            "(callThread=${currentThreadLabel()}, 同步返回无回调)",
    )
    for ((name, store) in platformSessionStores()) {
        store.save(COOKIE_FIXTURE)
        val v = store.load()
        println("[SYNC-READ] store=$name load() -> '$v' (callThread=${currentThreadLabel()})")
        store.save(null) // 清残：读写完即删
    }
    println("[SYNC-READ] 以上为同一同步函数体内直取——无 suspend 标记、无回调、无线程切换点")

    println(
        "[S4] VERDICT koinResolve=ok sixTables=${missing.isEmpty()} " +
            "syncRead=${header == "ms_session=$COOKIE_FIXTURE"}",
    )
    println("[S4] probe done")
}

/** BundledSQLiteDriver 直开库文件查 sqlite_master——不经过 Room 栈的独立旁证。 */
private fun rawSqliteMasterDump() {
    val conn = BundledSQLiteDriver().open(probeDbPath())
    try {
        val stmt =
            conn.prepare("SELECT name FROM sqlite_master WHERE type = 'table' ORDER BY name")
        try {
            val names = mutableListOf<String>()
            while (stmt.step()) {
                names.add(stmt.getText(0))
            }
            println("[SQLITE-RAW] BundledSQLiteDriver 独立复查 tables = $names")
        } finally {
            stmt.close()
        }
    } finally {
        conn.close()
    }
}
