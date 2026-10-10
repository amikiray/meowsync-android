package app.meowsync.core.download

import android.content.SharedPreferences
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import app.meowsync.core.data.ConnectivityObserver
import app.meowsync.core.data.DownloadDao
import app.meowsync.core.data.DownloadEntity
import app.meowsync.core.data.DownloadStates
import app.meowsync.core.data.FakeConnectivityObserver
import app.meowsync.core.data.SettingsRepository
import app.meowsync.core.model.Track
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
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

    private fun emit() {
        flow.value = rows.values.sortedByDescending { it.updatedAt }
    }

    override suspend fun upsert(entity: DownloadEntity) {
        rows[entity.trackId] = entity
        emit()
    }

    override suspend fun byTrackId(trackId: String): DownloadEntity? = rows[trackId]

    override suspend fun completed(trackId: String): DownloadEntity? =
        rows[trackId]?.takeIf { it.state == DownloadStates.COMPLETED }

    // ORDER BY updatedAt ASC（FIFO——与 DAO 契约一致）
    override suspend fun byState(states: List<String>): List<DownloadEntity> =
        rows.values.filter { it.state in states }.sortedBy { it.updatedAt }

    override fun observeAll(): Flow<List<DownloadEntity>> = flow

    override suspend fun all(): List<DownloadEntity> =
        rows.values.sortedByDescending { it.updatedAt }

    override suspend fun recoverStaleRunning(updatedAt: Long) {
        rows.values.filter { it.state == DownloadStates.RUNNING }.forEach {
            rows[it.trackId] = it.copy(state = DownloadStates.QUEUED, updatedAt = updatedAt)
        }
        emit()
    }

    override suspend fun markRunningIfQueued(trackId: String, now: Long): Int {
        markRunningHook?.invoke(trackId)
        val row = rows[trackId] ?: return 0
        if (row.state != DownloadStates.QUEUED) return 0
        rows[trackId] = row.copy(state = DownloadStates.RUNNING, error = null, updatedAt = now)
        emit()
        return 1
    }

    override suspend fun updateProgressIfRunning(
        trackId: String,
        progress: Float,
        bytes: Long,
        totalBytes: Long?,
        now: Long,
    ): Int {
        val row = rows[trackId] ?: return 0
        if (row.state != DownloadStates.RUNNING) return 0
        rows[trackId] = row.copy(
            progress = progress, bytes = bytes,
            totalBytes = totalBytes ?: row.totalBytes, updatedAt = now,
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
        if (row.state != DownloadStates.RUNNING) return 0
        rows[trackId] = row.copy(
            state = DownloadStates.COMPLETED, progress = 1f,
            filePath = filePath, coverPath = coverPath, lyricsPath = lyricsPath,
            bytes = bytes, totalBytes = totalBytes ?: bytes,
            downloadedAt = now, updatedAt = now,
        )
        emit()
        return 1
    }

    override suspend fun failIfActive(trackId: String, state: String, error: String?, now: Long): Int {
        val row = rows[trackId] ?: return 0
        if (row.state != DownloadStates.QUEUED && row.state != DownloadStates.RUNNING) return 0
        rows[trackId] = row.copy(state = state, error = error, updatedAt = now)
        emit()
        return 1
    }

    override suspend fun pauseIfActive(trackId: String, now: Long): Int {
        val row = rows[trackId] ?: return 0
        if (row.state != DownloadStates.QUEUED && row.state != DownloadStates.RUNNING) return 0
        rows[trackId] = row.copy(state = DownloadStates.PAUSED, updatedAt = now)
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
            .filter { it.state == DownloadStates.COMPLETED && it.playlistId != null }
            .forEach {
                rows[it.trackId] = it.copy(playlistId = null)
                n++
            }
        emit()
        return n
    }
}

/** 可编程执行体（不碰网络）：handler 自定义或直接写假数据 */
private class FakeDownloader : OkHttpDownloader(OkHttpClient()) {
    val calls = AtomicInteger(0)

    var handler: suspend (
        url: String,
        partFile: File,
        onStart: suspend (Long?) -> Unit,
        onProgress: suspend (Long, Long?) -> Unit,
    ) -> Result = { _, part, onStart, onProgress ->
        onStart(FAKE_BYTES)
        part.parentFile?.mkdirs()
        part.writeBytes(ByteArray(FAKE_BYTES.toInt()) { 1 })
        onProgress(FAKE_BYTES, FAKE_BYTES)
        OkHttpDownloader.Result(FAKE_BYTES, FAKE_BYTES, "audio/mpeg", null, "http://fake/audio.mp3")
    }

    override suspend fun download(
        url: String,
        partFile: File,
        onStart: suspend (Long?) -> Unit,
        onProgress: suspend (Long, Long?) -> Unit,
    ): Result {
        calls.incrementAndGet()
        return handler(url, partFile, onStart, onProgress)
    }

    companion object { const val FAKE_BYTES = 2048L }
}

private class FakePlanResolver : DownloadPlanResolver {
    var audioUrlHandler: suspend (String, Track?) -> String = { id, _ -> "http://fake/$id" }
    var cover: RemoteArtifact? = null
    var lyrics: RemoteArtifact? = null

    override suspend fun audioUrl(trackId: String, track: Track?): String =
        audioUrlHandler(trackId, track)

    override suspend fun coverArtifact(track: Track?): RemoteArtifact? = cover

    override suspend fun lyricsArtifact(trackId: String, track: Track?): RemoteArtifact? = lyrics
}

private class FakeServiceController : DownloadServiceController {
    val starts = AtomicInteger(0)
    val stops = AtomicInteger(0)
    override fun ensureForeground() { starts.incrementAndGet() }
    override fun requestStop() { stops.incrementAndGet() }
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
    private lateinit var downloader: FakeDownloader
    private lateinit var resolver: FakePlanResolver
    private lateinit var connectivity: FakeConnectivityObserver
    private lateinit var controller: FakeServiceController
    private lateinit var networkSignal: FakeNetworkChangeSignal
    private lateinit var settings: SettingsRepository
    private lateinit var manager: TrackDownloadManager

    private var nowMs = 1_000_000L

    private fun newManager() {
        manager = TrackDownloadManager(
            dao = dao,
            downloader = downloader,
            planResolver = resolver,
            layout = layout,
            settings = settings,
            connectivity = connectivity,
            serviceController = controller,
            networkSignal = networkSignal,
            scope = scope,
            workerDispatcher = dispatcher,
            clock = { nowMs },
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
        downloader = FakeDownloader()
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
        assertEquals(DownloadStates.COMPLETED, r.state)
        assertEquals("t-33894312", r.title)                 // v2 新列：曲名/艺人快照
        assertEquals("未知艺术家", r.artist)
        assertEquals(FakeDownloader.FAKE_BYTES, r.bytes)
        assertEquals(FakeDownloader.FAKE_BYTES, r.totalBytes)
        assertNotNull(r.downloadedAt)
        assertNull(r.error)
        // 三件式落位（safeName 带 hash 后缀——以 layout 实际命名为准）
        val audio = layout.audioFile("33894312", "mp3")
        assertEquals(layout.relative(audio), r.filePath)
        assertTrue(audio.exists())
        assertEquals("downloads${File.separator}${audio.name}.cover", r.coverPath)
        assertEquals("downloads${File.separator}${audio.name}.lrc", r.lyricsPath)
        assertTrue(layout.resolve(r.lyricsPath!!).readText().contains("hi"))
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
            DownloadStates.COMPLETED, DownloadStates.RUNNING,
            DownloadStates.QUEUED, DownloadStates.PAUSED,
        ).forEachIndexed { i, s ->
            dao.upsert(
                DownloadEntity(
                    trackId = "t$i", playlistId = "pl", state = s, progress = 0.5f,
                    filePath = if (s == DownloadStates.COMPLETED) "downloads/t$i.mp3" else null,
                    bytes = 10, totalBytes = 100, coverPath = null, lyricsPath = null,
                    downloadedAt = 1, error = null, updatedAt = 1,
                ),
            )
        }
        val callsBefore = downloader.calls.get()
        listOf("t0", "t1", "t2", "t3").forEach { manager.enqueue(track(it), "pl2") }
        scope.runCurrent()
        assertEquals(callsBefore, downloader.calls.get())   // 无新任务拉起
        assertEquals(DownloadStates.COMPLETED, row("t0")!!.state)
        assertEquals(DownloadStates.RUNNING, row("t1")!!.state)
        assertEquals(DownloadStates.QUEUED, row("t2")!!.state)
        assertEquals(DownloadStates.PAUSED, row("t3")!!.state)
        assertEquals(0.5f, row("t2")!!.progress)            // 进度未重置
        assertEquals("pl", row("t0")!!.playlistId)          // 已有 context 不覆盖
    }

    @Test
    fun `FAILED 行再 enqueue → 重排 QUEUED 并清 error`() = runTest(scheduler) {
        dao.upsert(
            DownloadEntity(
                trackId = "x", playlistId = null, state = DownloadStates.FAILED,
                progress = 0.3f, filePath = null, bytes = 5, totalBytes = null,
                coverPath = null, lyricsPath = null, downloadedAt = null,
                error = "HTTP_500", updatedAt = 1,
            ),
        )
        manager.enqueue(track("x"), null)
        scope.advanceUntilIdle()
        assertEquals(DownloadStates.COMPLETED, row("x")!!.state)
        assertNull(row("x")!!.error)
    }

    // ── pause / resume / cancel ────────────────────────────────

    @Test
    fun `QUEUED→pause→PAUSED；resume→跑完`() = runTest(scheduler) {
        // wifi 阻塞保证稳定停在 QUEUED（用户暂停态不自动复活）
        connectivity.unmetered = false
        manager.enqueue(track("p"), null)
        scope.runCurrent()
        assertEquals(DownloadStates.QUEUED, row("p")!!.state)
        manager.pause("p")
        scope.runCurrent()
        assertEquals(DownloadStates.PAUSED, row("p")!!.state)
        connectivity.unmetered = true
        networkSignal.fire()
        scope.runCurrent()
        assertEquals(DownloadStates.PAUSED, row("p")!!.state)   // 手动暂停不复活
        manager.resume("p")
        scope.advanceUntilIdle()
        assertEquals(DownloadStates.COMPLETED, row("p")!!.state)
    }

    @Test
    fun `RUNNING 中 pause 中断 worker`() = runTest(scheduler) {
        val gate = CompletableDeferred<Unit>()
        downloader.handler = { _, part, onStart, _ ->
            onStart(10_000)
            gate.await()            // 挂起直到 cancel
            part.writeBytes(byteArrayOf(1))
            OkHttpDownloader.Result(1, 10_000, null, null, "http://fake")
        }
        manager.enqueue(track("w"), null)
        scope.advanceUntilIdle()
        assertEquals(DownloadStates.RUNNING, row("w")!!.state)
        manager.pause("w")
        scope.advanceUntilIdle()
        assertEquals(DownloadStates.PAUSED, row("w")!!.state)
        assertEquals(1, downloader.calls.get())
    }

    @Test
    fun `cancel 删行+删工件`() = runTest(scheduler) {
        // 完成一曲后 cancel
        manager.enqueue(track("c"), null)
        scope.advanceUntilIdle()
        assertEquals(DownloadStates.COMPLETED, row("c")!!.state)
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
        downloader.handler = { _, part, onStart, _ ->
            onStart(10_000)
            part.writeBytes(byteArrayOf(9))     // 半截 .part
            gate.await()
            OkHttpDownloader.Result(1, 10_000, null, null, "http://fake")
        }
        manager.enqueue(track("z"), null)
        scope.advanceUntilIdle()
        assertEquals(DownloadStates.RUNNING, row("z")!!.state)
        manager.cancel("z")
        scope.advanceUntilIdle()
        assertNull(row("z"))
        assertTrue(!layout.partFile("z").exists())
    }

    @Test
    fun `pump 摘头与 markRunning 间 pause → CAS 失败不复活 RUNNING`() = runTest(scheduler) {
        // 预置 QUEUED 行；markRunning CAS 判定瞬间先落 PAUSED（模拟 pause 抢先）
        dao.upsert(dlRow("z1", DownloadStates.QUEUED, error = null))
        dao.markRunningHook = { id ->
            if (id == "z1") {
                dao.pauseIfActive(id, nowMs)
                dao.markRunningHook = null
            }
        }
        manager.enqueue(track("z1"), null)      // 幂等返回但会 wake pump
        scope.advanceUntilIdle()
        assertEquals(DownloadStates.PAUSED, row("z1")!!.state)
        assertEquals(0, downloader.calls.get())
    }

    @Test
    fun `pause 后在飞进度帧不复活 RUNNING`() = runTest(scheduler) {
        val gate = CompletableDeferred<Unit>()
        var progressCb: (suspend (Long, Long?) -> Unit)? = null
        downloader.handler = { _, part, onStart, onProgress ->
            onStart(10_000)
            progressCb = onProgress
            part.writeBytes(byteArrayOf(9))
            gate.await()                        // 挂起直到 cancel
            OkHttpDownloader.Result(9, 10_000, null, null, "http://fake")
        }
        manager.enqueue(track("pp"), null)
        scope.advanceUntilIdle()
        assertEquals(DownloadStates.RUNNING, row("pp")!!.state)
        manager.pause("pp")
        scope.advanceUntilIdle()
        assertEquals(DownloadStates.PAUSED, row("pp")!!.state)
        // worker 已取消，但取消前发出的进度回调晚到——条件写须拒绝
        progressCb!!(5_000, 10_000)
        scope.runCurrent()
        val r = row("pp")!!
        assertEquals(DownloadStates.PAUSED, r.state)
        assertEquals(0f, r.progress)
        assertEquals(0L, r.bytes)
    }

    @Test
    fun `RUNNING cancel 收敛后再 enqueue → 不双写 part`() = runTest(scheduler) {
        val gate = CompletableDeferred<Unit>()
        val attempt = AtomicInteger(0)
        downloader.handler = { _, part, onStart, _ ->
            val n = attempt.incrementAndGet()
            onStart(10)
            if (n == 1) {
                part.writeBytes(byteArrayOf(9))     // 半截 .part
                gate.await()
            } else {
                part.writeBytes(byteArrayOf(7))     // 重下 1 字节
            }
            OkHttpDownloader.Result(1, 10, "audio/mpeg", null, "http://fake")
        }
        manager.enqueue(track("re"), null)
        scope.advanceUntilIdle()
        assertEquals(DownloadStates.RUNNING, row("re")!!.state)
        // cancel 等 worker 收敛（join）后才删行删件——re-enqueue 不会与尾段竞写
        manager.cancel("re")
        scope.advanceUntilIdle()
        assertNull(row("re"))
        assertTrue(!layout.partFile("re").exists())
        manager.enqueue(track("re"), null)
        scope.advanceUntilIdle()
        assertEquals(DownloadStates.COMPLETED, row("re")!!.state)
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

    @Test
    fun `retryFailed 只复活 FAILED`() = runTest(scheduler) {
        dao.upsert(dlRow("f1", DownloadStates.FAILED))
        dao.upsert(dlRow("f2", DownloadStates.FAILED))
        dao.upsert(dlRow("ok", DownloadStates.COMPLETED))
        manager.retryFailed()
        scope.advanceUntilIdle()
        assertEquals(DownloadStates.COMPLETED, row("f1")!!.state)   // 重跑完成
        assertEquals(DownloadStates.COMPLETED, row("f2")!!.state)
        assertEquals(DownloadStates.COMPLETED, row("ok")!!.state)
    }

    // ── 失败归因 ────────────────────────────────────────────────

    @Test
    fun `IO 失败 → FAILED(error)`() = runTest(scheduler) {
        downloader.handler = { _, _, _, _ -> throw IOException("disk gone") }
        manager.enqueue(track("e"), null)
        scope.advanceUntilIdle()
        assertEquals(DownloadStates.FAILED, row("e")!!.state)
        assertEquals("IO:disk gone", row("e")!!.error)
    }

    @Test
    fun `HTTP 失败码 → FAILED(HTTP_x)；401→AUTH`() = runTest(scheduler) {
        downloader.handler = { _, _, _, _ ->
            throw OkHttpDownloader.HttpFailure(503, "unavailable")
        }
        manager.enqueue(track("h5"), null)
        scope.advanceUntilIdle()
        assertEquals(DownloadStates.FAILED, row("h5")!!.state)
        assertEquals("HTTP_503", row("h5")!!.error)

        downloader.handler = { _, _, _, _ ->
            throw OkHttpDownloader.HttpFailure(401, "unauthorized")
        }
        manager.enqueue(track("h4"), null)
        scope.advanceUntilIdle()
        assertEquals("AUTH", row("h4")!!.error)
    }

    @Test
    fun `存储不足 → FAILED(INSUFFICIENT_STORAGE)`() = runTest(scheduler) {
        val tight = DownloadLayout(filesDir) { 0L }
        val m = TrackDownloadManager(
            dao, downloader, resolver, tight, settings, connectivity,
            controller, networkSignal, scope, dispatcher, { nowMs },
        )
        m.enqueue(track("s"), null)
        scope.advanceUntilIdle()
        assertEquals(DownloadStates.FAILED, row("s")!!.state)
        assertEquals("INSUFFICIENT_STORAGE", row("s")!!.error)
    }

    @Test
    fun `不可播归因 UNPLAYABLE`() = runTest(scheduler) {
        resolver.audioUrlHandler = { id, _ ->
            throw DownloadUnplayableException("UNLOCK_FAILED", id)
        }
        manager.enqueue(track("u"), null)
        scope.advanceUntilIdle()
        assertEquals(DownloadStates.FAILED, row("u")!!.state)
        assertEquals("UNPLAYABLE:UNLOCK_FAILED", row("u")!!.error)
    }

    // ── 断网 → PAUSED(NETWORK) → 恢复自动回 QUEUED ─────────────

    @Test
    fun `断网失败记 PAUSED；回网自动复活`() = runTest(scheduler) {
        connectivity.onlineFlow.value = false
        downloader.handler = { _, _, _, _ -> throw IOException("no route") }
        manager.enqueue(track("n"), null)
        scope.advanceUntilIdle()
        assertEquals(DownloadStates.PAUSED, row("n")!!.state)
        assertEquals("NETWORK", row("n")!!.error)

        // 回网：恢复 handler + online 事件 → 自动 QUEUED 跑完
        downloader.handler = FakeDownloader().handler
        connectivity.onlineFlow.value = true
        scope.advanceUntilIdle()
        assertEquals(DownloadStates.COMPLETED, row("n")!!.state)
    }

    @Test
    fun `用户手动 PAUSED 不因回网复活`() = runTest(scheduler) {
        dao.upsert(dlRow("m", DownloadStates.PAUSED, error = null))
        connectivity.onlineFlow.value = false
        connectivity.onlineFlow.value = true
        scope.advanceUntilIdle()
        assertEquals(DownloadStates.PAUSED, row("m")!!.state)
    }

    // ── Wi-Fi only 门 ──────────────────────────────────────────

    @Test
    fun `wifiOnly+计量子网 → 停留 QUEUED；unmetered 恢复`() = runTest(scheduler) {
        connectivity.unmetered = false
        manager.enqueue(track("wf"), null)
        scope.advanceUntilIdle()
        assertEquals(DownloadStates.QUEUED, row("wf")!!.state)
        assertEquals(0, downloader.calls.get())

        // 同网 metered→unmetered：isOnline 不变，靠 NetworkChangeSignal 唤醒
        connectivity.unmetered = true
        networkSignal.fire()
        scope.advanceUntilIdle()
        assertEquals(DownloadStates.COMPLETED, row("wf")!!.state)
    }

    @Test
    fun `wifiOnly 关闭 → 计量子网照跑`() = runTest(scheduler) {
        settings.setWifiOnly(false)
        connectivity.unmetered = false
        manager.enqueue(track("nm"), null)
        scope.advanceUntilIdle()
        assertEquals(DownloadStates.COMPLETED, row("nm")!!.state)
    }

    @Test
    fun `wifiOnly on→off 翻转唤醒计量子网上睡着的 pump`() = runTest(scheduler) {
        connectivity.unmetered = false
        manager.enqueue(track("wo"), null)
        scope.advanceUntilIdle()
        assertEquals(DownloadStates.QUEUED, row("wo")!!.state)
        assertEquals(0, downloader.calls.get())
        // 用户关开关只写 DataStore——wifiOnly watcher 须发 wake 唤醒 pump
        settings.setWifiOnly(false)
        scope.advanceUntilIdle()
        assertEquals(DownloadStates.COMPLETED, row("wo")!!.state)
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
        dao.upsert(dlRow("q", DownloadStates.QUEUED))
        dao.upsert(dlRow("f", DownloadStates.FAILED))
        assertNull(manager.audioFile("q"))
        assertNull(manager.audioFile("f"))
        assertNull(manager.audioFile("missing"))
        assertNotNull(manager.entry("q"))
        assertNull(manager.entry("missing"))
    }

    // ── 冷启动恢复（§11.4 recoverStaleStates） ─────────────────

    @Test
    fun `残留 RUNNING 行 → 冷启动回 QUEUED 并续跑`() = runTest(scheduler) {
        dao.upsert(dlRow("stale", DownloadStates.RUNNING, error = null))
        val m = TrackDownloadManager(
            dao, downloader, resolver, layout, settings, connectivity,
            controller, networkSignal, scope, dispatcher, { nowMs },
        )
        scope.advanceUntilIdle()
        assertEquals(DownloadStates.COMPLETED, row("stale")!!.state)
    }

    // ── 副工件失败不置 FAILED（§11.3 流程 4） ──────────────────

    @Test
    fun `cover 失败仅记备注；lyrics 仍落位`() = runTest(scheduler) {
        resolver.cover = RemoteArtifact.Url("http://fake/cover-bad")
        resolver.lyrics = RemoteArtifact.Text("[00:00.00]ok")
        val audioHandler = downloader.handler
        downloader.handler = { url, part, onStart, onProgress ->
            if (url.contains("cover-bad")) throw IOException("cover 404")
            audioHandler(url, part, onStart, onProgress)
        }
        manager.enqueue(track("mix"), null)
        scope.advanceUntilIdle()
        val r = row("mix")!!
        assertEquals(DownloadStates.COMPLETED, r.state)
        assertNull(r.coverPath)
        assertNotNull(r.lyricsPath)
        assertTrue(r.error!!.contains("cover:"))
    }

    @Test
    fun `并发度门 2：第三首排队等槽位`() = runTest(scheduler) {
        val gates = Array(2) { CompletableDeferred<Unit>() }
        var callIdx = AtomicInteger(0)
        downloader.handler = { _, part, onStart, _ ->
            val i = callIdx.getAndIncrement()
            onStart(100)
            if (i < 2) gates[i].await()
            part.writeBytes(byteArrayOf(1))
            OkHttpDownloader.Result(1, 100, null, null, "http://fake")
        }
        manager.enqueueAll(listOf(track("j0"), track("j1"), track("j2")), null)
        scope.advanceUntilIdle()
        // 两首 RUNNING、第三首 QUEUED
        val states = listOf("j0", "j1", "j2").map { row(it)!!.state }
        assertEquals(2, states.count { it == DownloadStates.RUNNING })
        assertEquals(1, states.count { it == DownloadStates.QUEUED })
        gates[0].complete(Unit)
        scope.advanceUntilIdle()
        assertEquals(DownloadStates.COMPLETED, row("j0")!!.state)
        assertEquals(DownloadStates.COMPLETED, row("j2")!!.state)
        gates[1].complete(Unit)
        scope.advanceUntilIdle()
        assertEquals(3, dao.rows.values.count { it.state == DownloadStates.COMPLETED })
    }

    private fun dlRow(
        id: String,
        state: String,
        error: String? = "x",
    ) = DownloadEntity(
        trackId = id, playlistId = null, state = state, progress = 0f,
        filePath = null, bytes = 0, totalBytes = null,
        coverPath = null, lyricsPath = null, downloadedAt = null,
        error = error, updatedAt = 1,
    )
}
