package io.github.aimkiray.meowsync.core.download

import android.content.SharedPreferences
import androidx.datastore.core.okio.OkioStorage
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.PreferencesSerializer
import io.github.aimkiray.meowsync.core.data.DownloadDao
import io.github.aimkiray.meowsync.core.data.DownloadEntity
import io.github.aimkiray.meowsync.core.data.DownloadState
import io.github.aimkiray.meowsync.core.data.FakeConnectivityObserver
import io.github.aimkiray.meowsync.core.data.SettingsRepository
import io.github.aimkiray.meowsync.core.model.QqMeta
import io.github.aimkiray.meowsync.core.model.SongDownloadStatus
import io.github.aimkiray.meowsync.core.model.SongDownloadStatusResponse
import io.github.aimkiray.meowsync.core.model.Track
import io.github.aimkiray.meowsync.core.network.InMemoryCookieStore
import io.github.aimkiray.meowsync.core.network.MusicRepository
import io.github.aimkiray.meowsync.core.network.SessionCookies
import io.github.aimkiray.meowsync.core.network.SessionCookiesStorage
import io.github.aimkiray.meowsync.core.playback.FakeMeowSyncApi
import io.github.aimkiray.meowsync.core.playback.FakeServerUrlProvider
import io.github.aimkiray.meowsync.core.playback.ServerArtifactProber
import io.github.aimkiray.meowsync.core.playback.StreamUrlResolver
import io.github.aimkiray.meowsync.core.playback.TrackRegistry
import io.github.aimkiray.meowsync.core.playback.testArtifactProber
import io.github.aimkiray.meowsync.core.playback.testSettingsRepository
import io.github.aimkiray.meowsync.core.util.JsonUtil
import io.ktor.http.Cookie
import io.ktor.http.Url
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okio.FileSystem
import okio.Path.Companion.toOkioPath
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

// ── fakes ─────────────────────────────────────────────────────

/** 内存版 DownloadDao（Flow 直给 StateFlow；条件 UPDATE 按 WHERE 语义逐字实现） */
private class FakeDownloadDao : DownloadDao {
    val rows = LinkedHashMap<String, DownloadEntity>()
    private val flow = MutableStateFlow<List<DownloadEntity>>(emptyList())

    /**
     * markRunningIfQueued 前置钩子（suspend）：CAS 判定前调用——模拟
     * 「pump 摘头与 worker 起跑间 pause/cancel 抢先落库」的竞态窗。
     */
    var markRunningHook: (suspend (trackId: String) -> Unit)? = null
    var queuedReadHook: (suspend () -> Unit)? = null

    /**
     * completeIfRunning 收口钩子（suspend）：行翻 COMPLETED 后、返回前
     * 调用——模拟「complete 与 worker 尾段 notes 写之间并发删行」窗（D6）。
     */
    var postCompleteHook: (suspend (trackId: String) -> Unit)? = null

    /**
     * byTrackId 竞读覆盖：置位时优先返回该快照（同 trackId 才生效）——
     * 模拟「尾段读行早于并发删行」的陈旧读（D6：若尾段用读-改-写 upsert，
     * 陈旧快照会被写回复活整行；条件 UPDATE 无此窗）。
     */
    var staleRead: DownloadEntity? = null

    /**
     * byTrackId 前置钩子（suspend）：读行前调用——挂起该调用即把调用方
     * 持有的 per-id 条纹锁滞留在锁内（M3：`enqueue` 的
     * `opLock.withLock` 段内挂起 → 条纹被占住，供取消窗构造）。
     */
    var byTrackIdHook: (suspend (trackId: String) -> Unit)? = null

    private fun emit() {
        flow.value = rows.values.sortedByDescending { it.updatedAt }
    }

    override suspend fun upsert(entity: DownloadEntity) {
        rows[entity.trackId] = entity
        emit()
    }

    override suspend fun byTrackId(trackId: String): DownloadEntity? {
        byTrackIdHook?.invoke(trackId)
        return staleRead?.takeIf { it.trackId == trackId } ?: rows[trackId]
    }

    override suspend fun completed(trackId: String): DownloadEntity? =
        rows[trackId]?.takeIf { it.state == DownloadState.COMPLETED }

    // ORDER BY updatedAt ASC（FIFO——与 DAO 契约一致）
    override suspend fun byState(states: List<DownloadState>): List<DownloadEntity> {
        val snapshot = rows.values.filter { it.state in states }.sortedBy { it.updatedAt }
        if (DownloadState.QUEUED in states) queuedReadHook?.invoke()
        return snapshot
    }

    override fun observeAll(): Flow<List<DownloadEntity>> = flow

    override suspend fun all(): List<DownloadEntity> =
        rows.values.sortedByDescending { it.updatedAt }

    override suspend fun recoverStaleRunning(updatedAt: Long) {
        rows.values.filter { it.state == DownloadState.RUNNING }.forEach {
            rows[it.trackId] = it.copy(state = DownloadState.QUEUED, updatedAt = updatedAt)
        }
        emit()
    }

    override suspend fun markRunningIfQueued(trackId: String, now: Long): Int {
        markRunningHook?.invoke(trackId)
        val row = rows[trackId] ?: return 0
        if (row.state != DownloadState.QUEUED) return 0
        rows[trackId] = row.copy(state = DownloadState.RUNNING, error = null, updatedAt = now)
        emit()
        return 1
    }

    override suspend fun updateProgressIfRunning(
        trackId: String,
        progress: Float,
        bytes: Long,
        totalBytes: Long?,
    ): Int {
        val row = rows[trackId] ?: return 0
        if (row.state != DownloadState.RUNNING) return 0
        // 不 bump updatedAt（与 SQL 语义逐字镜像）——DESC 排序键不被
        // 进度写搅动，并行 RUNNING 行序稳定
        rows[trackId] = row.copy(
            progress = progress, bytes = bytes,
            totalBytes = totalBytes ?: row.totalBytes,
        )
        emit()
        return 1
    }

    override suspend fun completeIfRunning(
        trackId: String,
        filePath: String,
        coverPath: String?,
        lyricsPath: String?,
        bytes: Long,
        totalBytes: Long?,
        now: Long,
    ): Int {
        val row = rows[trackId] ?: return 0
        if (row.state != DownloadState.RUNNING) return 0
        rows[trackId] = row.copy(
            state = DownloadState.COMPLETED, progress = 1f,
            filePath = filePath, coverPath = coverPath, lyricsPath = lyricsPath,
            bytes = bytes, totalBytes = totalBytes ?: bytes,
            downloadedAt = now, updatedAt = now,
        )
        emit()
        postCompleteHook?.invoke(trackId)
        return 1
    }

    // D1：WHERE 收窄为仅 RUNNING——worker 声明止于 RUNNING，QUEUED 行
    // 必已被外部转移所有权（陈旧 worker 迟到失败帧不盖新排队）
    override suspend fun failIfActive(trackId: String, state: DownloadState, error: String?, now: Long): Int {
        val row = rows[trackId] ?: return 0
        if (row.state != DownloadState.RUNNING) return 0
        rows[trackId] = row.copy(state = state, error = error, updatedAt = now)
        emit()
        return 1
    }

    override suspend fun pauseIfActive(trackId: String, now: Long): Int {
        val row = rows[trackId] ?: return 0
        if (row.state != DownloadState.QUEUED && row.state != DownloadState.RUNNING) return 0
        rows[trackId] = row.copy(state = DownloadState.PAUSED, updatedAt = now)
        emit()
        return 1
    }

    // D5/D6/S19 条件写——按 SQL WHERE 语义逐字镜像
    override suspend fun clearNetworkErrorIfPaused(trackId: String): Int {
        val row = rows[trackId] ?: return 0
        if (row.state != DownloadState.PAUSED || row.error != "NETWORK") return 0
        rows[trackId] = row.copy(error = null)
        emit()
        return 1
    }

    override suspend fun noteErrorIfCompleted(trackId: String, error: String): Int {
        val row = rows[trackId] ?: return 0
        if (row.state != DownloadState.COMPLETED) return 0
        rows[trackId] = row.copy(error = error)
        emit()
        return 1
    }

    override suspend fun backfillPlaylistIdIfActive(trackId: String, playlistId: String): Int {
        val row = rows[trackId] ?: return 0
        if (row.playlistId != null ||
            (row.state != DownloadState.QUEUED && row.state != DownloadState.RUNNING)
        ) {
            return 0
        }
        // 不 bump updatedAt——QUEUED FIFO 序按 updatedAt ASC 排
        rows[trackId] = row.copy(playlistId = playlistId)
        emit()
        return 1
    }

    override suspend fun deleteById(trackId: String) {
        rows.remove(trackId)
        emit()
    }

    override suspend fun clear() {
        rows.clear()
        emit()
    }

    override suspend fun clearCompletedPlaylistIds(): Int {
        var n = 0
        rows.values
            .filter { it.state == DownloadState.COMPLETED && it.playlistId != null }
            .forEach {
                rows[it.trackId] = it.copy(playlistId = null)
                n++
            }
        emit()
        return n
    }
}

/**
 * F1 真线程竞态测试用同步膜——FakeDownloadDao 的 LinkedHashMap 不可
 * 裸跨线程读写；所有方法在同一 ReentrantLock 内委托。
 * `synchronized` 面不可用（suspend 调用在 critical section 内编译拒绝）；
 * 锁跨挂起段的语义风险在本用例不成问题——FakeDownloadDao 方法体全是
 * 同步操作（hook 不挂——F1 测不设 markRunningHook/postCompleteHook），
 * lock/unlock 恒同线程完成。
 */
private class SynchronizedDownloadDao(private val d: FakeDownloadDao) : DownloadDao {
    private val lock = java.util.concurrent.locks.ReentrantLock()

    private inline fun <T> guarded(block: () -> T): T {
        lock.lock()
        try {
            return block()
        } finally {
            lock.unlock()
        }
    }

    override suspend fun upsert(entity: DownloadEntity) = guarded { d.upsert(entity) }
    override suspend fun byTrackId(trackId: String): DownloadEntity? =
        guarded { d.byTrackId(trackId) }
    override suspend fun completed(trackId: String): DownloadEntity? =
        guarded { d.completed(trackId) }
    override suspend fun byState(states: List<DownloadState>): List<DownloadEntity> =
        guarded { d.byState(states) }
    override fun observeAll(): Flow<List<DownloadEntity>> = d.observeAll()
    override suspend fun all(): List<DownloadEntity> = guarded { d.all() }
    override suspend fun recoverStaleRunning(updatedAt: Long) =
        guarded { d.recoverStaleRunning(updatedAt) }
    override suspend fun markRunningIfQueued(trackId: String, now: Long): Int =
        guarded { d.markRunningIfQueued(trackId, now) }
    override suspend fun updateProgressIfRunning(
        trackId: String, progress: Float, bytes: Long, totalBytes: Long?,
    ): Int = guarded { d.updateProgressIfRunning(trackId, progress, bytes, totalBytes) }
    override suspend fun completeIfRunning(
        trackId: String, filePath: String, coverPath: String?, lyricsPath: String?,
        bytes: Long, totalBytes: Long?, now: Long,
    ): Int = guarded { d.completeIfRunning(trackId, filePath, coverPath, lyricsPath, bytes, totalBytes, now) }
    override suspend fun failIfActive(trackId: String, state: DownloadState, error: String?, now: Long): Int =
        guarded { d.failIfActive(trackId, state, error, now) }
    override suspend fun pauseIfActive(trackId: String, now: Long): Int =
        guarded { d.pauseIfActive(trackId, now) }
    override suspend fun clearNetworkErrorIfPaused(trackId: String): Int =
        guarded { d.clearNetworkErrorIfPaused(trackId) }
    override suspend fun noteErrorIfCompleted(trackId: String, error: String): Int =
        guarded { d.noteErrorIfCompleted(trackId, error) }
    override suspend fun backfillPlaylistIdIfActive(trackId: String, playlistId: String): Int =
        guarded { d.backfillPlaylistIdIfActive(trackId, playlistId) }
    override suspend fun deleteById(trackId: String) = guarded { d.deleteById(trackId) }
    override suspend fun clear() = guarded { d.clear() }
    override suspend fun clearCompletedPlaylistIds(): Int =
        guarded { d.clearCompletedPlaylistIds() }
}

/** 可编程执行体（不碰网络）：handler 自定义或直接写假数据 */
private class FakeTransport : DownloadTransport {
    val calls = AtomicInteger(0)

    var handler: suspend (
        url: String,
        partFile: File,
        onStart: suspend (Long?) -> Unit,
        onProgress: suspend (Long, Long?) -> Unit,
    ) -> DownloadResult = { _, part, onStart, onProgress ->
        onStart(FAKE_BYTES)
        part.parentFile?.mkdirs()
        part.writeBytes(ByteArray(FAKE_BYTES.toInt()) { 1 })
        onProgress(FAKE_BYTES, FAKE_BYTES)
        DownloadResult(FAKE_BYTES, FAKE_BYTES, "audio/mpeg", null, "http://fake/audio.mp3")
    }

    /**
     * D4 二参 onStart 口（manager 主音频走此口）：置位时优先于 [handler]——
     * 模拟 206 续传「total 含盘上 prefix / remaining 仅余量」的拆分上报。
     */
    var handler2: (suspend (
        url: String,
        partFile: File,
        onStart: suspend (Long?, Long?) -> Unit,
        onProgress: suspend (Long, Long?) -> Unit,
    ) -> DownloadResult)? = null

    override suspend fun download(
        url: String,
        partFile: PlatformFile,
        onStart: suspend (Long?) -> Unit,
        onProgress: suspend (Long, Long?) -> Unit,
    ): DownloadResult {
        calls.incrementAndGet()
        return handler(url, partFile, onStart, onProgress)
    }

    override suspend fun download(
        url: String,
        partFile: PlatformFile,
        onStart: suspend (Long?, Long?) -> Unit,
        onProgress: suspend (Long, Long?) -> Unit,
    ): DownloadResult {
        calls.incrementAndGet()
        val h = handler2
        return if (h != null) {
            h(url, partFile, onStart, onProgress)
        } else {
            // 旧式 handler 无二参面——remaining=total 桥回（与默认实现同口径）
            handler(url, partFile, { total -> onStart(total, total) }, onProgress)
        }
    }

    companion object { const val FAKE_BYTES = 2048L }
}

private class FakePlanResolver : DownloadPlanResolver {
    var audioUrlHandler: suspend (String, Track?) -> String = { id, _ -> "http://fake/$id" }
    // local-file-shortcut：非 "net" 桶/工件计划注入点（设位时优先于 audioUrlHandler）
    var audioPlanHandler: (suspend (String, Track?) -> AudioPlan)? = null
    var cover: RemoteArtifact? = null
    var lyrics: RemoteArtifact? = null
    // N10：resolver 解析抛异常注入——副工件失败口径=记备注不置 FAILED
    var coverError: Throwable? = null
    var lyricsError: Throwable? = null

    override suspend fun audioUrl(trackId: String, track: Track?): AudioPlan =
        audioPlanHandler?.invoke(trackId, track)
            ?: AudioPlan(audioUrlHandler(trackId, track), AudioPlan.TAG_NET)

    override suspend fun coverArtifact(track: Track?): RemoteArtifact? {
        coverError?.let { throw it }
        return cover
    }

    override suspend fun lyricsArtifact(trackId: String, track: Track?): RemoteArtifact? {
        lyricsError?.let { throw it }
        return lyrics
    }
}

private class FakeServiceController : DownloadServiceController {
    val starts = AtomicInteger(0)
    val stops = AtomicInteger(0)
    // D3：不可信端口抛注入——FGS 拉起/收尾异常不得泄漏 worker 槽位
    var startError: Throwable? = null
    var stopError: Throwable? = null
    override fun ensureForeground() {
        starts.incrementAndGet()
        startError?.let { throw it }
    }
    override fun requestStop() {
        stops.incrementAndGet()
        stopError?.let { throw it }
    }
}

/** 网络变化信号 fake——手动发射唤醒 pump */
private class FakeNetworkChangeSignal : NetworkChangeSignal {
    val flow = kotlinx.coroutines.flow.MutableSharedFlow<Unit>(extraBufferCapacity = 8)
    override val changes: Flow<Unit> = flow
    fun fire() { flow.tryEmit(Unit) }
}

/** 极简 Map SharedPreferences（SettingsRepository 双写路径） */
private class MapSharedPreferences : SharedPreferences {
    val map = HashMap<String, Any?>()
    override fun getString(key: String, defValue: String?): String? = map[key] as? String ?: defValue
    override fun getInt(key: String, defValue: Int): Int = map[key] as? Int ?: defValue
    override fun getLong(key: String, defValue: Long): Long = map[key] as? Long ?: defValue
    override fun getFloat(key: String, defValue: Float): Float = map[key] as? Float ?: defValue
    override fun getBoolean(key: String, defValue: Boolean): Boolean = map[key] as? Boolean ?: defValue
    override fun getStringSet(key: String, defValues: MutableSet<String>?): MutableSet<String>? =
        @Suppress("UNCHECKED_CAST") (map[key] as? MutableSet<String>) ?: defValues
    override fun contains(key: String): Boolean = map.containsKey(key)
    override fun getAll(): MutableMap<String, *> = HashMap(map)
    override fun edit(): SharedPreferences.Editor = Editor()
    override fun registerOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener) {}
    override fun unregisterOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener) {}
    inner class Editor : SharedPreferences.Editor {
        private val ops = mutableListOf<() -> Unit>()
        override fun putString(key: String, value: String?) = apply { ops += { map[key] = value } }
        override fun putStringSet(key: String, v: MutableSet<String>?) = apply { ops += { map[key] = v } }
        override fun putInt(key: String, value: Int) = apply { ops += { map[key] = value } }
        override fun putLong(key: String, value: Long) = apply { ops += { map[key] = value } }
        override fun putFloat(key: String, value: Float) = apply { ops += { map[key] = value } }
        override fun putBoolean(key: String, value: Boolean) = apply { ops += { map[key] = value } }
        override fun remove(key: String) = apply { ops += { map.remove(key) } }
        override fun clear() = apply { ops += { map.clear() } }
        override fun commit(): Boolean { ops.forEach { it() }; ops.clear(); return true }
        override fun apply() { ops.forEach { it() }; ops.clear() }
    }
}

/**
 * §11.4 状态机 + §11.2 幂等 + §7.3 LocalFileLocator 命中口径。
 * manager 常驻 pump 由 TestScope + StandardTestDispatcher 驱动。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DownloadStateMachineTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var scheduler: TestCoroutineScheduler
    private lateinit var scope: TestScope
    private lateinit var dispatcher: TestDispatcher
    private lateinit var storeScope: CoroutineScope
    private lateinit var filesDir: File
    private lateinit var layout: DownloadLayout
    private lateinit var dao: FakeDownloadDao
    private lateinit var transport: FakeTransport
    private lateinit var resolver: FakePlanResolver
    private lateinit var connectivity: FakeConnectivityObserver
    private lateinit var controller: FakeServiceController
    private lateinit var networkSignal: FakeNetworkChangeSignal
    private lateinit var settings: SettingsRepository
    private lateinit var manager: TrackDownloadManager

    private val readyGeneration = MutableStateFlow(0L)
    private var nowMs = 1_000_000L

    private fun newManager(
        artifactProber: ServerArtifactProber? = null,
        logger: DownloadLogger = DownloadLogger.NOOP,
        credentialGeneration: StateFlow<Long?> = readyGeneration,
        bindingEvents: SharedFlow<String>? = null,
    ) {
        manager = TrackDownloadManager(
            dao = dao,
            transport = transport,
            planResolver = resolver,
            layout = layout,
            settings = settings,
            connectivity = ConnectivityPortAdapter(connectivity),
            serviceController = controller,
            networkSignal = networkSignal,
            scope = scope,
            workerDispatcher = dispatcher,
            clock = { nowMs },
            readyCredentialGeneration = credentialGeneration,
            artifactProber = artifactProber,
            logger = logger,
            bindingEvents = bindingEvents,
        )
    }

    @Before
    fun setUp() {
        // 自持 scheduler（非 runTest 内建）——测试方法 runTest(scheduler) 共享同一
        // 虚拟时钟，setWifiOnly 等跨 scope suspend 才不会超时假死
        scheduler = TestCoroutineScheduler()
        scope = TestScope(scheduler)
        dispatcher = StandardTestDispatcher(scheduler)
        // DataStore 内部 IO 也绑测试 scheduler——保证 wifiOnly.first() 等读口
        // 由 runCurrent/advanceUntilIdle 驱动完成，不引入真线程竞态
        storeScope = CoroutineScope(SupervisorJob() + dispatcher)
        filesDir = tmp.newFolder("files")
        layout = DownloadLayout(filesDir) { Long.MAX_VALUE }
        dao = FakeDownloadDao()
        transport = FakeTransport()
        resolver = FakePlanResolver()
        connectivity = FakeConnectivityObserver(initial = true).apply { unmetered = true }
        controller = FakeServiceController()
        networkSignal = FakeNetworkChangeSignal()
        val ds = PreferenceDataStoreFactory.create(scope = storeScope) {
            File(tmp.newFolder("ds"), "settings.preferences_pb")
        }
        settings = SettingsRepository(ds, MapSharedPreferences())
        newManager()
        scope.advanceUntilIdle()
    }

    @After
    fun tearDown() {
        scope.cancel()
        storeScope.cancel()
    }

    private fun track(id: String = "33894312") = Track(id = id, name = "t-$id")

    private fun row(id: String) = dao.rows[id]

    // ── 入队与完成链 ────────────────────────────────────────────

    @Test
    fun `enqueue→COMPLETED 全链：part 落位+三件式+filePath`() = runTest(scheduler) {
        resolver.cover = RemoteArtifact.Url("http://fake/cover.jpg")
        resolver.lyrics = RemoteArtifact.Text("[00:01.00]hi")
        manager.enqueue(track(), "pl1")
        scope.advanceUntilIdle()
        val r = row("33894312")!!
        assertEquals(DownloadState.COMPLETED, r.state)
        assertEquals("t-33894312", r.title)                 // v2 新列：曲名/艺人快照
        assertEquals("未知艺术家", r.artist)
        assertEquals(FakeTransport.FAKE_BYTES, r.bytes)
        assertEquals(FakeTransport.FAKE_BYTES, r.totalBytes)
        assertNotNull(r.downloadedAt)
        assertNull(r.error)
        // 三件式落位（safeName 带 hash 后缀——以 layout 实际命名为准）
        val audio = layout.audioFile("33894312", "mp3")
        assertEquals(layout.relative(audio), r.filePath)
        assertTrue(audio.exists())
        assertEquals("downloads${File.separator}${audio.name}.cover", r.coverPath)
        assertEquals("downloads${File.separator}${audio.name}.lrc", r.lyricsPath)
        assertTrue(checkNotNull(layout.resolve(r.lyricsPath!!)).readText().contains("hi"))
        // .part 已清
        assertTrue(!layout.partFile("33894312").exists())
        // FGS 启停各一次
        assertEquals(1, controller.starts.get())
        assertEquals(1, controller.stops.get())
    }

    @Test
    fun `enqueue 幂等：COMPLETED_RUNNING_QUEUED_PAUSED 不重置`() = runTest(scheduler) {
        // wifi 阻塞住 pump——QUEUED 行不被消费，纯看入队幂等
        connectivity.unmetered = false
        listOf(
            DownloadState.COMPLETED, DownloadState.RUNNING,
            DownloadState.QUEUED, DownloadState.PAUSED,
        ).forEachIndexed { i, s ->
            dao.upsert(
                DownloadEntity(
                    trackId = "t$i", playlistId = "pl", state = s, progress = 0.5f,
                    filePath = if (s == DownloadState.COMPLETED) "downloads/t$i.mp3" else null,
                    bytes = 10, totalBytes = 100, coverPath = null, lyricsPath = null,
                    downloadedAt = 1, error = null, updatedAt = 1,
                ),
            )
        }
        val callsBefore = transport.calls.get()
        // D9：COMPLETED 幂等以「工件实存」为准——落一个真文件，防行在件亡误判重排
        File(filesDir, "downloads/t0.mp3").apply {
            parentFile?.mkdirs()
            writeBytes(byteArrayOf(1))
        }
        listOf("t0", "t1", "t2", "t3").forEach { manager.enqueue(track(it), "pl2") }
        scope.runCurrent()
        assertEquals(callsBefore, transport.calls.get())   // 无新任务拉起
        assertEquals(DownloadState.COMPLETED, row("t0")!!.state)
        assertEquals(DownloadState.RUNNING, row("t1")!!.state)
        assertEquals(DownloadState.QUEUED, row("t2")!!.state)
        assertEquals(DownloadState.PAUSED, row("t3")!!.state)
        assertEquals(0.5f, row("t2")!!.progress)            // 进度未重置
        assertEquals("pl", row("t0")!!.playlistId)          // 已有 context 不覆盖
    }

    @Test
    fun `FAILED 行再 enqueue → 重排 QUEUED 并清 error`() = runTest(scheduler) {
        dao.upsert(
            DownloadEntity(
                trackId = "x", playlistId = null, state = DownloadState.FAILED,
                progress = 0.3f, filePath = null, bytes = 5, totalBytes = null,
                coverPath = null, lyricsPath = null, downloadedAt = null,
                error = "HTTP_500", updatedAt = 1,
            ),
        )
        manager.enqueue(track("x"), null)
        scope.advanceUntilIdle()
        assertEquals(DownloadState.COMPLETED, row("x")!!.state)
        assertNull(row("x")!!.error)
    }

    // ── pause / resume / cancel ────────────────────────────────

    @Test
    fun `QUEUED→pause→PAUSED；resume→跑完`() = runTest(scheduler) {
        // wifi 阻塞保证稳定停在 QUEUED（用户暂停态不自动复活）
        connectivity.unmetered = false
        manager.enqueue(track("p"), null)
        scope.runCurrent()
        assertEquals(DownloadState.QUEUED, row("p")!!.state)
        manager.pause("p")
        scope.runCurrent()
        assertEquals(DownloadState.PAUSED, row("p")!!.state)
        connectivity.unmetered = true
        networkSignal.fire()
        scope.runCurrent()
        assertEquals(DownloadState.PAUSED, row("p")!!.state)   // 手动暂停不复活
        manager.resume("p")
        scope.advanceUntilIdle()
        assertEquals(DownloadState.COMPLETED, row("p")!!.state)
    }

    @Test
    fun `RUNNING 中 pause 中断 worker`() = runTest(scheduler) {
        val gate = CompletableDeferred<Unit>()
        transport.handler = { _, part, onStart, _ ->
            onStart(10_000)
            gate.await()            // 挂起直到 cancel
            part.writeBytes(byteArrayOf(1))
            DownloadResult(1, 10_000, null, null, "http://fake")
        }
        manager.enqueue(track("w"), null)
        scope.advanceUntilIdle()
        assertEquals(DownloadState.RUNNING, row("w")!!.state)
        manager.pause("w")
        scope.advanceUntilIdle()
        assertEquals(DownloadState.PAUSED, row("w")!!.state)
        assertEquals(1, transport.calls.get())
    }

    @Test
    fun `cancel 删行+删工件`() = runTest(scheduler) {
        // 完成一曲后 cancel
        manager.enqueue(track("c"), null)
        scope.advanceUntilIdle()
        assertEquals(DownloadState.COMPLETED, row("c")!!.state)
        val audio = layout.audioFile("c", "mp3")
        assertTrue(audio.exists())
        manager.cancel("c")
        scope.advanceUntilIdle()
        assertNull(row("c"))
        assertTrue(!audio.exists())
        assertTrue(!layout.partFile("c").exists())
    }

    @Test
    fun `RUNNING 中 cancel 立即删行删 part`() = runTest(scheduler) {
        val gate = CompletableDeferred<Unit>()
        transport.handler = { _, part, onStart, _ ->
            onStart(10_000)
            part.writeBytes(byteArrayOf(9))     // 半截 .part
            gate.await()
            DownloadResult(1, 10_000, null, null, "http://fake")
        }
        manager.enqueue(track("z"), null)
        scope.advanceUntilIdle()
        assertEquals(DownloadState.RUNNING, row("z")!!.state)
        manager.cancel("z")
        scope.advanceUntilIdle()
        assertNull(row("z"))
        assertTrue(!layout.partFile("z").exists())
    }

    // ── redownload / removeDownloads（download-refresh 批次）──

    @Test
    fun `redownload COMPLETED → 锁内删行删件+新 QUEUED（playlistId 承旧）`() = runTest(scheduler) {
        manager.enqueue(track("rd"), "pl-old")
        scope.advanceUntilIdle()
        assertEquals(DownloadState.COMPLETED, row("rd")!!.state)
        val audio = layout.audioFile("rd", "mp3")
        assertTrue(audio.exists())
        assertNotNull(row("rd")!!.downloadedAt)
        connectivity.unmetered = false                    // 挡 pump——新 QUEUED 行定格检视
        assertEquals(EnqueueResult.ENQUEUED, manager.redownload(track("rd"), null))
        scope.runCurrent()
        val r = row("rd")!!
        assertEquals(DownloadState.QUEUED, r.state)
        assertEquals("pl-old", r.playlistId)              // playlistId 缺省承被删行
        assertEquals(0f, r.progress)
        assertEquals(0L, r.bytes)
        assertNull(r.filePath)
        assertNull(r.downloadedAt)
        assertNull(r.error)
        assertNotNull(r.trackJson)                        // v4 凭据随新行重写
        assertTrue(!audio.exists())                       // 旧三件工件已删
        assertTrue(!layout.partFile("rd").exists())
    }

    @Test
    fun `redownload 显式 playlistId 覆盖旧行 + totalBytes 承旧`() = runTest(scheduler) {
        connectivity.unmetered = false
        dao.upsert(
            DownloadEntity(
                trackId = "rd2", playlistId = "pl-old", state = DownloadState.COMPLETED,
                progress = 1f, filePath = null, bytes = 0, totalBytes = 999L,
                coverPath = null, lyricsPath = null, downloadedAt = 500L,
                error = null, updatedAt = 1,
            ),
        )
        assertEquals(EnqueueResult.ENQUEUED, manager.redownload(track("rd2"), "pl-new"))
        scope.runCurrent()
        val r = row("rd2")!!
        assertEquals("pl-new", r.playlistId)
        assertEquals(999L, r.totalBytes)                  // 承旧行预期量
    }

    @Test
    fun `redownload 无行 → 纯入队`() = runTest(scheduler) {
        connectivity.unmetered = false
        assertEquals(EnqueueResult.ENQUEUED, manager.redownload(track("nope"), "pl"))
        scope.runCurrent()
        val r = row("nope")!!
        assertEquals(DownloadState.QUEUED, r.state)
        assertEquals("pl", r.playlistId)
    }

    @Test
    fun `redownload 在飞 worker join 后删行重排`() = runTest(scheduler) {
        val gate = CompletableDeferred<Unit>()
        transport.handler = { _, part, onStart, _ ->
            onStart(10_000)
            part.writeBytes(byteArrayOf(9))               // 半截 .part
            gate.await()                                  // 挂起直到 cancel
            DownloadResult(1, 10_000, null, null, "http://fake")
        }
        manager.enqueue(track("rw"), "pl-w")
        scope.advanceUntilIdle()
        assertEquals(DownloadState.RUNNING, row("rw")!!.state)
        connectivity.unmetered = false                    // 新 QUEUED 行定格
        assertEquals(EnqueueResult.ENQUEUED, manager.redownload(track("rw"), null))
        scope.advanceUntilIdle()
        val r = row("rw")!!
        // join 先于删行：worker 尾段条件写未复活已删行，新 QUEUED 行在案
        assertEquals(DownloadState.QUEUED, r.state)
        assertEquals("pl-w", r.playlistId)
        assertTrue(!layout.partFile("rw").exists())
        assertEquals(1, transport.calls.get())            // 旧 worker 已取消，无第二发
    }

    @Test
    fun `redownload 持锁期间同曲 enqueue 不插队`() = runTest(scheduler) {
        connectivity.unmetered = false
        dao.upsert(dlRow("lk", DownloadState.COMPLETED, error = null))
        val inLock = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        // deleteLocked 的 byTrackId 在锁内挂起 → 条纹锁被占住，
        // 同曲 enqueue 必排在其后（锁序钉测）
        dao.byTrackIdHook = { id ->
            if (id == "lk" && !inLock.isCompleted) {
                inLock.complete(Unit)
                release.await()
            }
        }
        val rd = async { manager.redownload(track("lk"), "pl") }
        inLock.await()
        val enq = async { manager.enqueue(track("lk"), "pl2") }
        scope.runCurrent()
        assertFalse(enq.isCompleted)                      // 锁外等待，不插队
        release.complete(Unit)
        dao.byTrackIdHook = null
        assertEquals(EnqueueResult.ENQUEUED, rd.await())
        // enqueue 后到见的是 redownload 落的 QUEUED 行 → 幂等早退（不双排）
        assertEquals(EnqueueResult.ALREADY_QUEUED, enq.await())
        assertEquals(DownloadState.QUEUED, row("lk")!!.state)
    }

    @Test
    fun `redownload requireStates 守卫 - 删除方先赢条纹锁不重排队`() = runTest(scheduler) {
        connectivity.unmetered = false
        dao.upsert(dlRow("gd", DownloadState.COMPLETED, error = null))
        val inLock = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        // removeDownloads 的锁内 byTrackId 挂起 → 条纹锁被删除方占住；
        // redownload 排在其后落锁时行已删——锁外 flow 复检（scanner 侧）
        // 到落锁之间的跨锁窗由 requireStates 守卫收口，已删曲不复活重排
        dao.byTrackIdHook = { id ->
            if (id == "gd" && !inLock.isCompleted) {
                inLock.complete(Unit)
                release.await()
            }
        }
        val rm = async { manager.removeDownloads(listOf("gd")) }
        inLock.await()
        val rd = async {
            manager.redownload(
                track("gd"), "pl", requireStates = setOf(DownloadState.COMPLETED),
            )
        }
        scope.runCurrent()
        assertFalse(rd.isCompleted)                     // 等锁中——不插队
        release.complete(Unit)
        dao.byTrackIdHook = null
        assertEquals(1, rm.await())                     // 删除方先赢锁删行
        assertEquals(EnqueueResult.SKIPPED, rd.await()) // 锁内复检行已缺——不重排
        assertNull(row("gd"))                           // 用户删除不复活
    }

    @Test
    fun `redownload requireStates 守卫 - 行在但态已转移不重排`() = runTest(scheduler) {
        connectivity.unmetered = false
        dao.upsert(dlRow("gs", DownloadState.QUEUED, error = null))
        assertEquals(
            EnqueueResult.SKIPPED,
            manager.redownload(
                track("gs"), "pl", requireStates = setOf(DownloadState.COMPLETED),
            ),
        )
        scope.runCurrent()
        assertEquals(DownloadState.QUEUED, row("gs")!!.state)  // 原行原态不动
    }

    // ── source-switch U4：bindingEvents 联动重下（§3.2 B 裁决 + CTO-1 标记）──

    /** 绑事件版 manager 装配：watcher 挂在 bootstrap 序列内，须先跑起来再发射 */
    private fun bindableManager(): MutableSharedFlow<String> {
        val events = MutableSharedFlow<String>(extraBufferCapacity = 16)
        newManager(bindingEvents = events)
        scope.advanceUntilIdle()
        return events
    }

    @Test
    fun `bindingEvents 发射 - COMPLETED 行联动重下 删件+新 QUEUED`() = runTest(scheduler) {
        val events = bindableManager()
        manager.enqueue(track("be"), "pl-old")
        scope.advanceUntilIdle()
        assertEquals(DownloadState.COMPLETED, row("be")!!.state)
        val audio = layout.audioFile("be", "mp3")
        assertTrue(audio.exists())
        connectivity.unmetered = false                     // 挡 pump——新 QUEUED 行定格检视
        events.tryEmit("be")
        scope.advanceUntilIdle()
        val r = row("be")!!
        assertEquals(DownloadState.QUEUED, r.state)
        assertEquals("pl-old", r.playlistId)               // playlistId=null 承被删行
        assertNull(r.filePath)
        assertNull(r.downloadedAt)
        assertNotNull(r.trackJson)                         // 凭据随新行重写（Track 取自 trackRefs）
        assertFalse(audio.exists())                        // 旧源工件已删
        assertFalse(manager.isSourceTransitioning("be"))   // 收口清位
    }

    @Test
    fun `bindingEvents 发射 - RUNNING 行 cancel+join 后重排`() = runTest(scheduler) {
        val events = bindableManager()
        val gate = CompletableDeferred<Unit>()
        transport.handler = { _, part, onStart, _ ->
            onStart(10_000)
            part.writeBytes(byteArrayOf(9))                // 半截 .part
            gate.await()                                   // 挂起直到 cancel
            DownloadResult(1, 10_000, null, null, "http://fake")
        }
        manager.enqueue(track("br"), "pl-r")
        scope.advanceUntilIdle()
        assertEquals(DownloadState.RUNNING, row("br")!!.state)
        connectivity.unmetered = false                     // 新 QUEUED 行定格
        events.tryEmit("br")
        scope.advanceUntilIdle()
        val r = row("br")!!
        // join 先于删行：worker 尾段条件写未复活已删行，新 QUEUED 行在案
        assertEquals(DownloadState.QUEUED, r.state)
        assertEquals("pl-r", r.playlistId)
        assertFalse(layout.partFile("br").exists())
        assertEquals(1, transport.calls.get())             // 旧 worker 已取消，无第二发
        assertFalse(manager.isSourceTransitioning("br"))
    }

    @Test
    fun `bindingEvents 发射 - QUEUED_PAUSED_FAILED_无行 不动+标记即清`() = runTest(scheduler) {
        val events = bindableManager()
        connectivity.unmetered = false                     // 挡 pump——行定格原态
        dao.upsert(dlRow("q", DownloadState.QUEUED, error = null))
        dao.upsert(dlRow("p", DownloadState.PAUSED, error = null))
        dao.upsert(dlRow("f", DownloadState.FAILED, error = "HTTP_500"))
        events.tryEmit("q")
        events.tryEmit("p")
        events.tryEmit("f")
        events.tryEmit("ghost")
        scope.advanceUntilIdle()
        // QUEUED 摘头懒解析天然吃新绑定；PAUSED/FAILED 靠 .part 血缘自愈——皆不动
        assertEquals(DownloadState.QUEUED, row("q")!!.state)
        assertEquals(DownloadState.PAUSED, row("p")!!.state)
        assertEquals(DownloadState.FAILED, row("f")!!.state)
        assertNull(row("ghost"))
        listOf("q", "p", "f", "ghost").forEach {
            assertFalse("标记须全出路径清位: $it", manager.isSourceTransitioning(it))
        }
    }

    @Test
    fun `bindingEvents - PAUSED 行不动 resume 后 part 血缘失配自清`() = runTest(scheduler) {
        val events = bindableManager()
        connectivity.unmetered = false
        // 旧源语境半截 .part + lineageKey(old url) 标记件
        val oldPlan = AudioPlan("http://fake/old-src", AudioPlan.TAG_NET)
        seedPart("sp", "${oldPlan.lineageKey()}\n\"v1\"\n3")
        dao.upsert(dlRow("sp", DownloadState.PAUSED, error = null))
        events.tryEmit("sp")                               // PAUSED 行不在集——不动
        scope.advanceUntilIdle()
        assertEquals(DownloadState.PAUSED, row("sp")!!.state)
        // 绑定已换：worker 摘头解析出新 URL → lineageKey 失配 → .part/.resume 清件重下
        resolver.audioPlanHandler = { _, _ -> AudioPlan("http://fake/new-src", AudioPlan.TAG_NET) }
        var sawPartLen = -1L
        transport.handler = { _, part, onStart, _ ->
            sawPartLen = part.length()                     // 失配清件后应 0 长重下
            onStart(10)
            part.writeBytes(byteArrayOf(1, 2, 3))
            DownloadResult(3, 3, "audio/mpeg", null, "http://fake/new-src")
        }
        connectivity.unmetered = true
        manager.resume("sp")
        scope.advanceUntilIdle()
        assertEquals(DownloadState.COMPLETED, row("sp")!!.state)
        assertEquals(0L, sawPartLen)                       // 旧源残件未续传
    }

    @Test
    fun `bindingEvents - 不区分 Bound_Cleared 重复发射同径重下`() = runTest(scheduler) {
        val events = bindableManager()
        manager.enqueue(track("u1"), null)
        manager.enqueue(track("u2"), null)
        scope.advanceUntilIdle()
        assertEquals(DownloadState.COMPLETED, row("u1")!!.state)
        assertEquals(DownloadState.COMPLETED, row("u2")!!.state)
        connectivity.unmetered = false
        // 写口双发射（pick Bound / unbind Cleared）事件只载 trackId——同径消费
        events.tryEmit("u1")
        events.tryEmit("u2")
        scope.advanceUntilIdle()
        assertEquals(DownloadState.QUEUED, row("u1")!!.state)
        assertEquals(DownloadState.QUEUED, row("u2")!!.state)
        // 收敛后再发（如下一次写事件）仍同径——通道可复用
        connectivity.unmetered = true
        networkSignal.fire()                               // 计量翻转唤醒 pump（wifi 门重估）
        scope.advanceUntilIdle()
        assertEquals(DownloadState.COMPLETED, row("u1")!!.state)
        connectivity.unmetered = false
        events.tryEmit("u1")
        scope.advanceUntilIdle()
        assertEquals(DownloadState.QUEUED, row("u1")!!.state)
    }

    @Test
    fun `bindingEvents requireStates 守卫 - 删除方先赢条纹锁不复活+清位`() = runTest(scheduler) {
        val events = bindableManager()
        connectivity.unmetered = false
        dao.upsert(dlRow("gd2", DownloadState.COMPLETED, error = null))
        val inLock = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        // removeDownloads 锁内 byTrackId 挂起 → 条纹锁被删除方占住；
        // 事件消费读行（快照 COMPLETED）后 redownload 排在其后落锁——
        // 行已删 → requireStates 守卫 SKIPPED，已删曲不复活
        dao.byTrackIdHook = { id ->
            if (id == "gd2" && !inLock.isCompleted) {
                inLock.complete(Unit)
                release.await()
            }
        }
        val rm = async { manager.removeDownloads(listOf("gd2")) }
        inLock.await()
        events.tryEmit("gd2")
        scope.runCurrent()                                 // onBindingChanged 停在条纹锁上
        assertTrue(manager.isSourceTransitioning("gd2"))   // 锁等待期标记持位
        release.complete(Unit)
        dao.byTrackIdHook = null
        assertEquals(1, rm.await())                        // 删除方先赢锁删行
        scope.advanceUntilIdle()
        assertNull(row("gd2"))                             // SKIPPED 不复活
        assertFalse(manager.isSourceTransitioning("gd2"))  // SKIPPED 出路径同清位
    }

    @Test
    fun `bindingEvents 背压 - A 锁等待期 B 事件标记即时置位+独立重下`() = runTest(scheduler) {
        // R4-SF-1 钉：串行 collect 形态下 A 事件处理在飞（停在条纹锁上）
        // 会滞留 B 事件——标记不置位、重下不发起；派工形态下 B 独立推进
        val events = bindableManager()
        connectivity.unmetered = false
        dao.upsert(dlRow("a1", DownloadState.COMPLETED, error = null))
        dao.upsert(dlRow("b1", DownloadState.COMPLETED, error = null))
        // removeDownloads 锁内 byTrackId 挂起 → a1 条纹锁被删除方占住，
        // A 事件派工后停在其上；B 事件的行读另挂一门——可断言「B 已派工」
        val aInLock = CompletableDeferred<Unit>()
        val aRelease = CompletableDeferred<Unit>()
        val bRead = CompletableDeferred<Unit>()
        val bRelease = CompletableDeferred<Unit>()
        dao.byTrackIdHook = { id ->
            when {
                id == "a1" && !aInLock.isCompleted -> {
                    aInLock.complete(Unit)
                    aRelease.await()
                }
                id == "b1" && !bRead.isCompleted -> {
                    bRead.complete(Unit)
                    bRelease.await()
                }
            }
        }
        val rm = async { manager.removeDownloads(listOf("a1")) }
        aInLock.await()
        events.tryEmit("a1")
        events.tryEmit("b1")
        scope.runCurrent()
        // B 未被 A 滞留：collect 侧即时置位 + 处理协程已到行读
        //（串行 collect 形态下此两断言皆败——B 事件排在 A 处理完之后）
        assertTrue(manager.isSourceTransitioning("a1"))
        assertTrue(manager.isSourceTransitioning("b1"))
        assertTrue(bRead.isCompleted)
        bRelease.complete(Unit)
        scope.advanceUntilIdle()
        // B 走独立重下——a1 条纹锁不放行也已完成收敛
        assertEquals(DownloadState.QUEUED, row("b1")!!.state)
        assertFalse(manager.isSourceTransitioning("b1"))
        aRelease.complete(Unit)
        dao.byTrackIdHook = null
        assertEquals(1, rm.await())                        // 删除方先赢锁删行
        scope.advanceUntilIdle()
        // A 锁内复检行已删 → SKIPPED 不复活（requireStates 守卫同口径）
        assertNull(row("a1"))
        assertFalse(manager.isSourceTransitioning("a1"))
    }

    @Test
    fun `bindingEvents - 锁窗内 RUNNING→COMPLETED 转移仍重下 不 SKIPPED`() = runTest(scheduler) {
        // R4-SF-2 钉：事件快照 RUNNING → redownload 锁等待期 worker 正常
        // 收口翻 COMPLETED → 落锁守卫见 COMPLETED ∈ {COMPLETED,RUNNING}
        // 放行重下；旧单值相等守卫（requireState=RUNNING）会误判 SKIPPED，
        // 旧源工件永久喂回
        val events = bindableManager()
        val dlGate = CompletableDeferred<Unit>()
        transport.handler = { _, part, onStart, _ ->
            onStart(512)
            dlGate.await()                                 // 停 RUNNING 待放行
            part.writeBytes(ByteArray(512) { 1 })
            DownloadResult(512L, 512L, "audio/mpeg", null, "http://fake/rc")
        }
        manager.enqueue(track("rc"), "pl-rc")
        scope.advanceUntilIdle()
        assertEquals(DownloadState.RUNNING, row("rc")!!.state)
        connectivity.unmetered = false                     // 挡 pump——新 QUEUED 行定格
        // enqueue 幂等检查把 rc 条纹锁占住（锁内 byTrackId 挂起）——
        // redownload 排在其后等锁，构造「快照 RUNNING → 锁等待期 worker
        // 完成翻 COMPLETED → 落锁」的跨锁窗
        val inLock = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var gateArmed = true
        dao.byTrackIdHook = { id ->
            if (id == "rc" && gateArmed) {
                gateArmed = false
                inLock.complete(Unit)
                release.await()
            }
        }
        val enq = async { manager.enqueue(track("rc"), "pl2") }
        inLock.await()
        events.tryEmit("rc")
        scope.runCurrent()
        assertTrue(manager.isSourceTransitioning("rc"))    // 置位先于删件
        dlGate.complete(Unit)                              // worker 收口 RUNNING→COMPLETED
        scope.advanceUntilIdle()
        assertEquals(DownloadState.COMPLETED, row("rc")!!.state)
        release.complete(Unit)
        dao.byTrackIdHook = null
        assertEquals(EnqueueResult.ALREADY_DOWNLOADED, enq.await())
        scope.advanceUntilIdle()
        // 可动集放行 → 重下已发生（行转 QUEUED、旧工件已删）；SKIPPED
        // 形态下行滞留 COMPLETED + filePath 在案
        val r = row("rc")!!
        assertEquals(DownloadState.QUEUED, r.state)
        assertEquals("pl-rc", r.playlistId)                // playlistId=null 承被删行
        assertNull(r.filePath)
        assertFalse(manager.isSourceTransitioning("rc"))
    }

    @Test
    fun `CTO-1 源迁中标记 - 置位期 resolve 让位不落 file,收敛后短路恢复`() = runTest(scheduler) {
        val events = bindableManager()
        // 播放侧真 resolver——downloads 直持本 manager（LocalFileLocator
        // 承载 isSourceTransitioning 查询面）；bv_ id 端点直连不烧 song_url
        val api = FakeMeowSyncApi()
        api.songDownloadStatusHandler = { SongDownloadStatusResponse(200, null) }
        val urlResolver = StreamUrlResolver(
            music = MusicRepository(api, JsonUtil.json),
            downloads = manager,
            settings = testSettingsRepository(),
            connectivity = connectivity,
            registry = TrackRegistry(),
            baseUrlStore = FakeServerUrlProvider("http://srv.local/"),
            prober = testArtifactProber(api, FakeServerUrlProvider("http://srv.local/")),
        )
        manager.enqueue(track("bv_BV1ab"), null)
        scope.advanceUntilIdle()
        assertEquals(DownloadState.COMPLETED, row("bv_BV1ab")!!.state)
        assertTrue(urlResolver.resolve("bv_BV1ab").uri.startsWith("file:"))
        // 事件消费停在行读上——标记已置位、删件未动＝重物化先于删件的竞态窗
        val gate = CompletableDeferred<Unit>()
        val seen = CompletableDeferred<Unit>()
        dao.byTrackIdHook = { id ->
            if (id == "bv_BV1ab" && !seen.isCompleted) {
                seen.complete(Unit)
                gate.await()
            }
        }
        events.tryEmit("bv_BV1ab")
        scope.runCurrent()
        seen.await()
        assertTrue(manager.isSourceTransitioning("bv_BV1ab"))
        val during = async { urlResolver.resolve("bv_BV1ab") }
        scope.runCurrent()
        // 置位期本地件短路让位——落穿探测+provider 链，不返旧源 file://
        assertEquals(
            "http://srv.local/bilibili/stream?bvid=BV1ab&p=1&kind=audio",
            during.await().uri,
        )
        gate.complete(Unit)
        dao.byTrackIdHook = null
        scope.advanceUntilIdle()
        // 收敛：标记清位 + 新源重下完成 → file:// 短路自动恢复（喂新工件）
        assertFalse(manager.isSourceTransitioning("bv_BV1ab"))
        assertEquals(DownloadState.COMPLETED, row("bv_BV1ab")!!.state)
        assertTrue(urlResolver.resolve("bv_BV1ab").uri.startsWith("file:"))
    }

    @Test
    fun `removeDownloads 混合态批量删 + 缺行跳过`() = runTest(scheduler) {
        manager.enqueue(track("m1"), null)
        scope.advanceUntilIdle()
        assertEquals(DownloadState.COMPLETED, row("m1")!!.state)
        val audio = layout.audioFile("m1", "mp3")
        assertTrue(audio.exists())
        connectivity.unmetered = false
        dao.upsert(dlRow("m2", DownloadState.QUEUED, error = null))
        dao.upsert(dlRow("m3", DownloadState.FAILED))
        dao.upsert(dlRow("m4", DownloadState.PAUSED, error = null))
        val n = manager.removeDownloads(listOf("m1", "m2", "m3", "m4", "ghost"))
        scope.runCurrent()
        assertEquals(4, n)                                // ghost 缺行不计
        assertNull(row("m1"))
        assertNull(row("m2"))
        assertNull(row("m3"))
        assertNull(row("m4"))
        assertTrue(!audio.exists())
    }

    @Test
    fun `removeDownloads 在飞 worker join 后删`() = runTest(scheduler) {
        val gate = CompletableDeferred<Unit>()
        transport.handler = { _, part, onStart, _ ->
            onStart(10_000)
            part.writeBytes(byteArrayOf(7))
            gate.await()
            DownloadResult(1, 10_000, null, null, "http://fake")
        }
        manager.enqueue(track("mw"), null)
        scope.advanceUntilIdle()
        assertEquals(DownloadState.RUNNING, row("mw")!!.state)
        val n = manager.removeDownloads(listOf("mw"))
        scope.advanceUntilIdle()
        assertEquals(1, n)
        assertNull(row("mw"))
        assertTrue(!layout.partFile("mw").exists())
        assertEquals(1, transport.calls.get())
    }

    @Test
    fun `removeDownloads 空集与全缺行 → 0`() = runTest(scheduler) {
        assertEquals(0, manager.removeDownloads(emptyList()))
        assertEquals(0, manager.removeDownloads(listOf("ghost1", "ghost2")))
    }

    @Test
    fun `pump 摘头与 markRunning 间 pause → CAS 失败不复活 RUNNING`() = runTest(scheduler) {
        // 预置 QUEUED 行；markRunning CAS 判定瞬间先落 PAUSED（模拟 pause 抢先）
        dao.upsert(dlRow("z1", DownloadState.QUEUED, error = null))
        dao.markRunningHook = { id ->
            if (id == "z1") {
                dao.pauseIfActive(id, nowMs)
                dao.markRunningHook = null
            }
        }
        manager.enqueue(track("z1"), null)      // 幂等返回但会 wake pump
        scope.advanceUntilIdle()
        assertEquals(DownloadState.PAUSED, row("z1")!!.state)
        assertEquals(0, transport.calls.get())
    }

    @Test
    fun `pause 后在飞进度帧不复活 RUNNING`() = runTest(scheduler) {
        val gate = CompletableDeferred<Unit>()
        var progressCb: (suspend (Long, Long?) -> Unit)? = null
        transport.handler = { _, part, onStart, onProgress ->
            onStart(10_000)
            progressCb = onProgress
            part.writeBytes(byteArrayOf(9))
            gate.await()                        // 挂起直到 cancel
            DownloadResult(9, 10_000, null, null, "http://fake")
        }
        manager.enqueue(track("pp"), null)
        scope.advanceUntilIdle()
        assertEquals(DownloadState.RUNNING, row("pp")!!.state)
        manager.pause("pp")
        scope.advanceUntilIdle()
        assertEquals(DownloadState.PAUSED, row("pp")!!.state)
        // worker 已取消，但取消前发出的进度回调晚到——条件写须拒绝
        progressCb!!(5_000, 10_000)
        scope.runCurrent()
        val r = row("pp")!!
        assertEquals(DownloadState.PAUSED, r.state)
        assertEquals(0f, r.progress)
        assertEquals(0L, r.bytes)
    }

    @Test
    fun `RUNNING cancel 收敛后再 enqueue → 不双写 part`() = runTest(scheduler) {
        val gate = CompletableDeferred<Unit>()
        val attempt = AtomicInteger(0)
        transport.handler = { _, part, onStart, _ ->
            val n = attempt.incrementAndGet()
            onStart(10)
            if (n == 1) {
                part.writeBytes(byteArrayOf(9))     // 半截 .part
                gate.await()
            } else {
                part.writeBytes(byteArrayOf(7))     // 重下 1 字节
            }
            DownloadResult(1, 1, "audio/mpeg", null, "http://fake")
        }
        manager.enqueue(track("re"), null)
        scope.advanceUntilIdle()
        assertEquals(DownloadState.RUNNING, row("re")!!.state)
        // cancel 等 worker 收敛（join）后才删行删件——re-enqueue 不会与尾段竞写
        manager.cancel("re")
        scope.advanceUntilIdle()
        assertNull(row("re"))
        assertTrue(!layout.partFile("re").exists())
        manager.enqueue(track("re"), null)
        scope.advanceUntilIdle()
        assertEquals(DownloadState.COMPLETED, row("re")!!.state)
        assertEquals(2, attempt.get())
        // 重下工件是第二次写的单字节，非旧残件拼接
        assertArrayEquals(byteArrayOf(7), layout.audioFile("re", "mp3").readBytes())
    }

    @Test
    fun `cancelAll 清表清文件`() = runTest(scheduler) {
        manager.enqueueAll(listOf(track("a"), track("b")), "pl")
        scope.advanceUntilIdle()
        assertEquals(2, dao.rows.size)
        manager.cancelAll()
        scope.advanceUntilIdle()
        assertEquals(0, dao.rows.size)
        assertTrue(!layout.audioFile("a", "mp3").exists())
        assertTrue(!layout.audioFile("b", "mp3").exists())
    }

    /**
     * M3 钉测：`withAllOpsLocked` 全条纹获取段中途被取消——已得条纹须逆序
     * 放还，不得永久持有（旧实现获取环在 try 外，取消即把前 k-1 把锁死——
     * `purgeForServerSwitch` 再跑死在获取段=下载域死锁）。
     * 构造：byTrackIdHook 挂起使 `enqueue` 停在 per-id 锁内（占住某条
     * 纹 s>0）→ purge 顺序获取 0..63 必在 s 上挂起且已持 s 把 → cancel
     * → 第二次 purge 全程收敛（泄漏口径下会卡死在被弃守的条纹上）。
     */
    @Test
    fun `M3 全条纹锁获取段中途取消——已得条纹放还不死锁`() = runTest(scheduler) {
        val held = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        // 选条纹序号靠后的 id——purge 取锁序 0..63，占住 s>0 的条纹
        // 才能保证取消时 purge 已持多把（s==0 时无「已得」可泄）
        val heldId = (0..Int.MAX_VALUE).asSequence().map { "stripe-$it" }
            .first { (it.hashCode() and Int.MAX_VALUE) % TrackDownloadManager.OP_LOCK_STRIPES > 0 }
        val stripe = (heldId.hashCode() and Int.MAX_VALUE) % TrackDownloadManager.OP_LOCK_STRIPES
        assertTrue(stripe > 0)                          // s==0 时无「已得」可泄，测试会失去回归能力
        dao.byTrackIdHook = { id -> if (id == heldId) { held.complete(Unit); release.await() } }
        val enqueueJob = scope.launch { manager.enqueue(track(heldId), null) }
        scope.advanceUntilIdle()
        assertTrue(held.isCompleted)                    // enqueue 已持条纹挂 DAO 内

        val purge1 = scope.async { manager.purgeForServerSwitch() }
        scope.advanceUntilIdle()                        // purge 卡在条纹 s 的 lock() 上
        purge1.cancel()
        scope.advanceUntilIdle()
        assertTrue(purge1.isCancelled)                  // 取消确已落地（条纹 s 上被断）

        release.complete(Unit)                          // 放 enqueue 走完释放条纹 s
        scope.advanceUntilIdle()
        assertTrue(enqueueJob.isCompleted)
        dao.byTrackIdHook = null

        // 泄漏口径下 stripe[0..s-1] 已被弃守——本调用会死锁在获取段
        //（withTimeout 兜底把「死锁」翻译成断言失败而非挂死测试）
        val purge2 = scope.async {
            withTimeoutOrNull(10_000) { manager.purgeForServerSwitch() } != null
        }
        scope.advanceUntilIdle()
        assertTrue(
            "purgeForServerSwitch 未收敛——取消泄漏的条纹锁未被放还",
            purge2.await(),
        )
    }

    @Test
    fun `purge waits for queue selection and holds admission through migration tail`() = runTest(scheduler) {
        val selection = CompletableDeferred<Unit>()
        val finishSelection = CompletableDeferred<Unit>()
        dao.queuedReadHook = {
            dao.queuedReadHook = null
            selection.complete(Unit)
            finishSelection.await()
        }
        dao.markRunningHook = { id -> if (id == "old") awaitCancellation() }
        manager.enqueue(track("old"), null)
        runCurrent()
        assertTrue(selection.isCompleted)

        val entered = CompletableDeferred<Unit>()
        val purged = CompletableDeferred<Unit>()
        val finishMigration = CompletableDeferred<Unit>()
        val migration = async {
            manager.withServerSwitchBarrier { purge ->
                entered.complete(Unit)
                purge()
                purged.complete(Unit)
                finishMigration.await()
            }
        }
        runCurrent()
        assertFalse(entered.isCompleted)
        finishSelection.complete(Unit)
        runCurrent()
        assertTrue(purged.isCompleted)
        assertNull(row("old"))
        assertEquals(1, controller.starts.get())
        assertEquals(1, controller.stops.get())

        manager.enqueue(track("after"), null)
        runCurrent()
        assertEquals(DownloadState.QUEUED, row("after")?.state)
        assertEquals(0, transport.calls.get())
        finishMigration.complete(Unit)
        migration.await()
        runCurrent()
        assertEquals(DownloadState.COMPLETED, row("after")?.state)
    }

    @Test
    fun `purge joins worker before deleting a late part`() = runTest(scheduler) {
        val workerRunning = CompletableDeferred<Unit>()
        val workerCancelled = CompletableDeferred<Unit>()
        val finishWorker = CompletableDeferred<Unit>()
        val part = layout.partFile("in-flight")
        transport.handler = { _, _, _, _ ->
            try {
                workerRunning.complete(Unit)
                awaitCancellation()
            } finally {
                withContext(NonCancellable) {
                    workerCancelled.complete(Unit)
                    finishWorker.await()
                    part.writeText("late bytes")
                }
            }
        }
        manager.enqueue(track("in-flight"), null)
        runCurrent()
        assertTrue(workerRunning.isCompleted)

        val purge = async { manager.purgeForServerSwitch() }
        runCurrent()
        assertTrue(workerCancelled.isCompleted)
        assertFalse(purge.isCompleted)
        assertEquals(DownloadState.RUNNING, row("in-flight")?.state)
        finishWorker.complete(Unit)
        purge.await()
        assertNull(row("in-flight"))
        assertFalse(part.exists())
    }

    @Test
    fun `cold queued and stale downloads wait for persisted session before waking without enqueue`() = runTest(scheduler) {
        scope.cancel()
        scope = TestScope(scheduler)
        val base = "https://configured.test/"
        val audio = Url("${base}downloads/songs/example/file")
        settings.setServerUrl(base)
        assertNull(settings.pendingServerSwitch.first())
        val store = InMemoryCookieStore()
        SessionCookiesStorage(SessionCookies(store) { nowMs })
            .addCookie(audio, Cookie("ms_session", "persisted", path = "/"))
        val cookies = SessionCookies(store, { nowMs }, initiallyReady = false)
        val storage = SessionCookiesStorage(cookies)
        val sentCookies = mutableListOf<String?>()
        resolver.audioUrlHandler = { _, _ -> audio.toString() }
        val download = transport.handler
        transport.handler = { url, part, onStart, onProgress ->
            sentCookies += storage.get(Url(url)).singleOrNull()?.value
            download(url, part, onStart, onProgress)
        }
        dao.upsert(dlRow("queued", DownloadState.QUEUED))
        dao.upsert(dlRow("stale", DownloadState.RUNNING))
        newManager(credentialGeneration = cookies.readyCredentialGeneration)
        runCurrent()
        assertEquals(DownloadState.QUEUED, row("queued")?.state)
        assertEquals(DownloadState.QUEUED, row("stale")?.state)
        assertEquals(0, controller.starts.get())
        assertEquals(0, transport.calls.get())

        // The marker is still null: only the same gate the transport uses can wake the pump.
        cookies.finishServerSwitch()
        runCurrent()
        assertEquals(DownloadState.COMPLETED, row("queued")?.state)
        assertEquals(DownloadState.COMPLETED, row("stale")?.state)
        assertEquals(listOf("persisted", "persisted"), sentCookies)
    }

    @Test
    fun `closing credentials during a suspended queue read prevents stale admission`() = runTest(scheduler) {
        scope.cancel()
        scope = TestScope(scheduler)
        val cookies = SessionCookies(InMemoryCookieStore()) { nowMs }
        dao.upsert(dlRow("queued", DownloadState.QUEUED))
        val selected = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        dao.queuedReadHook = {
            dao.queuedReadHook = null
            selected.complete(Unit)
            release.await()
        }
        newManager(credentialGeneration = cookies.readyCredentialGeneration)
        runCurrent()
        assertTrue(selected.isCompleted)
        cookies.beginServerSwitch()
        release.complete(Unit)
        runCurrent()
        assertEquals(DownloadState.QUEUED, row("queued")?.state)
        assertEquals(0, controller.starts.get())
        assertEquals(0, transport.calls.get())
    }

    @Test
    fun `cold pending blocks queued and recovered rows after purge failure until replay`() = runTest(scheduler) {
        scope.cancel()
        scope = TestScope(scheduler)
        val target = "https://next.example/"
        val markerPath = File(tmp.newFolder("pending-ds"), "settings.preferences_pb").toOkioPath()
        // The Android FileStorage fallback uses File.renameTo, which can fail replacing a file on Windows.
        val ds = PreferenceDataStoreFactory.create(
            storage = OkioStorage(FileSystem.SYSTEM, PreferencesSerializer) { markerPath },
            scope = storeScope,
        )
        settings = SettingsRepository(ds, MapSharedPreferences())
        try {
            settings.setPendingServerSwitch(target)
            dao.upsert(dlRow("old-queued", DownloadState.QUEUED))
            dao.upsert(dlRow("old-running", DownloadState.RUNNING))
            val blocked = layout.resumePartFile("old-queued").apply { assertTrue(mkdir()) }
            val cookies = SessionCookies(InMemoryCookieStore(), { nowMs }, initiallyReady = false)
            newManager(credentialGeneration = cookies.readyCredentialGeneration)
            runCurrent()
            assertEquals(DownloadState.QUEUED, row("old-running")?.state)
            assertEquals(0, controller.starts.get())

            // Even if credentials are ready, the durable marker independently vetoes admission.
            cookies.finishServerSwitch()
            runCurrent()
            assertEquals(0, controller.starts.get())
            assertTrue(runCatching { manager.purgeForServerSwitch() }.exceptionOrNull() is IOException)
            runCurrent()
            assertEquals(target, settings.pendingServerSwitch.first())
            assertEquals(DownloadState.QUEUED, row("old-queued")?.state)
            assertEquals(0, controller.starts.get())
            assertTrue(blocked.delete())
            manager.purgeForServerSwitch()
            assertNull(row("old-queued"))
            assertNull(row("old-running"))

            // No enqueue wake: clearing the durable marker must wake the idle pump by itself.
            runCurrent()
            dao.upsert(dlRow("new", DownloadState.QUEUED))
            settings.setPendingServerSwitch(null)
            runCurrent()
            assertEquals(DownloadState.COMPLETED, row("new")?.state)
            assertEquals(1, transport.calls.get())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `retryFailed 只复活 FAILED`() = runTest(scheduler) {
        dao.upsert(dlRow("f1", DownloadState.FAILED))
        dao.upsert(dlRow("f2", DownloadState.FAILED))
        dao.upsert(dlRow("ok", DownloadState.COMPLETED))
        manager.retryFailed()
        scope.advanceUntilIdle()
        assertEquals(DownloadState.COMPLETED, row("f1")!!.state)   // 重跑完成
        assertEquals(DownloadState.COMPLETED, row("f2")!!.state)
        assertEquals(DownloadState.COMPLETED, row("ok")!!.state)
    }

    // ── 失败归因 ────────────────────────────────────────────────

    @Test
    fun `download start replan and failure logs never receive raw credentials or causes`() = runTest(scheduler) {
        scope.cancel()
        scope = TestScope(scheduler)
        val logs = mutableListOf<String>()
        val causes = mutableListOf<Throwable?>()
        newManager(logger = object : DownloadLogger {
            override fun info(msg: String) { logs += msg }
            override fun warn(msg: String, e: Throwable?) {
                logs += msg
                causes += e
            }
        })
        val signed = "https://USER_MARK@example.org/PATH_MARK?signature=QUERY_MARK#FRAGMENT_MARK"
        val malformed = "not a URL / MALFORMED_MARK"
        resolver.audioPlanHandler = { id, _ ->
            when {
                id == "http" -> AudioPlan(signed, AudioPlan.TAG_NET)
                transport.calls.get() == 0 -> AudioPlan(signed, "art:a")
                else -> AudioPlan(malformed, AudioPlan.TAG_NET)
            }
        }
        transport.handler = { url, _, _, _ ->
            when (transport.calls.get()) {
                1 -> throw DownloadHttpException(404, "HTTP_REASON_MARK $url")
                2 -> throw IOException("IO_MESSAGE_MARK $url", IOException("CAUSE_MARK"))
                else -> throw DownloadHttpException(503, "HTTP_REASON_MARK $url")
            }
        }
        manager.enqueue(track("fallback"), null)
        runCurrent()
        manager.enqueue(track("http"), null)
        runCurrent()

        assertEquals(3, transport.calls.get())
        assertEquals(DownloadState.FAILED, row("fallback")?.state)
        assertEquals("HTTP_503", row("http")?.error)
        assertTrue(logs.any { it.contains("https://[redacted]") })
        assertTrue(logs.any { it.contains("404") && it.contains("[redacted URL]") })
        assertTrue(logs.any { it.endsWith("error=IO") })
        assertTrue(logs.any { it.endsWith("error=HTTP_503") })
        assertFalse(logs.any { "_MARK" in it })
        assertEquals(listOf<Throwable?>(null, null), causes)
    }

    @Test
    fun `IO 失败 → FAILED（error）`() = runTest(scheduler) {
        transport.handler = { _, _, _, _ -> throw IOException("disk gone") }
        manager.enqueue(track("e"), null)
        scope.advanceUntilIdle()
        assertEquals(DownloadState.FAILED, row("e")!!.state)
        assertEquals("IO:disk gone", row("e")!!.error)
    }

    @Test
    fun `HTTP 失败码 → FAILED（HTTP_x）`() = runTest(scheduler) {
        transport.handler = { _, _, _, _ ->
            throw DownloadHttpException(503, "unavailable")
        }
        manager.enqueue(track("h5"), null)
        scope.advanceUntilIdle()
        assertEquals(DownloadState.FAILED, row("h5")!!.state)
        assertEquals("HTTP_503", row("h5")!!.error)
    }

    // ── D8：401+x-ms-auth:required → AUTH；裸 401 → HTTP_401 ──

    @Test
    fun `D8 401+authMarked → AUTH；裸 401 → HTTP_401`() = runTest(scheduler) {
        // 会话失效标记（x-ms-auth: required 经传输层提取进异常）才归 AUTH
        transport.handler = { _, _, _, _ ->
            throw DownloadHttpException(401, "unauthorized", authMarked = true)
        }
        manager.enqueue(track("h4a"), null)
        scope.advanceUntilIdle()
        assertEquals(DownloadState.FAILED, row("h4a")!!.state)
        assertEquals("AUTH", row("h4a")!!.error)

        // 裸 401（无标记——登录密码错/provider 直链鉴权等）不归 AUTH
        transport.handler = { _, _, _, _ ->
            throw DownloadHttpException(401, "unauthorized")
        }
        manager.enqueue(track("h4b"), null)
        scope.advanceUntilIdle()
        assertEquals("HTTP_401", row("h4b")!!.error)
    }

    @Test
    fun `存储不足 → FAILED（INSUFFICIENT_STORAGE）`() = runTest(scheduler) {
        val tight = DownloadLayout(filesDir) { 0L }
        val m = TrackDownloadManager(
            dao, transport, resolver, tight, settings, ConnectivityPortAdapter(connectivity),
            controller, networkSignal, scope, dispatcher, { nowMs }, readyGeneration,
        )
        m.enqueue(track("s"), null)
        scope.advanceUntilIdle()
        assertEquals(DownloadState.FAILED, row("s")!!.state)
        assertEquals("INSUFFICIENT_STORAGE", row("s")!!.error)
    }

    @Test
    fun `不可播归因 UNPLAYABLE`() = runTest(scheduler) {
        resolver.audioUrlHandler = { id, _ ->
            throw DownloadUnplayableException("UNLOCK_FAILED", id)
        }
        manager.enqueue(track("u"), null)
        scope.advanceUntilIdle()
        assertEquals(DownloadState.FAILED, row("u")!!.state)
        assertEquals("UNPLAYABLE:UNLOCK_FAILED", row("u")!!.error)
    }

    // ── 断网 → PAUSED(NETWORK) → 恢复自动回 QUEUED ─────────────

    @Test
    fun `断网失败记 PAUSED；回网自动复活`() = runTest(scheduler) {
        connectivity.onlineFlow.value = false
        transport.handler = { _, _, _, _ -> throw IOException("no route") }
        manager.enqueue(track("n"), null)
        scope.advanceUntilIdle()
        assertEquals(DownloadState.PAUSED, row("n")!!.state)
        assertEquals("NETWORK", row("n")!!.error)

        // 回网：恢复 handler + online 事件 → 自动 QUEUED 跑完
        transport.handler = FakeTransport().handler
        connectivity.onlineFlow.value = true
        scope.advanceUntilIdle()
        assertEquals(DownloadState.COMPLETED, row("n")!!.state)
    }

    @Test
    fun `用户手动 PAUSED 不因回网复活`() = runTest(scheduler) {
        dao.upsert(dlRow("m", DownloadState.PAUSED, error = null))
        connectivity.onlineFlow.value = false
        connectivity.onlineFlow.value = true
        scope.advanceUntilIdle()
        assertEquals(DownloadState.PAUSED, row("m")!!.state)
    }

    // ── Wi-Fi only 门 ──────────────────────────────────────────

    @Test
    fun `wifiOnly+计量子网 → 停留 QUEUED；unmetered 恢复`() = runTest(scheduler) {
        connectivity.unmetered = false
        manager.enqueue(track("wf"), null)
        scope.advanceUntilIdle()
        assertEquals(DownloadState.QUEUED, row("wf")!!.state)
        assertEquals(0, transport.calls.get())

        // 同网 metered→unmetered：isOnline 不变，靠 NetworkChangeSignal 唤醒
        connectivity.unmetered = true
        networkSignal.fire()
        scope.advanceUntilIdle()
        assertEquals(DownloadState.COMPLETED, row("wf")!!.state)
    }

    @Test
    fun `wifiOnly 关闭 → 计量子网照跑`() = runTest(scheduler) {
        settings.setWifiOnly(false)
        connectivity.unmetered = false
        manager.enqueue(track("nm"), null)
        scope.advanceUntilIdle()
        assertEquals(DownloadState.COMPLETED, row("nm")!!.state)
    }

    @Test
    fun `wifiOnly on→off 翻转唤醒计量子网上睡着的 pump`() = runTest(scheduler) {
        connectivity.unmetered = false
        manager.enqueue(track("wo"), null)
        scope.advanceUntilIdle()
        assertEquals(DownloadState.QUEUED, row("wo")!!.state)
        assertEquals(0, transport.calls.get())
        // 用户关开关只写 DataStore——wifiOnly watcher 须发 wake 唤醒 pump
        settings.setWifiOnly(false)
        scope.advanceUntilIdle()
        assertEquals(DownloadState.COMPLETED, row("wo")!!.state)
    }

    // ── LocalFileLocator 命中（§7.3） ──────────────────────────

    @Test
    fun `audioFile：COMPLETED+文件存在才命中`() = runTest(scheduler) {
        manager.enqueue(track("hit"), null)
        scope.advanceUntilIdle()
        assertNotNull(manager.audioFile("hit"))
        assertNull(manager.coverFile("hit"))     // 未配 cover → null

        // 文件被删 → miss
        manager.audioFile("hit")!!.delete()
        assertNull(manager.audioFile("hit"))
    }

    @Test
    fun `audioFile：非 COMPLETED 不命中`() = runTest(scheduler) {
        dao.upsert(dlRow("q", DownloadState.QUEUED))
        dao.upsert(dlRow("f", DownloadState.FAILED))
        assertNull(manager.audioFile("q"))
        assertNull(manager.audioFile("f"))
        assertNull(manager.audioFile("missing"))
        assertNotNull(manager.entry("q"))
        assertNull(manager.entry("missing"))
    }

    // ── 冷启动恢复（§11.4 recoverStaleStates） ─────────────────

    @Test
    fun `残留 RUNNING 行 → 冷启动回 QUEUED 并续跑`() = runTest(scheduler) {
        dao.upsert(dlRow("stale", DownloadState.RUNNING, error = null))
        val m = TrackDownloadManager(
            dao, transport, resolver, layout, settings, ConnectivityPortAdapter(connectivity),
            controller, networkSignal, scope, dispatcher, { nowMs }, readyGeneration,
        )
        scope.advanceUntilIdle()
        assertEquals(DownloadState.COMPLETED, row("stale")!!.state)
    }

    // ── F-01/R1 凭据持久化（downloads.trackJson → trackRefs 摘头回填） ──

    @Test
    fun `enqueue 随重排队落库 trackJson 凭据快照`() = runTest(scheduler) {
        connectivity.unmetered = false          // wifi 阻塞——行停 QUEUED 纯看入队写点
        manager.enqueue(
            Track(
                id = "qq_m7", name = "n", neteaseId = "777",
                qq = QqMeta(mid = "m7", mediaMid = "mm7"),
            ),
            "pl",
        )
        scope.runCurrent()
        val r = row("qq_m7")!!
        assertEquals(DownloadState.QUEUED, r.state)
        // v4 列随 enqueue 落库——解码还原完整凭据（恢复续跑的前提面）
        val decoded = JsonUtil.json.decodeFromString(Track.serializer(), r.trackJson!!)
        assertEquals("qq_m7", decoded.id)
        assertEquals("777", decoded.neteaseId)
        assertEquals("m7", decoded.qq?.mid)
        assertEquals("mm7", decoded.qq?.mediaMid)
    }

    @Test
    fun `冷启恢复：QUEUED 行 trackJson 回填——worker 拿完整 Track 凭据`() = runTest(scheduler) {
        // 模拟杀进程前落库的 QUEUED 行：trackJson 凭据在位、进程内 trackRefs 已失
        dao.upsert(
            dlRow("qq_m1", DownloadState.QUEUED, error = null).copy(
                trackJson = JsonUtil.json.encodeToString(
                    Track.serializer(),
                    Track(
                        id = "qq_m1", neteaseId = "777",
                        qq = QqMeta(mid = "m1", mediaMid = "mm1"),
                    ),
                ),
            ),
        )
        val seen = mutableListOf<Track?>()
        resolver.audioUrlHandler = { id, t -> seen += t; "http://fake/$id" }
        // 新实例 = 进程重启等价物（trackRefs 空）；原 manager 泵睡空队列不摘行
        TrackDownloadManager(
            dao, transport, resolver, layout, settings, ConnectivityPortAdapter(connectivity),
            controller, networkSignal, scope, dispatcher, { nowMs }, readyGeneration,
        )
        scope.advanceUntilIdle()
        assertEquals(DownloadState.COMPLETED, row("qq_m1")!!.state)
        // track!=null 即回填生效——id 前缀兜底产不出 neteaseId/mediaMid
        assertEquals(1, seen.size)
        assertEquals("777", seen[0]?.neteaseId)
        assertEquals("m1", seen[0]?.qq?.mid)
        assertEquals("mm1", seen[0]?.qq?.mediaMid)
    }

    @Test
    fun `存量行无 trackJson → id 前缀兜底行为不变`() = runTest(scheduler) {
        dao.upsert(dlRow("bv_BV9_p2", DownloadState.QUEUED, error = null))   // 迁移存量行 trackJson=null
        var seenTrack: Track? = Track(id = "sentinel")
        resolver.audioUrlHandler = { id, t -> seenTrack = t; "http://fake/$id" }
        TrackDownloadManager(
            dao, transport, resolver, layout, settings, ConnectivityPortAdapter(connectivity),
            controller, networkSignal, scope, dispatcher, { nowMs }, readyGeneration,
        )
        scope.advanceUntilIdle()
        assertNull(seenTrack)   // 无凭据 → 仍按 id 前缀解析（行为零回退）
        assertEquals(DownloadState.COMPLETED, row("bv_BV9_p2")!!.state)
    }

    @Test
    fun `坏 trackJson 载荷与错位行 → decode 跳过走 id 前缀兜底`() = runTest(scheduler) {
        // 降级面钉测：trackJson 在场的两种作废形态——runCatching 吞坏载荷、
        // it.id==row.trackId 拦错位行——均不触 putIfAbsent，凭据缺席兜底不变
        dao.upsert(
            dlRow("bv_BV9_p3", DownloadState.QUEUED, error = null)
                .copy(trackJson = "{not-json"),
        )
        dao.upsert(
            dlRow("yt_x1", DownloadState.QUEUED, error = null).copy(
                trackJson = JsonUtil.json.encodeToString(
                    Track.serializer(),
                    Track(id = "yt_OTHER"),   // 解码成功但 id 错位 → takeIf 跳过
                ),
            ),
        )
        val seen = mutableListOf<Pair<String, Track?>>()
        resolver.audioUrlHandler = { id, t -> seen += id to t; "http://fake/$id" }
        TrackDownloadManager(
            dao, transport, resolver, layout, settings, ConnectivityPortAdapter(connectivity),
            controller, networkSignal, scope, dispatcher, { nowMs }, readyGeneration,
        )
        scope.advanceUntilIdle()
        assertEquals(2, seen.size)
        assertTrue(seen.all { it.second == null })   // 两行均走 id 前缀兜底
        assertEquals(DownloadState.COMPLETED, row("bv_BV9_p3")!!.state)
        assertEquals(DownloadState.COMPLETED, row("yt_x1")!!.state)
    }

    @Test
    fun `trackRefs 在场凭据不被 trackJson 解码副本顶替`() = runTest(scheduler) {
        // 同进程 enqueue 已把凭据写进 trackRefs；摘头回填仅缺席生效——
        // worker 必须拿到 enqueue 原实例（同一引用），非 JSON 解码副本
        val track = Track(id = "qq_m3", qq = QqMeta(mid = "m3", mediaMid = "mm3"))
        var seen: Track? = null
        resolver.audioUrlHandler = { id, t -> seen = t; "http://fake/$id" }
        manager.enqueue(track, null)
        scope.advanceUntilIdle()
        assertEquals(DownloadState.COMPLETED, row("qq_m3")!!.state)
        assertTrue(seen === track)
    }

    @Test
    fun `FAILED 终态清凭据后 resume 重跑——trackJson 再回填`() = runTest(scheduler) {
        val seen = mutableListOf<Track?>()
        resolver.audioUrlHandler = { id, t -> seen += t; "http://fake/$id" }
        transport.handler = { _, _, _, _ -> throw IOException("boom") }
        manager.enqueue(
            Track(id = "qq_m9", qq = QqMeta(mid = "m9", mediaMid = "mm9")),
            null,
        )
        scope.advanceUntilIdle()
        assertEquals(DownloadState.FAILED, row("qq_m9")!!.state)   // 在线 IO 败 → FAILED 非 PAUSED
        assertEquals(1, seen.size)
        // trackRefs 随 FAILED 收口已清；行内 trackJson 保留——resume 回队
        // 经摘头回填再补水（纯 bootstrap 回填盖不住的本进程形态）
        manager.resume("qq_m9")
        scope.advanceUntilIdle()
        assertEquals(2, seen.size)
        assertEquals("mm9", seen[1]?.qq?.mediaMid)
        assertTrue(seen[1] !== seen[0])   // 回填产物=trackJson 解码新实例（非残留旧引用）
    }

    // ── 副工件失败不置 FAILED（§11.3 流程 4） ──────────────────

    @Test
    fun `cover 失败仅记备注；lyrics 仍落位`() = runTest(scheduler) {
        resolver.cover = RemoteArtifact.Url("http://fake/cover-bad")
        resolver.lyrics = RemoteArtifact.Text("[00:00.00]ok")
        val audioHandler = transport.handler
        transport.handler = { url, part, onStart, onProgress ->
            if (url.contains("cover-bad")) throw IOException("cover 404")
            audioHandler(url, part, onStart, onProgress)
        }
        manager.enqueue(track("mix"), null)
        scope.advanceUntilIdle()
        val r = row("mix")!!
        assertEquals(DownloadState.COMPLETED, r.state)
        assertNull(r.coverPath)
        assertNotNull(r.lyricsPath)
        assertTrue(r.error!!.contains("cover:"))
    }

    @Test
    fun `并发度门 2：第三首排队等槽位`() = runTest(scheduler) {
        val gates = Array(2) { CompletableDeferred<Unit>() }
        var callIdx = AtomicInteger(0)
        transport.handler = { _, part, onStart, _ ->
            val i = callIdx.getAndIncrement()
            onStart(100)
            if (i < 2) gates[i].await()
            part.writeBytes(byteArrayOf(1))
            DownloadResult(1, 1, null, null, "http://fake")
        }
        manager.enqueueAll(listOf(track("j0"), track("j1"), track("j2")), null)
        scope.advanceUntilIdle()
        // 两首 RUNNING、第三首 QUEUED
        val states = listOf("j0", "j1", "j2").map { row(it)!!.state }
        assertEquals(2, states.count { it == DownloadState.RUNNING })
        assertEquals(1, states.count { it == DownloadState.QUEUED })
        gates[0].complete(Unit)
        scope.advanceUntilIdle()
        assertEquals(DownloadState.COMPLETED, row("j0")!!.state)
        assertEquals(DownloadState.COMPLETED, row("j2")!!.state)
        gates[1].complete(Unit)
        scope.advanceUntilIdle()
        assertEquals(3, dao.rows.values.count { it.state == DownloadState.COMPLETED })
    }

    // ── D1：陈旧 worker 迟到失败帧不盖 QUEUED ────────────────────

    @Test
    fun `D1 pause→resume 后陈旧 worker 迟到失败帧不盖 QUEUED 行`() = runTest(scheduler) {
        val release = CompletableDeferred<Unit>()
        val attempt = AtomicInteger(0)
        transport.handler2 = { _, part, onStart, _ ->
            val n = attempt.incrementAndGet()
            onStart(10, 10)
            if (n == 1) {
                // 挂 NonCancellable 段：pause 的 job.cancel() 解不开此等待——
                // 构造「resume 先落 QUEUED、陈旧 worker 失败帧后到」窗
                withContext(NonCancellable) { release.await() }
                throw IOException("stale-fail")
            }
            part.writeBytes(byteArrayOf(7))
            DownloadResult(1, 1, "audio/mpeg", null, "http://fake")
        }
        manager.enqueue(track("d1"), null)
        scope.advanceUntilIdle()
        assertEquals(DownloadState.RUNNING, row("d1")!!.state)

        manager.pause("d1")          // PAUSED + job.cancel()（陈旧 worker 仍挂起）
        scope.advanceUntilIdle()
        assertEquals(DownloadState.PAUSED, row("d1")!!.state)
        manager.resume("d1")         // QUEUED——所有权已转移
        scope.runCurrent()
        assertEquals(DownloadState.QUEUED, row("d1")!!.state)

        // 陈旧 worker 失败帧此刻才落地：WHERE=RUNNING 条件写须 0 命中——
        // 旧 WHERE 含 QUEUED 会把新排队盖成 FAILED（陈旧覆写缺陷）
        release.complete(Unit)
        scope.advanceUntilIdle()
        assertEquals(DownloadState.COMPLETED, row("d1")!!.state)
        assertEquals(2, transport.calls.get())     // 新 worker 摘头重跑成功
    }

    // ── D3：不可信端口抛异常不泄漏槽位 ───────────────────────────

    @Test
    fun `D3 ensureForeground 抛异常——任务照跑且收尾 requestStop 仍发`() = runTest(scheduler) {
        controller.startError = IllegalStateException("fgs denied")
        manager.enqueue(track("d3"), null)
        scope.advanceUntilIdle()
        // 旧实现：ensureForeground 抛在 invokeOnCompletion 注册之前——
        // 槽位泄漏、requestStop 永不发；现回调紧贴 launch 注册+端口隔离
        assertEquals(DownloadState.COMPLETED, row("d3")!!.state)
        assertEquals(1, controller.starts.get())
        assertEquals(1, controller.stops.get())
    }

    // ── D4：206 续传存储门按剩余量判 ─────────────────────────────

    @Test
    fun `D4 206 续传存储门按剩余量——大 prefix 不误毙 INSUFFICIENT_STORAGE`() = runTest(scheduler) {
        // 可用空间恰好够「剩余量」+64MB、不够「全长」+64MB——全长判会误毙
        val tight = DownloadLayout(filesDir) { 100L + DownloadLayout.MIN_FREE_MARGIN }
        val m = TrackDownloadManager(
            dao, transport, resolver, tight, settings, ConnectivityPortAdapter(connectivity),
            controller, networkSignal, scope, dispatcher, { nowMs }, readyGeneration,
        )
        transport.handler2 = { _, part, onStart, onProgress ->
            // 模拟 206：盘上 prefix 900（含进 total）+ 本次余量 100
            part.parentFile?.mkdirs()
            part.writeBytes(ByteArray(1000) { 2 })
            onStart(1000, 100)
            onProgress(1000, 1000)
            DownloadResult(1000, 1000, "audio/mpeg", null, "http://fake")
        }
        m.enqueue(track("d4"), null)
        scope.advanceUntilIdle()
        val r = row("d4")!!
        assertEquals(DownloadState.COMPLETED, r.state)      // 不误判存储不足
        assertEquals(1000L, r.totalBytes)                    // DB 落库仍是资源全长
    }

    @Test
    fun `D4 余量仍超空间 → INSUFFICIENT_STORAGE 语义不变`() = runTest(scheduler) {
        // remaining=100 都放不下 → 正常撞墙（门未被放松）
        val tight = DownloadLayout(filesDir) { DownloadLayout.MIN_FREE_MARGIN - 1 }
        val m = TrackDownloadManager(
            dao, transport, resolver, tight, settings, ConnectivityPortAdapter(connectivity),
            controller, networkSignal, scope, dispatcher, { nowMs }, readyGeneration,
        )
        transport.handler2 = { _, _, onStart, _ ->
            onStart(1000, 100)
            DownloadResult(0, 1000, null, null, "http://fake")
        }
        m.enqueue(track("d4b"), null)
        scope.advanceUntilIdle()
        assertEquals(DownloadState.FAILED, row("d4b")!!.state)
        assertEquals("INSUFFICIENT_STORAGE", row("d4b")!!.error)
    }

    // ── D5：用户 pause 清 NETWORK 残留 ───────────────────────────

    @Test
    fun `D5 worker 断网 PAUSED 先于用户 pause——error 清零且回网不复活`() = runTest(scheduler) {
        connectivity.onlineFlow.value = false
        transport.handler = { _, _, _, _ -> throw IOException("no route") }
        manager.enqueue(track("d5"), null)
        scope.advanceUntilIdle()
        // worker 断网记账先落 PAUSED(NETWORK)
        assertEquals(DownloadState.PAUSED, row("d5")!!.state)
        assertEquals("NETWORK", row("d5")!!.error)

        // 用户 pause（pauseIfActive=0 的路径）——NETWORK 残留须清零，
        // 否则 onOnline 会把用户明确要停的行当断网暂停复活
        manager.pause("d5")
        scope.advanceUntilIdle()
        assertEquals(DownloadState.PAUSED, row("d5")!!.state)
        assertNull(row("d5")!!.error)

        transport.handler = FakeTransport().handler   // 恢复成功路径
        connectivity.onlineFlow.value = true
        scope.advanceUntilIdle()
        assertEquals(DownloadState.PAUSED, row("d5")!!.state)   // 不复活
        assertEquals(1, transport.calls.get())                    // 无重跑
    }

    // ── D6：worker 尾段 notes 条件写不复活已删行 ────────────────

    @Test
    fun `D6 complete 与 notes 写之间行被删——条件写命中 0 不复活`() = runTest(scheduler) {
        resolver.cover = RemoteArtifact.Url("http://fake/cover-bad")
        val audioHandler = transport.handler
        transport.handler = { url, part, onStart, onProgress ->
            if (url.contains("cover-bad")) throw IOException("cover 404")
            audioHandler(url, part, onStart, onProgress)
        }
        // 行翻 COMPLETED 后立即被删（模拟并发 cancel/clear 落在收尾窗）；
        // staleRead 供 COMPLETED 删前快照——若尾段回到「读-改-写」upsert，
        // 竞读会把整行写回复活（本测在旧实现下必红）；条件 UPDATE 命中 0 不写
        dao.postCompleteHook = { id ->
            dao.staleRead = dao.rows[id]
            dao.deleteById(id)
        }
        manager.enqueue(track("d6"), null)
        scope.advanceUntilIdle()
        assertNull(row("d6"))
    }

    // ── D7：FAILED 行 .part 受冷启动 reap 保护 ──────────────────

    @Test
    fun `D7 FAILED 行 part 残件受 reap 保护——retry 续传凭据不被收割`() = runTest(scheduler) {
        nowMs = 100_000_000_000L
        layout.ensureDirs()
        val keep = layout.partFile("d7").apply {
            writeBytes(byteArrayOf(9))
            setLastModified(1L)                         // 超龄残件
        }
        val orphan = layout.partFile("d7dead").apply {
            writeBytes(byteArrayOf(9))
            setLastModified(1L)
        }
        dao.upsert(dlRow("d7", DownloadState.FAILED, error = "HTTP_500"))
        newManager()        // 重建触发 bootstrap → reapOrphanPartsGuarded
        scope.advanceUntilIdle()
        assertTrue(keep.exists())       // FAILED 行 .part 保留
        assertFalse(orphan.exists())    // 无引用孤儿件照收
    }

    // ── D9：COMPLETED 行工件缺失再 enqueue 自愈 ──────────────────

    @Test
    fun `D9 COMPLETED 行工件被外删——再 enqueue 重排队而非幂等早退`() = runTest(scheduler) {
        assertEquals(EnqueueResult.ENQUEUED, manager.enqueue(track("d9"), null))
        scope.advanceUntilIdle()
        assertEquals(DownloadState.COMPLETED, row("d9")!!.state)
        val audio = layout.audioFile("d9", "mp3")
        assertTrue(audio.exists())

        audio.delete()                                   // 工件被外删
        assertEquals(EnqueueResult.ENQUEUED, manager.enqueue(track("d9"), "plx"))
        scope.advanceUntilIdle()
        val r = row("d9")!!
        assertEquals(DownloadState.COMPLETED, r.state)
        assertTrue(audio.exists())                       // 重新落位
        assertEquals("plx", r.playlistId)                // 重排队路径带新歌单
        assertEquals(2, transport.calls.get())           // 真重跑

        // filePath=null 幽灵 COMPLETED 行同路径自愈
        dao.upsert(dlRow("g9", DownloadState.COMPLETED))
        assertEquals(EnqueueResult.ENQUEUED, manager.enqueue(track("g9"), null))
        scope.advanceUntilIdle()
        assertEquals(DownloadState.COMPLETED, row("g9")!!.state)
        assertNotNull(row("g9")!!.filePath)
    }

    // ── S19：QUEUED/RUNNING 行幂等入队补登 playlistId ───────────

    @Test
    fun `S19 QUEUED 行补登 playlistId——状态不回拨且 FIFO 序不动`() = runTest(scheduler) {
        connectivity.unmetered = false                  // 堵 pump——稳定停 QUEUED
        dao.upsert(dlRow("s19", DownloadState.QUEUED, error = null).copy(updatedAt = 7))
        manager.enqueue(track("s19"), "pl9")
        scope.runCurrent()
        val r = row("s19")!!
        assertEquals("pl9", r.playlistId)               // 条件补登
        assertEquals(DownloadState.QUEUED, r.state)    // 不回拨
        assertEquals(7L, r.updatedAt)                   // updatedAt 不 bump——不挤队尾
    }

    @Test
    fun `S19 RUNNING 行补登 playlistId——在飞不回拨完成后保留`() = runTest(scheduler) {
        val gate = CompletableDeferred<Unit>()
        transport.handler = { _, part, onStart, _ ->
            onStart(10)
            gate.await()
            part.writeBytes(byteArrayOf(1))
            DownloadResult(1, 1, null, null, "http://fake")
        }
        manager.enqueue(track("s19r"), null)            // 单曲先入队
        scope.advanceUntilIdle()
        assertEquals(DownloadState.RUNNING, row("s19r")!!.state)
        assertNull(row("s19r")!!.playlistId)

        manager.enqueue(track("s19r"), "plR")           // 歌单批量入队晚到
        scope.runCurrent()
        assertEquals("plR", row("s19r")!!.playlistId)   // 条件补登生效
        assertEquals(DownloadState.RUNNING, row("s19r")!!.state)

        gate.complete(Unit)
        scope.advanceUntilIdle()
        assertEquals(DownloadState.COMPLETED, row("s19r")!!.state)
        assertEquals("plR", row("s19r")!!.playlistId)   // 完成收口不丢登记
    }

    // ── N5：markComplete 防御 —— 无 filePath 行拒绝回拨 ─────────

    @Test
    fun `N5 markComplete 拒绝无 filePath 行——不造幽灵 COMPLETED`() = runTest(scheduler) {
        dao.upsert(dlRow("n5", DownloadState.PAUSED, error = null))   // filePath=null
        manager.markComplete("n5")
        scope.advanceUntilIdle()
        assertEquals(DownloadState.PAUSED, row("n5")!!.state)
    }

    // ── N10：resolver 副工件解析异常只记备注 ─────────────────────

    @Test
    fun `N10 resolver cover_lyrics 解析抛异常——记备注不置 FAILED`() = runTest(scheduler) {
        resolver.coverError = IllegalStateException("resolver boom")
        resolver.lyricsError = IllegalStateException("lrc boom")
        manager.enqueue(track("n10"), null)
        scope.advanceUntilIdle()
        val r = row("n10")!!
        assertEquals(DownloadState.COMPLETED, r.state)
        assertNull(r.coverPath)
        assertNull(r.lyricsPath)
        assertTrue(r.error!!.contains("cover:"))
        assertTrue(r.error!!.contains("lrc:"))
    }

    // ── F2：enqueue 结果分级（单曲入口提示映射键） ──────────────────

    @Test
    fun `F2 幽灵 COMPLETED 行（行在件亡）→ ENQUEUED 重排队`() = runTest(scheduler) {
        connectivity.unmetered = false                 // 堵 pump——看行态不看跑完
        dao.upsert(dlRow("gh", DownloadState.COMPLETED, error = null))   // filePath=null 幽灵
        assertEquals(EnqueueResult.ENQUEUED, manager.enqueue(track("gh"), null))
        scope.runCurrent()
        val r = row("gh")!!
        assertEquals(DownloadState.QUEUED, r.state)
        assertNull(r.filePath)                          // 工件路径随重排清零
    }

    @Test
    fun `F2 完好 COMPLETED 行 → ALREADY_DOWNLOADED 且行零扰动`() = runTest(scheduler) {
        connectivity.unmetered = false
        File(filesDir, "downloads/f2.mp3").apply {
            parentFile?.mkdirs()
            writeBytes(byteArrayOf(1))
        }
        dao.upsert(
            dlRow("f2", DownloadState.COMPLETED, error = null).copy(
                filePath = "downloads/f2.mp3", progress = 1f,
                downloadedAt = 9, updatedAt = 9,
            ),
        )
        assertEquals(EnqueueResult.ALREADY_DOWNLOADED, manager.enqueue(track("f2"), null))
        scope.runCurrent()
        val r = row("f2")!!
        assertEquals(DownloadState.COMPLETED, r.state)
        assertEquals(1f, r.progress)
        assertEquals(9L, r.updatedAt)                  // 无 progress/updatedAt 扰动
        assertEquals(0, transport.calls.get())         // 无新任务拉起
    }

    @Test
    fun `F2 完好 COMPLETED 行 playlistId 条件补登——仅空位不盖已有值`() = runTest(scheduler) {
        connectivity.unmetered = false
        File(filesDir, "downloads/f2b.mp3").apply {
            parentFile?.mkdirs()
            writeBytes(byteArrayOf(1))
        }
        dao.upsert(
            dlRow("f2b", DownloadState.COMPLETED, error = null).copy(
                filePath = "downloads/f2b.mp3", progress = 1f, updatedAt = 9,
            ),
        )
        assertEquals(EnqueueResult.ALREADY_DOWNLOADED, manager.enqueue(track("f2b"), "plC"))
        scope.runCurrent()
        assertEquals("plC", row("f2b")!!.playlistId)   // 空位条件补登（stable 行整行 upsert）
        // 已有值不盖
        assertEquals(EnqueueResult.ALREADY_DOWNLOADED, manager.enqueue(track("f2b"), "plOther"))
        scope.runCurrent()
        assertEquals("plC", row("f2b")!!.playlistId)
    }

    @Test
    fun `F2 QUEUED_RUNNING_PAUSED 行幂等分级——提示映射键`() = runTest(scheduler) {
        connectivity.unmetered = false
        dao.upsert(dlRow("fq", DownloadState.QUEUED, error = null).copy(updatedAt = 7))
        assertEquals(EnqueueResult.ALREADY_QUEUED, manager.enqueue(track("fq"), "plQ"))
        scope.runCurrent()
        assertEquals("plQ", row("fq")!!.playlistId)    // 活跃行条件补登
        assertEquals(7L, row("fq")!!.updatedAt)        // 不 bump——FIFO 序不动

        dao.upsert(dlRow("fp", DownloadState.PAUSED, error = null))
        assertEquals(EnqueueResult.PAUSED, manager.enqueue(track("fp"), null))

        dao.upsert(dlRow("fr", DownloadState.RUNNING, error = null))
        assertEquals(EnqueueResult.ALREADY_QUEUED, manager.enqueue(track("fr"), null))
    }

    // ── N-c：markComplete 写 COMPLETED 清 error ──────────────────

    @Test
    fun `N-c markComplete 落 COMPLETED 清 error——PAUSED(NETWORK) 不残留`() = runTest(scheduler) {
        File(filesDir, "downloads/nc.mp3").apply {
            parentFile?.mkdirs()
            writeBytes(byteArrayOf(1))
        }
        dao.upsert(
            dlRow("nc", DownloadState.PAUSED, error = "NETWORK")
                .copy(filePath = "downloads/nc.mp3"),
        )
        manager.markComplete("nc")
        scope.advanceUntilIdle()
        val r = row("nc")!!
        assertEquals(DownloadState.COMPLETED, r.state)
        assertNull(r.error)
    }

    // ── N-e：totalBytes 非正值进度帧记 0f ──────────────────

    @Test
    fun `N-e totalBytes 非正值的进度帧记 0f——不产 NaN 假满`() = runTest(scheduler) {
        val gate = CompletableDeferred<Unit>()
        transport.handler = { _, part, onStart, onProgress ->
            onStart(0)                       // 总长 0——旧式一参口
            onProgress(64, 0)                // total=0：旧算 64/0=+Inf→coerce 假满
            part.writeBytes(byteArrayOf(1))
            gate.await()
            DownloadResult(1, 1, null, null, "http://fake")
        }
        manager.enqueue(track("ne"), null)
        scope.advanceUntilIdle()
        val r = row("ne")!!
        assertEquals(DownloadState.RUNNING, r.state)
        assertEquals(0f, r.progress)         // total<=0 → 0f（非 +Inf/NaN）
        gate.complete(Unit)
        scope.advanceUntilIdle()
        assertEquals(DownloadState.COMPLETED, row("ne")!!.state)
    }

    // ── 进度写不搅动 updatedAt DESC 排序键（并行 RUNNING 换位闪烁回归钉） ──

    @Test
    fun `两行 RUNNING 交替进度写——observeAll DESC 序不换位`() = runTest(scheduler) {
        dao.upsert(dlRow("pa", DownloadState.RUNNING, error = null).copy(updatedAt = 2))
        dao.upsert(dlRow("pb", DownloadState.RUNNING, error = null).copy(updatedAt = 1))
        assertEquals(listOf("pa", "pb"), dao.all().map { it.trackId })
        // 双 worker 节奏交替落帧——旧语义每写 bump updatedAt，DESC 序每 tick 互换
        repeat(4) { i ->
            assertEquals(1, dao.updateProgressIfRunning("pa", (i + 1) / 10f, (i + 1) * 100L, 1000L))
            assertEquals(1, dao.updateProgressIfRunning("pb", (i + 1) / 10f, (i + 1) * 100L, 1000L))
        }
        val observed = dao.observeAll().first()
        assertEquals(listOf("pa", "pb"), observed.map { it.trackId })
        assertEquals(listOf(2L, 1L), observed.map { it.updatedAt })   // 排序键零扰动
        assertEquals(0.4f, row("pa")!!.progress)                      // 进度值照常落
        assertEquals(400L, row("pb")!!.bytes)
    }

    // ── F1：wakelock/FGS check-then-act 竞序 ──────────────────

    @Test
    fun `F1 末位 worker 收尾与新 worker 入位互斥——wakelock 不剥脱`() = runTest {
        // 真线程复现 sandwich 交错（虚拟时钟单线程无此窗）：计数 fake
        // wakelock + 挂门 requestStop 停在「isEmpty→release」临界区中段——
        // 新 worker 的 put+acquire 必须等锁，不得插进 release 之前。
        // 旧实现无锁交错下 acquire2 抢在 release1 前 → W2 裸跑被剥脱。
        val events = java.util.concurrent.CopyOnWriteArrayList<String>()
        val stopGate = java.util.concurrent.CountDownLatch(1)
        val stopEntered = java.util.concurrent.CountDownLatch(1)
        val w2Gate = java.util.concurrent.CountDownLatch(1)
        val wl = object : DownloadWakeLock {
            val acquires = AtomicInteger(0)
            val releases = AtomicInteger(0)
            override fun acquire() { acquires.incrementAndGet(); events += "wl_acquire" }
            override fun release() { releases.incrementAndGet(); events += "wl_release" }
        }
        val ctl = object : DownloadServiceController {
            val starts = AtomicInteger(0)
            val stops = AtomicInteger(0)
            override fun ensureForeground() { starts.incrementAndGet(); events += "fg_start" }
            override fun requestStop() {
                stops.incrementAndGet(); events += "fg_stop"
                stopEntered.countDown()
                assertTrue(stopGate.await(10, java.util.concurrent.TimeUnit.SECONDS))
            }
        }
        // pump/observer 跑真线程单 executor；worker 走 Default——DataStore
        // 挂起读须绑真 dispatcher（测试 scheduler 驱动不到真线程上的挂起）
        val pumpExecutor = java.util.concurrent.Executors.newSingleThreadExecutor()
        val realStoreScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val ds = PreferenceDataStoreFactory.create(scope = realStoreScope) {
            File(tmp.newFolder("ds-race"), "race.preferences_pb")
        }
        val pumpScope = CoroutineScope(SupervisorJob() + pumpExecutor.asCoroutineDispatcher())
        val raceManager = TrackDownloadManager(
            dao = SynchronizedDownloadDao(dao),
            transport = transport,
            planResolver = resolver,
            layout = layout,
            settings = SettingsRepository(ds, MapSharedPreferences()),
            connectivity = ConnectivityPortAdapter(connectivity),
            serviceController = ctl,
            networkSignal = networkSignal,
            scope = pumpScope,
            workerDispatcher = Dispatchers.Default,
            clock = { nowMs },
            readyCredentialGeneration = readyGeneration,
            wakeLock = wl,
        )
        try {
            transport.handler = { _, part, onStart, _ ->
                onStart(10)
                part.writeBytes(byteArrayOf(1))
                DownloadResult(1, 1, null, null, "http://fake")
            }
            raceManager.enqueue(track("w1"), null)
            // W1 完成 → completion 收尾段停在 requestStop（remove+isEmpty 已过）
            assertTrue(stopEntered.await(10, java.util.concurrent.TimeUnit.SECONDS))
            transport.handler = { _, part, onStart, _ ->
                onStart(10)
                w2Gate.await()
                part.writeBytes(byteArrayOf(1))
                DownloadResult(1, 1, null, null, "http://fake")
            }
            raceManager.enqueue(track("w2"), null)
            Thread.sleep(300)    // 给泵线程到达锁的时间——P 段必须被挡在 C 段之后
            assertEquals("W2 入位不得越过收尾临界区", 1, wl.acquires.get())
            assertEquals(0, wl.releases.get())
            stopGate.countDown()                     // C 续跑：requestStop 返回 → release
            awaitUntil { wl.acquires.get() == 2 }    // P 段获锁：put+size==1→acquire
            w2Gate.countDown()                       // W2 放行 → 完成收尾
            awaitUntil { wl.releases.get() == 2 }
            // 终态平衡：两批各一对 acquire/release——计数永不为负
            assertEquals(2, wl.acquires.get())
            assertEquals(2, wl.releases.get())
            assertEquals(2, ctl.starts.get())
            assertEquals(2, ctl.stops.get())
            // 顺序钉：首个 release 必须先于第二个 acquire（旧实现交错下
            // acquire2 抢在 release1 前——W2 期锁净额归零被剥脱）
            val rel1 = events.indexOf("wl_release")
            val acq2 = events.lastIndexOf("wl_acquire")
            assertTrue("release 必须先于第二个 acquire（events=$events)", rel1 in 0 until acq2)
        } finally {
            pumpScope.cancel()
            realStoreScope.cancel()
            pumpExecutor.shutdownNow()
        }
    }

    // ── local-file-shortcut：.src 血缘 + 工件 404 重 plan ────────────

    private fun seedPart(id: String, marker: String? = null) {
        layout.ensureDirs()
        layout.partFile(id).writeBytes(byteArrayOf(1, 2, 3))
        layout.resumePartFile(id).writeBytes(byteArrayOf(9))
        if (marker != null) layout.srcFile(id).writeText(marker)
    }

    @Test
    fun `part survives only for verified matching plan identity and opaque resume never survives`() = runTest(scheduler) {
        val ids = listOf("same", "quality", "deployment", "source", "legacy", "missing", "invalid")
        for (id in ids) {
            val old = AudioPlan("http://fake/audio?sig=fixture", "net", "http://deployment-a/|320000")
            seedPart(id, when (id) {
                "legacy" -> "net"
                "missing" -> null
                "invalid" -> "${old.lineageKey()}\nW/\"v1\"\n5"
                else -> "${old.lineageKey()}\n\"v1\"\n5"
            })
            val new = when (id) {
                "quality" -> old.copy(resumeScope = "http://deployment-a/|192000")
                "deployment" -> old.copy(resumeScope = "http://deployment-b/|320000")
                "source" -> old.copy(url = "http://fake/alternate?sig=fixture")
                else -> old
            }
            resolver.audioPlanHandler = { _, _ -> new }
            transport.handler = { url, part, _, _ ->
                assertFalse(layout.resumePartFile(id).exists())
                assertEquals(if (id == "same") 3L else 0L, part.length())
                if (id == "same") part.appendBytes(byteArrayOf(4, 5))
                else part.writeBytes(byteArrayOf(1, 2, 3, 4, 5))
                DownloadResult(5L, 5L, "audio/mpeg", null, url)
            }
            manager.enqueue(track(id), null)
            scope.advanceUntilIdle()
            assertEquals(DownloadState.COMPLETED, row(id)?.state)
            assertTrue(byteArrayOf(1, 2, 3, 4, 5).contentEquals(manager.audioFile(id)!!.readBytes()))
        }
    }

    @Test
    fun `blocked residue deletion fails before transport starts`() = runTest(scheduler) {
        seedPart("blocked")
        val residue = layout.resumePartFile("blocked")
        assertTrue(residue.delete())
        assertTrue(residue.mkdir())
        File(residue, "sentinel").writeText("keep")
        manager.enqueue(track("blocked"), null)
        scope.advanceUntilIdle()
        assertEquals(DownloadState.FAILED, row("blocked")?.state)
        assertEquals(0, transport.calls.get())
        assertEquals("keep", File(residue, "sentinel").readText())
    }

    @Test
    fun `invalid length cannot replace a final file or publish a sidecar`() = runTest(scheduler) {
        for ((id, bytes, total) in listOf(Triple("short", 3L, 4L), Triple("lie", 4L, 4L), Triple("long", 3L, 2L))) {
            val old = layout.audioFile(id, "mp3").apply { writeText("existing") }
            transport.handler = { url, part, _, _ ->
                part.writeBytes(byteArrayOf(1, 2, 3))
                DownloadResult(bytes, total, "audio/mpeg", null, url)
            }
            manager.enqueue(track(id), null)
            scope.advanceUntilIdle()
            assertEquals(DownloadState.FAILED, row(id)?.state)
            assertNull(row(id)?.filePath)
            assertFalse(layout.partFile(id).exists())
            assertFalse(layout.coverFile(id, "mp3").exists())
            assertEquals("existing", old.readText())
        }
        assertEquals(3, transport.calls.get())
    }

    @Test
    fun `local reader and purge ignore poisoned DB entries and still clean legal legacy media`() = runTest(scheduler) {
        layout.ensureDirs()
        val legacy = File(layout.rootDir, "legacy.mp3").apply { writeText("audio") }
        val outside = File(filesDir, "outside.mp3").apply { writeText("keep") }
        dao.upsert(dlRow("file_legacy", DownloadState.COMPLETED, error = null).copy(filePath = "downloads/legacy.mp3"))
        dao.upsert(dlRow("file_poisoned", DownloadState.COMPLETED, error = null).copy(
            filePath = outside.absolutePath, coverPath = "downloads/../outside.mp3", lyricsPath = "downloads-other/outside.mp3",
        ))
        assertEquals(legacy, manager.audioFile("file_legacy"))
        assertNull(manager.audioFile("file_poisoned"))
        assertNull(manager.coverFile("file_poisoned"))
        assertNull(manager.lyricsFile("file_poisoned"))
        assertEquals(1, manager.removeDownloads(listOf("file_poisoned")))
        assertEquals("keep", outside.readText())
        // Reinsert a malformed nonterminal row to cover mixed valid/invalid migration cleanup.
        dao.upsert(dlRow("bad", DownloadState.FAILED, error = null).copy(filePath = "downloads/../outside.mp3"))
        manager.purgeForServerSwitch()
        assertNull(row("bad"))
        assertNull(row("file_legacy"))
        assertFalse(legacy.exists())
        assertEquals("keep", outside.readText())
    }

    @Test
    fun `remove and server purge surface invalid owned artifact and leave row retryable`() = runTest(scheduler) {
        seedPart("broken")
        manager.enqueue(track("broken"), null)
        scope.advanceUntilIdle()
        assertEquals(DownloadState.COMPLETED, row("broken")?.state)
        val blocked = layout.resumePartFile("broken").apply { assertTrue(mkdir()) }
        File(blocked, "sentinel").writeText("keep")
        // Purge clears non-completed rows and uploaded files, not completed provider rows.
        dao.upsert(checkNotNull(row("broken")).copy(state = DownloadState.FAILED))
        assertTrue(runCatching { manager.removeDownloads(listOf("broken")) }.exceptionOrNull() is IOException)
        assertNotNull(row("broken"))
        assertTrue(runCatching { manager.purgeForServerSwitch() }.exceptionOrNull() is IOException)
        assertNotNull(row("broken"))
        assertEquals("keep", File(blocked, "sentinel").readText())
        assertTrue(File(blocked, "sentinel").delete())
        assertTrue(blocked.delete())
        manager.purgeForServerSwitch()
        assertNull(row("broken"))
    }

    @Test
    fun `工件计划 404 - 恰一次重 plan 且 net 续跑收口`() = runTest(scheduler) {
        val plans = mutableListOf<String>()
        resolver.audioPlanHandler = { id, _ ->
            plans += id
            if (plans.size == 1) {
                AudioPlan("http://fake/art/$id", "art:AAA")
            } else {
                AudioPlan("http://fake/net/$id", AudioPlan.TAG_NET)
            }
        }
        transport.handler = { url, part, onStart, onProgress ->
            if (url.contains("/art/")) {
                part.writeText("stale")
                layout.resumePartFile("art1").writeText("opaque")
                throw DownloadHttpException(404, "gone")
            }
            assertFalse(part.exists())
            assertFalse(layout.resumePartFile("art1").exists())
            onStart(FakeTransport.FAKE_BYTES)
            part.writeBytes(ByteArray(FakeTransport.FAKE_BYTES.toInt()) { 1 })
            onProgress(FakeTransport.FAKE_BYTES, FakeTransport.FAKE_BYTES)
            DownloadResult(FakeTransport.FAKE_BYTES, FakeTransport.FAKE_BYTES, "audio/mpeg", null, url)
        }
        manager.enqueue(track("art1"), null)
        scope.advanceUntilIdle()
        assertEquals(2, plans.size)                       // 恰一次重 plan
        assertEquals(2, transport.calls.get())
        assertEquals(DownloadState.COMPLETED, row("art1")!!.state)
        assertFalse(layout.srcFile("art1").exists())
    }

    @Test
    fun `工件计划 404 - prober-forget 逐判决后重探重取`() = runTest(scheduler) {
        // 预热 prober verdict（bindings 一次）；runner /file 404 → forget 逐出 →
        // 下载后直探重取绑定（计数 1→2，证明 forget 落点而非新探 TTL 巧合）
        val api = FakeMeowSyncApi()
        var probeCalls = 0
        val prober = testArtifactProber(
            api,
            FakeServerUrlProvider("http://srv.local/"),
            io.github.aimkiray.meowsync.core.unlock.ManualBindingProbe {
                probeCalls++
                io.github.aimkiray.meowsync.core.unlock.ManualProbe.NotBound
            },
        )
        api.songDownloadStatusHandler = {
            SongDownloadStatusResponse(200, SongDownloadStatus(audioReady = true, audioPlaylistId = 3))
        }
        prober.probe("654321", ServerArtifactProber.ArtifactProbeMode.TRIAL_LENIENT)
        assertEquals(1, probeCalls)
        newManager(prober)
        resolver.audioPlanHandler = { id, _ ->
            if (transport.calls.get() == 0) AudioPlan("http://fake/art/$id", "art:AAA")
            else AudioPlan("http://fake/net/$id", AudioPlan.TAG_NET)
        }
        transport.handler = { url, part, onStart, onProgress ->
            if (url.contains("/art/")) throw DownloadHttpException(404, "gone")
            onStart(FakeTransport.FAKE_BYTES)
            part.writeBytes(ByteArray(FakeTransport.FAKE_BYTES.toInt()) { 1 })
            onProgress(FakeTransport.FAKE_BYTES, FakeTransport.FAKE_BYTES)
            DownloadResult(FakeTransport.FAKE_BYTES, FakeTransport.FAKE_BYTES, "audio/mpeg", null, url)
        }
        manager.enqueue(track("654321"), null)
        scope.advanceUntilIdle()
        assertEquals(DownloadState.COMPLETED, row("654321")!!.state)
        // forget 已逐出 verdict——再探必重打 bindings（无 forget 则 TTL 内复用=1）
        prober.probe("654321", ServerArtifactProber.ArtifactProbeMode.TRIAL_LENIENT)
        assertEquals(2, probeCalls)
    }

    @Test
    fun `net 计划 404 - 不重 plan 直接归原失败面`() = runTest(scheduler) {
        var planCalls = 0
        resolver.audioPlanHandler = { id, _ ->
            planCalls++
            AudioPlan("http://fake/net/$id", AudioPlan.TAG_NET)
        }
        transport.handler = { _, _, _, _ -> throw DownloadHttpException(404, "gone") }
        manager.enqueue(track("n404"), null)
        scope.advanceUntilIdle()
        assertEquals(1, planCalls)                        // 非工件桶不触发自愈
        assertEquals(1, transport.calls.get())
        assertEquals(DownloadState.FAILED, row("n404")!!.state)
    }

    @Test
    fun `工件计划 404 重 plan 再败 - 恰一次重传后归原失败面`() = runTest(scheduler) {
        resolver.audioPlanHandler = { id, _ -> AudioPlan("http://fake/art/$id", "art:AAA") }
        transport.handler = { _, _, _, _ -> throw DownloadHttpException(404, "gone") }
        manager.enqueue(track("art2"), null)
        scope.advanceUntilIdle()
        assertEquals(2, transport.calls.get())            // 恰一次重传——无无限循环
        assertEquals(DownloadState.FAILED, row("art2")!!.state)
    }

    /** 真线程轮询——CountDownLatch 等不到的中间态条件用（有界不挂死） */
    private fun awaitUntil(timeoutMs: Long = 10_000, cond: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!cond()) {
            assertTrue("awaitUntil 超时", System.currentTimeMillis() < deadline)
            Thread.sleep(10)
        }
    }

    private fun dlRow(
        id: String,
        state: DownloadState,
        error: String? = "x",
    ) = DownloadEntity(
        trackId = id, playlistId = null, state = state, progress = 0f,
        filePath = null, bytes = 0, totalBytes = null,
        coverPath = null, lyricsPath = null, downloadedAt = null,
        error = error, updatedAt = 1,
    )
}
