package io.github.aimkiray.meowsync.feature.settings

import io.github.aimkiray.meowsync.core.data.SettingsRepository
import io.github.aimkiray.meowsync.core.network.InMemoryCookieStore
import io.github.aimkiray.meowsync.core.network.PingRepository
import io.github.aimkiray.meowsync.core.network.SessionCookieJar
import io.github.aimkiray.meowsync.core.network.SessionManager
import io.github.aimkiray.meowsync.core.util.JsonUtil
import io.github.aimkiray.meowsync.feature.FakeMeowSyncApi
import io.github.aimkiray.meowsync.feature.fakeSettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

/**
 * §14 设置屏 `SettingsViewModel` 回归（纯 JVM——MapDataStore/MapSharedPreferences 装配）：
 * - §9.1 `uiState.loopMode` 透传 `SettingsRepository.loopMode` 真源流（脏值兜底 NONE），
 *   `setLoopMode` 写穿 DataStore——QueueManager 收流镜像不在本 VM 职责内（F1 单向）；
 * - 白名单外取值被 repo `require` 拒写，uiState 维持原值（runCatching 吞错不崩）。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SettingsViewModelTest {

    private lateinit var scheduler: TestCoroutineScheduler
    private lateinit var scope: CoroutineScope
    private lateinit var settings: SettingsRepository
    private lateinit var vm: SettingsViewModel

    @Before
    fun setUp() {
        // 单 scheduler 双向共享（Main/appScope）——QueueViewModelTest 同款装配
        scheduler = TestCoroutineScheduler()
        Dispatchers.setMain(StandardTestDispatcher(scheduler))
        scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(scheduler))
        settings = fakeSettingsRepository()
        vm = SettingsViewModel(
            settings = settings,
            api = FakeMeowSyncApi(),
            sessionManager = SessionManager(SessionCookieJar(InMemoryCookieStore())),
            pingRepository = PingRepository(OkHttpClient(), JsonUtil.json),
            json = JsonUtil.json,
            appScope = scope,
        )
    }

    @After
    fun tearDown() {
        scope.cancel()
        Dispatchers.resetMain()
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
        // 真源与 uiState 均保持 NONE
        vm.setLoopMode("BOGUS")
        advanceUntilIdle()
        assertEquals("NONE", settings.loopMode.first())
        assertEquals("NONE", seen.last())

        job.cancel()
    }
}
