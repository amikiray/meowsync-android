package io.github.aimkiray.meowsync.ui.components

import io.github.aimkiray.meowsync.feature.player.MINI_PLAYER_HIDDEN_ROUTES
import io.github.aimkiray.meowsync.ui.adaptive.WindowWidthClass
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * U-LAYOUT 壳层底槽/导航显隐纯逻辑（[showsHomeTabBar] / [showsHomeNavRail] /
 * [isBottomBarEmpty]）：Compact/Medium 与原式逐值等价锁 + Expanded Rail 形态 +
 * `tabBarMounted` 闸后挂载态口径（转场窗口内底衬与 chrome 同闸）。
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
                    // 等价锁取落定态口径：tabBarMounted = 路由意愿 showsHomeTabBar
                    // kotlin.test 签名为 (expected, actual, message)——message 挪尾
                    assertEquals(
                        old,
                        isBottomBarEmpty(
                            route,
                            widthClass,
                            hasCurrent,
                            tabBarMounted = showsHomeTabBar(route, widthClass),
                        ),
                        "route=$route widthClass=$widthClass hasCurrent=$hasCurrent",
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
                tabBarMounted = true,
            ),
        )
        assertTrue(
            isBottomBarEmpty(
                "playlist",
                WindowWidthClass.Compact,
                hasCurrent = true,
                chromeSuppressed = true,
                tabBarMounted = false,
            ),
        )
        // 默认 false 不改变既有判定（home+有曲+TabBar 在场 → 不透底）
        assertFalse(
            isBottomBarEmpty(
                "home",
                WindowWidthClass.Compact,
                hasCurrent = true,
                tabBarMounted = true,
            ),
        )
    }

    @Test
    fun `isBottomBarEmpty - Expanded home 空队列透底 有曲不透底`() {
        // Expanded home 无 TabBar：空队列 → 透底（MiniPlayer 同样早退）
        assertTrue(
            isBottomBarEmpty(
                "home",
                WindowWidthClass.Expanded,
                hasCurrent = false,
                tabBarMounted = false,
            ),
        )
        // 有当前曲 → MiniPlayer 在槽内 → 画 pxSurface
        assertFalse(
            isBottomBarEmpty(
                "home",
                WindowWidthClass.Expanded,
                hasCurrent = true,
                tabBarMounted = false,
            ),
        )
        // Expanded 非 home 有曲 → MiniPlayer 仍在 → 不透底
        assertFalse(
            isBottomBarEmpty(
                "playlist",
                WindowWidthClass.Expanded,
                hasCurrent = true,
                tabBarMounted = false,
            ),
        )
    }

    @Test
    fun `isBottomBarEmpty - tabBarMounted 闸后口径覆盖转场窗口`() {
        // pop→home 转场窗口：route 已翻转 home、TabBar 待 RESUMED 才挂载
        // ——空队列下判空透底，不提前给空槽裸画 pxSurface
        assertTrue(
            isBottomBarEmpty(
                "home",
                WindowWidthClass.Compact,
                hasCurrent = false,
                tabBarMounted = false,
            ),
        )
        // 反向（home→other）转场窗口：route 已离开 home、TabBar 仍在槽内
        // 走 exit 动画——判非空，pxSurface 陪 chrome 同帧撤离
        assertFalse(
            isBottomBarEmpty(
                "playlist",
                WindowWidthClass.Compact,
                hasCurrent = false,
                tabBarMounted = true,
            ),
        )
    }

    @Test
    fun `showsHomeTabBar showsHomeNavRail - 互斥且仅 home`() {
        for (route in routes) {
            for (widthClass in WindowWidthClass.entries) {
                val bar = showsHomeTabBar(route, widthClass)
                val rail = showsHomeNavRail(route, widthClass)
                // 互斥（kotlin.test：message 挪尾）
                assertFalse(bar && rail, "route=$route widthClass=$widthClass")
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
