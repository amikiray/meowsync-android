package app.meowsync.ui.components

import app.meowsync.feature.player.MINI_PLAYER_HIDDEN_ROUTES
import app.meowsync.ui.adaptive.WindowWidthClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * U-LAYOUT 壳层底槽/导航显隐纯逻辑（[showsHomeTabBar] / [showsHomeNavRail] /
 * [isBottomBarEmpty]）：Compact/Medium 与原式逐值等价锁 + Expanded Rail 形态。
 */
class AppScaffoldLogicTest {

    private val routes = listOf("home", "playlist", "player", "queue", "lyrics", "login", "onboarding", null)

    @Test
    fun `isBottomBarEmpty - Compact Medium 与旧式逐值等价`() {
        for (widthClass in listOf(WindowWidthClass.Compact, WindowWidthClass.Medium)) {
            for (route in routes) {
                for (hasCurrent in listOf(true, false)) {
                    val old = route != "home" &&
                        (route in MINI_PLAYER_HIDDEN_ROUTES || !hasCurrent)
                    assertEquals(
                        "route=$route widthClass=$widthClass hasCurrent=$hasCurrent",
                        old,
                        isBottomBarEmpty(route, widthClass, hasCurrent),
                    )
                }
            }
        }
    }

    @Test
    fun `isBottomBarEmpty - chromeSuppressed 恒透底`() {
        // sheet 在场（含退场动画）抑制 chrome：home 有 TabBar 也恒透底
        assertTrue(
            isBottomBarEmpty(
                "home",
                WindowWidthClass.Compact,
                hasCurrent = true,
                chromeSuppressed = true,
            ),
        )
        assertTrue(
            isBottomBarEmpty(
                "playlist",
                WindowWidthClass.Compact,
                hasCurrent = true,
                chromeSuppressed = true,
            ),
        )
        // 默认 false 不改变既有判定（home+有曲 → 不透底）
        assertFalse(isBottomBarEmpty("home", WindowWidthClass.Compact, hasCurrent = true))
    }

    @Test
    fun `isBottomBarEmpty - Expanded home 空队列透底 有曲不透底`() {
        // Expanded home 无 TabBar：空队列 → 透底（MiniPlayer 同样早退）
        assertTrue(isBottomBarEmpty("home", WindowWidthClass.Expanded, hasCurrent = false))
        // 有当前曲 → MiniPlayer 在槽内 → 画 pxSurface
        assertFalse(isBottomBarEmpty("home", WindowWidthClass.Expanded, hasCurrent = true))
        // Expanded 非 home 有曲 → MiniPlayer 仍在 → 不透底
        assertFalse(isBottomBarEmpty("playlist", WindowWidthClass.Expanded, hasCurrent = true))
    }

    @Test
    fun `showsHomeTabBar showsHomeNavRail - 互斥且仅 home`() {
        for (route in routes) {
            for (widthClass in WindowWidthClass.entries) {
                val bar = showsHomeTabBar(route, widthClass)
                val rail = showsHomeNavRail(route, widthClass)
                // 互斥
                assertFalse("route=$route widthClass=$widthClass", bar && rail)
                // 仅 home 路由可出现任一形态
                if (route != "home") {
                    assertFalse(bar)
                    assertFalse(rail)
                }
            }
        }
        // home 三分档：Compact/Medium → Bar；Expanded → Rail
        assertTrue(showsHomeTabBar("home", WindowWidthClass.Compact))
        assertTrue(showsHomeTabBar("home", WindowWidthClass.Medium))
        assertFalse(showsHomeTabBar("home", WindowWidthClass.Expanded))
        assertTrue(showsHomeNavRail("home", WindowWidthClass.Expanded))
    }
}
