package io.github.aimkiray.meowsync.feature.settings

import android.content.SharedPreferences
import androidx.lifecycle.viewModelScope
import io.github.aimkiray.meowsync.core.data.KeyValueStore
import io.github.aimkiray.meowsync.core.data.SettingsRepository
import io.github.aimkiray.meowsync.core.network.InMemoryCookieStore
import io.github.aimkiray.meowsync.core.network.PingRepository
import io.github.aimkiray.meowsync.core.network.PingResult
import io.github.aimkiray.meowsync.core.network.SessionCookieJar
import io.github.aimkiray.meowsync.core.network.SessionManager
import io.github.aimkiray.meowsync.core.themepack.TestZipBuilder
import io.github.aimkiray.meowsync.core.themepack.ThemePackStore
import io.github.aimkiray.meowsync.core.util.JsonUtil
import io.github.aimkiray.meowsync.feature.FakeMeowSyncApi
import io.github.aimkiray.meowsync.feature.MapDataStore
import io.github.aimkiray.meowsync.feature.MapSharedPreferences
import io.github.aimkiray.meowsync.feature.awaitRealCondition
import io.github.aimkiray.meowsync.feature.fakeSettingsRepository
import io.github.aimkiray.meowsync.feature.onboarding.pingErrorMessage
import java.io.IOException
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import okhttp3.OkHttpClient
import okio.FileSystem
import okio.Path.Companion.toOkioPath
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * §14 设置屏 `SettingsViewModel` 回归（纯 JVM——MapDataStore/MapSharedPreferences 装配）：
 * - §9.1 `uiState.loopMode` 透传 `SettingsRepository.loopMode` 真源流（脏值兜底 DEFAULT_LOOP_MODE=ALL），
 *   `setLoopMode` 写穿 DataStore——QueueManager 收流镜像不在本 VM 职责内（F1 单向）；
 * - 白名单外取值被 repo `require` 拒写，uiState 维持原值（runCatching 吞错不崩）；
 * - themepack-A §5.5：`uiState.themeId` 透传 `theme_id` 流 + 写穿；
 *   `themePacks` 清单随导入/删除刷新；导失败 `ThemePackError` → notice 文案；
 *   删激活包先回 `pixel` 再删（写侧卫生），删非激活包不动 `theme_id`；
 *   SAF 暂存件 import 后即焚。
 * `packStore` 为真 `ThemePackStore`（FileSystem.SYSTEM + TemporaryFolder）——
 * store 面本仓已有专用钉测（ThemePackStoreTest），这里只钉 VM 流转。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SettingsViewModelTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var scheduler: TestCoroutineScheduler
    private lateinit var scope: CoroutineScope
    private lateinit var settings: SettingsRepository
    private lateinit var packStore: ThemePackStore
    private lateinit var vm: SettingsViewModel
    private val fixtureJobs = mutableListOf<Job>()

    private val fixtureConfig = TestZipBuilder.configTxt(
        "back_color" to "#000000",
        "skin_floor_color" to "#e9e4ef",
        "skin_highlight_color" to "#c498e0",
        "skin_text_main_color" to "#5b3e77",
        "skin_mask_color" to "#1f5b3e77",
    )

    @Before
    fun setUp() {
        // 单 scheduler 双向共享（Main/appScope）——QueueViewModelTest 同款装配
        scheduler = TestCoroutineScheduler()
        Dispatchers.setMain(StandardTestDispatcher(scheduler))
        scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(scheduler))
        fixtureJobs += scope.coroutineContext.job
        settings = fakeSettingsRepository(StandardTestDispatcher(scheduler))
        packStore = ThemePackStore(
            FileSystem.SYSTEM,
            tmp.newFolder("themes").toOkioPath(),
            tmp.newFolder("scratch").toOkioPath(),
        )
        vm = newVm(settings, packStore)
    }

    @After
    fun tearDown() {
        try {
            fixtureJobs.forEach { it.cancel() }
            // Real IO can still resume on Main after cancellation; wait with Main installed.
            runTest(scheduler, timeout = 5.seconds) { fixtureJobs.joinAll() }
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun `loopMode mirrors settings flow and setter writes through`() = runTest(scheduler) {
        val seen = mutableListOf<String>()
        val job = launch { vm.uiState.collect { seen += it.loopMode } }
        advanceUntilIdle()
        // 默认未写偏好 → repo 兜底 DEFAULT_LOOP_MODE
        assertEquals(SettingsRepository.DEFAULT_LOOP_MODE, seen.last())

        vm.setLoopMode("ALL")
        advanceUntilIdle()
        assertEquals("ALL", seen.last())
        assertEquals("ALL", settings.loopMode.first())

        vm.setLoopMode("ONE")
        advanceUntilIdle()
        assertEquals("ONE", seen.last())
        assertEquals("ONE", settings.loopMode.first())

        job.cancel()
    }

    @Test
    fun `setLoopMode rejects value outside whitelist`() = runTest(scheduler) {
        val seen = mutableListOf<String>()
        val job = launch { vm.uiState.collect { seen += it.loopMode } }
        advanceUntilIdle()

        // LOOP_MODES 白名单外 → SettingsRepository require 拒写（runCatching 吞错），
        // 真源与 uiState 均保持未写偏好时的兜底默认（DEFAULT_LOOP_MODE=ALL）
        vm.setLoopMode("BOGUS")
        advanceUntilIdle()
        assertEquals("ALL", settings.loopMode.first())
        assertEquals("ALL", seen.last())

        job.cancel()
    }

    // ── themepack-A §5.5：theme_id / 包列表流转 ─────────────────

    @Test
    fun `themeId mirrors settings flow and setter writes through`() = runTest(scheduler) {
        val seen = mutableListOf<String>()
        val job = launch { vm.uiState.collect { seen += it.themeId } }
        advanceUntilIdle()
        assertEquals(SettingsRepository.DEFAULT_THEME_ID, seen.last())

        vm.setThemeId("pack:qq10006048")
        advanceUntilIdle()
        assertEquals("pack:qq10006048", seen.last())
        assertEquals("pack:qq10006048", settings.themeId.first())

        vm.setThemeId(SettingsRepository.THEME_ID_PIXEL)
        advanceUntilIdle()
        assertEquals(SettingsRepository.THEME_ID_PIXEL, seen.last())
        job.cancel()
    }

    @Test
    fun `setThemeId rejects malformed pack id`() = runTest(scheduler) {
        // 钉形白名单外（D8）→ repo require 拒写，真源保持默认 pixel
        vm.setThemeId("pack:bogus!!")
        advanceUntilIdle()
        assertEquals(SettingsRepository.THEME_ID_PIXEL, settings.themeId.first())
    }

    @Test
    fun `importThemePack ok lists pack, posts notice, consumes staged file`() =
        runTest(scheduler) {
            val zip = writeFixturePack("10006048.zip")
            val notices = mutableListOf<String>()
            val job = launch { vm.notices.collect { notices += it } }
            advanceUntilIdle()

            vm.importThemePack(zip, "10006048.zip")
            advanceUntilIdle()
            // store.import 内部走 Dispatchers.IO（真实异步）——真实时钟轮询
            awaitRealCondition { vm.themePacks.value.isNotEmpty() }
            advanceUntilIdle()

            val m = vm.themePacks.value.single()
            assertEquals("qq10006048", m.packId)
            assertEquals("QQ 皮肤 #10006048", m.displayName)
            assertEquals("10006048", m.qqPackId)
            assertTrue(notices.any { it.contains("QQ 皮肤 #10006048") })
            // SAF 暂存件用后即焚（import 路径 finally 回收）
            assertFalse(FileSystem.SYSTEM.exists(zip))
            job.cancel()
        }

    @Test
    fun `importThemePack not-zip maps error to user notice`() = runTest(scheduler) {
        val zip = tmp.newFile("junk.zip").toOkioPath()
        FileSystem.SYSTEM.write(zip) { write("not a zip".encodeToByteArray()) }
        val notices = mutableListOf<String>()
        val job = launch { vm.notices.collect { notices += it } }
        advanceUntilIdle()

        vm.importThemePack(zip, "junk.zip")
        advanceUntilIdle()
        awaitRealCondition { notices.any { it == "不是皮肤包" } }

        assertTrue(vm.themePacks.value.isEmpty())
        assertFalse(FileSystem.SYSTEM.exists(zip))
        job.cancel()
    }

    @Test
    fun `deleteThemePack active pack falls back to pixel first`() = runTest(scheduler) {
        val zip = writeFixturePack("10006048.zip")
        vm.importThemePack(zip, "10006048.zip")
        advanceUntilIdle()
        awaitRealCondition { vm.themePacks.value.isNotEmpty() }

        vm.setThemeId("pack:qq10006048")
        advanceUntilIdle()
        assertEquals("pack:qq10006048", settings.themeId.first())

        vm.deleteThemePack("qq10006048")
        advanceUntilIdle()
        awaitRealCondition { vm.themePacks.value.isEmpty() }
        // 写侧卫生（§5.3）：先回 pixel 再删——终态 theme_id=pixel、包目录消失
        assertEquals(SettingsRepository.THEME_ID_PIXEL, settings.themeId.first())
        assertNull(packStore.load("qq10006048"))
    }

    @Test
    fun `deleteThemePack inactive pack leaves themeId untouched`() = runTest(scheduler) {
        val zip = writeFixturePack("10006048.zip")
        vm.importThemePack(zip, "10006048.zip")
        advanceUntilIdle()
        awaitRealCondition { vm.themePacks.value.isNotEmpty() }
        assertEquals(SettingsRepository.THEME_ID_PIXEL, settings.themeId.first())

        vm.deleteThemePack("qq10006048")
        advanceUntilIdle()
        awaitRealCondition { vm.themePacks.value.isEmpty() }
        assertEquals(SettingsRepository.THEME_ID_PIXEL, settings.themeId.first())
    }

    // ── §14 测试连接：KV 读失败收口（S1 评审缺陷回归） ──────────

    @Test
    fun `testConnection server URL KV read failure maps to failure copy without crash`() =
        runTest(scheduler) {
            val prefs = ThrowingServerUrlPreferences()
            val localVm = newVm(
                SettingsRepository(MapDataStore(), KeyValueStore(prefs), StandardTestDispatcher(scheduler)),
            )
            val states = mutableListOf<SettingsViewModel.UiState>()
            val job = launch { localVm.uiState.collect { states += it } }
            advanceUntilIdle()

            // 只有实际 server_url 读口失败，不触发既有 UI 收集器重新读取。
            prefs.readFailure = IOException("server URL KV read boom")
            localVm.testConnection()
            advanceUntilIdle()

            // 不崩溃：协程正常收尾，失败文案落位、旗标归还
            val last = states.last()
            assertEquals(pingErrorMessage(PingResult.Fail.Unreachable), last.pingResult)
            assertFalse(last.pingInFlight)

            // 读恢复后再次点击能重新认领（非永久禁用）→ 空白地址走既有文案
            prefs.readFailure = null
            localVm.testConnection()
            advanceUntilIdle()
            assertEquals("未配置服务器地址", states.last().pingResult)
            job.cancel()
        }

    @Test
    fun `testConnection rethrows CancellationException instead of mapping failure`() =
        runTest(scheduler) {
            val prefs = ThrowingServerUrlPreferences()
            val localVm = newVm(
                SettingsRepository(MapDataStore(), KeyValueStore(prefs), StandardTestDispatcher(scheduler)),
            )
            val states = mutableListOf<SettingsViewModel.UiState>()
            val job = launch { localVm.uiState.collect { states += it } }
            advanceUntilIdle()

            prefs.readFailure = CancellationException("server URL KV read cancelled")
            localVm.testConnection()
            advanceUntilIdle()

            // 取消不映射为失败文案（S3 过滤下 pingResult 落 null）；finally 仍归还旗标
            val last = states.last()
            assertNull(last.pingResult)
            assertFalse(last.pingInFlight)
            job.cancel()
        }

    @Test
    fun `setUiChrome pixel ipod pixel leaves theme pack mode and effects`() =
        runTest(scheduler) {
            val zip = writeFixturePack("10006048.zip")
            vm.importThemePack(zip, "10006048.zip")
            advanceUntilIdle()
            awaitRealCondition { vm.themePacks.value.isNotEmpty() }

            vm.setThemeId("pack:qq10006048")
            vm.setThemeMode("dark")
            vm.setPixelDither(true)
            advanceUntilIdle()

            val seen = mutableListOf<SettingsViewModel.UiState>()
            val job = launch { vm.uiState.collect { seen += it } }
            advanceUntilIdle()
            assertEquals("pixel", seen.last().uiChrome)
            assertEquals("pack:qq10006048", seen.last().themeId)
            assertEquals("dark", seen.last().themeMode)
            assertTrue(seen.last().pixelDither)

            vm.setDeviceColor("black")
            advanceUntilIdle()
            assertEquals("black", seen.last().deviceColor)

            vm.setUiChrome("ipod")
            advanceUntilIdle()
            assertEquals("ipod", seen.last().uiChrome)
            assertEquals("black", seen.last().deviceColor)
            assertEquals("pack:qq10006048", seen.last().themeId)
            assertEquals("dark", seen.last().themeMode)
            assertTrue(seen.last().pixelDither)
            assertEquals(
                SettingsRepository.DEFAULT_PIXEL_SCANLINES,
                seen.last().pixelScanlines,
            )

            vm.setUiChrome("pixel")
            advanceUntilIdle()
            assertEquals("pixel", seen.last().uiChrome)
            assertEquals("black", seen.last().deviceColor)
            assertEquals("pack:qq10006048", seen.last().themeId)
            assertEquals("dark", seen.last().themeMode)
            assertTrue(seen.last().pixelDither)
            assertEquals("black", settings.deviceColor.first())

            job.cancel()
        }

    @Test
    fun `ipodFullscreen defaults true and setter writes through`() = runTest(scheduler) {
        val seen = mutableListOf<Boolean>()
        val job = launch { vm.uiState.collect { seen += it.ipodFullscreen } }
        advanceUntilIdle()
        assertTrue(seen.last())
        assertTrue(settings.ipodFullscreen.first())

        vm.setIpodFullscreen(false)
        advanceUntilIdle()
        assertFalse(seen.last())
        assertFalse(settings.ipodFullscreen.first())

        vm.setIpodFullscreen(true)
        advanceUntilIdle()
        assertTrue(seen.last())
        assertTrue(settings.ipodFullscreen.first())

        job.cancel()
    }

    /** 复用同一 appScope / 真实 PingRepository，仅替换 settings 源（S1 故障注入用） */
    private fun newVm(
        settings: SettingsRepository,
        themePackStore: ThemePackStore? = null,
    ): SettingsViewModel = SettingsViewModel(
        settings = settings,
        api = FakeMeowSyncApi(),
        sessionManager = SessionManager(SessionCookieJar(InMemoryCookieStore())),
        pingRepository = PingRepository(OkHttpClient(), JsonUtil.json),
        json = JsonUtil.json,
        appScope = scope,
        themePackStore = themePackStore,
    ).also { fixtureJobs += it.viewModelScope.coroutineContext.job }

    private fun writeFixturePack(name: String) =
        tmp.newFile(name).toOkioPath().also {
            FileSystem.SYSTEM.write(it) { write(TestZipBuilder.qqPack(fixtureConfig)) }
        }
}

private class ThrowingServerUrlPreferences(
    private val delegate: SharedPreferences = MapSharedPreferences(),
) : SharedPreferences by delegate {
    @Volatile var readFailure: Throwable? = null

    override fun getString(key: String, defValue: String?): String? {
        if (key == "server_url") readFailure?.let { throw it }
        return delegate.getString(key, defValue)
    }
}
