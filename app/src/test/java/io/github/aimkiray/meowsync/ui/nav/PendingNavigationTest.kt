package io.github.aimkiray.meowsync.ui.nav

import app.cash.turbine.test
import io.github.aimkiray.meowsync.core.network.SessionManager
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * `PendingNavigation` 分流/挂起槽纯逻辑（dispatch→emit vs hold、consumeHeld
 * 一次性、session 门槛 [shouldDeliverPending]——与 MainActivity icicle
 * `sessionAuthed` 判定逐字同义，UNKNOWN 回退 restoredDest 代理）。
 *
 * 注意：`PendingNavigation` 是进程级 object（单例）——各用例前后清 held
 * 槽防测试间污染；`events`（replay=0 + buffer + DROP_OLDEST）在无订阅时
 * 不存值，无需额外清理。
 *
 * 覆盖边界说明：`emit` 的 tryEmit→holdForRestore 回退分支（TOCTOU 修补）
 * 在当前 buffer 配置下不可达——`DROP_OLDEST` 永不挂起、无订阅时 tryEmit
 * 直丢也返回 true，仅 `subscriptionCount` 判定与 `tryEmit` 之间 collector
 * 销毁的竞态窗口才可能触发，而 `subscriptionCount`/`_events` 均不可注入
 * mock，无法不改生产代码构造 tryEmit=false。故回退语义由「无订阅→held」
 * 用例等价覆盖（观测结果一致：目标进 held 槽待 drain）。
 */
class PendingNavigationTest {

    @Before
    @After
    fun cleanHeld() {
        PendingNavigation.consumeHeld()
    }

    @Test
    fun `routeFor - 已知目标映射路由对象 未知返回 null`() {
        assertEquals(Routes.Downloads, PendingNavigation.routeFor("downloads"))
        assertEquals(Routes.Player, PendingNavigation.routeFor("player"))
        assertNull(PendingNavigation.routeFor(null))
        assertNull(PendingNavigation.routeFor("garbage"))
    }

    @Test
    fun `dispatchTarget - 无订阅挂起 held 槽`() {
        PendingNavigation.dispatchTarget("downloads")
        assertEquals(Routes.Downloads, PendingNavigation.consumeHeld())
    }

    @Test
    fun `dispatchTarget - 未识别目标不投递不挂起`() {
        PendingNavigation.dispatchTarget("garbage")
        PendingNavigation.dispatchTarget(null)
        assertNull(PendingNavigation.consumeHeld())
    }

    @Test
    fun `dispatchTarget - 有存活订阅即时 emit 不挂起`() = runTest {
        PendingNavigation.events.test {
            PendingNavigation.dispatchTarget("player")
            assertEquals(Routes.Player, awaitItem())
            cancelAndIgnoreRemainingEvents()
        }
        assertNull(PendingNavigation.consumeHeld())
    }

    @Test
    fun `consumeHeld - 取出即清一次性`() {
        PendingNavigation.holdForRestore(Routes.Downloads)
        assertEquals(Routes.Downloads, PendingNavigation.consumeHeld())
        assertNull(PendingNavigation.consumeHeld())
    }

    @Test
    fun `holdForRestore - 并发覆盖只留最后一笔`() {
        PendingNavigation.holdForRestore(Routes.Downloads)
        PendingNavigation.holdForRestore(Routes.Player)
        assertEquals(Routes.Player, PendingNavigation.consumeHeld())
        assertNull(PendingNavigation.consumeHeld())
    }

    @Test
    fun `shouldDeliverPending - OPEN 与 LOGGED_IN 放行`() {
        assertTrue(shouldDeliverPending(SessionManager.SessionState.OPEN, Routes.Home))
        assertTrue(shouldDeliverPending(SessionManager.SessionState.LOGGED_IN, Routes.Home))
        // 已认证态不看 restoredDest——icicle 残影为 Login 也放行（S3 假阴性修复）
        assertTrue(shouldDeliverPending(SessionManager.SessionState.LOGGED_IN, Routes.Login()))
    }

    @Test
    fun `shouldDeliverPending - LOGGED_OUT 与 SETUP_REQUIRED 任意 restoredDest 丢弃`() {
        assertFalse(shouldDeliverPending(SessionManager.SessionState.LOGGED_OUT, Routes.Home))
        assertFalse(shouldDeliverPending(SessionManager.SessionState.LOGGED_OUT, Routes.Login()))
        assertFalse(shouldDeliverPending(SessionManager.SessionState.LOGGED_OUT, null))
        assertFalse(shouldDeliverPending(SessionManager.SessionState.SETUP_REQUIRED, Routes.Home))
        assertFalse(shouldDeliverPending(SessionManager.SessionState.SETUP_REQUIRED, Routes.Onboarding))
    }

    @Test
    fun `shouldDeliverPending - UNKNOWN 回退 restoredDest 代理门槛`() {
        // 与 MainActivity icicle 分支逐字同义：恢复/起步路由非 login/onboarding
        // 才放行（杀进程+icicle 恢复+通知 tap 路径经 Home 代理放行的首要场景）
        assertTrue(shouldDeliverPending(SessionManager.SessionState.UNKNOWN, Routes.Home))
        assertTrue(shouldDeliverPending(SessionManager.SessionState.UNKNOWN, Routes.Downloads))
        assertFalse(shouldDeliverPending(SessionManager.SessionState.UNKNOWN, Routes.Login()))
        assertFalse(shouldDeliverPending(SessionManager.SessionState.UNKNOWN, Routes.Onboarding))
    }
}
