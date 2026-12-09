package io.github.aimkiray.meowsync.feature.onboarding

import androidx.compose.runtime.staticCompositionLocalOf
import androidx.navigation.NavController
import io.github.aimkiray.meowsync.ui.nav.routeBase

/**
 * Current destination's [androidx.navigation.NavBackStackEntry.id] provided by `MeowSyncNavHost`
 * so per-screen back buttons cannot double-pop an adjacent destination during exit transitions.
 */
internal val LocalNavEntryId = staticCompositionLocalOf<String?> { null }

/**
 * §13.1 路由跳转统一收口（U7 各屏共用）：
 * `clearBackStack` 时 `popUpTo(0) inclusive` 清栈——登录/ onboarding 完成
 * 进 home 后不允许返回到鉴权链路。
 *
 * T6d-S3：自 `OnboardingScreen.kt` 原样迁 commonMain（同包 internal，
 * androidMain 各屏引用面零改）——player/queue/lyrics 屏入 common 需引用。
 */
internal fun NavController.navigateTo(target: NavTarget) {
    navigate(target.route) {
        launchSingleTop = true
        if (target.clearBackStack) {
            popUpTo(0) { inclusive = true }
        }
    }
}

/**
 * Safe per-entry back pop: ignores duplicate taps from an already-exiting entry and
 * refuses to pop the last remaining root entry (which would leave NavHost blank).
 */
internal fun NavController.popEntrySafely(entryId: String? = null): Boolean {
    if (entryId != null && currentBackStackEntry?.id != entryId) return false
    if (previousBackStackEntry == null) return false
    return popBackStack()
}

/**
 * 返回兜底（Q5/S2-4）：校验 [entryId] 归属防退场双击越级多 pop；有前序栈项时正常 pop
 * （若异常返回 false 则兜底回 home）；单栈落地页直接回 home，绝不 pop 掉根部 home 造成白屏。
 */
internal fun NavController.popOrHome(entryId: String? = null) {
    if (entryId != null && currentBackStackEntry?.id != entryId) return
    if (previousBackStackEntry != null) {
        if (!popBackStack()) {
            navigateTo(NavTarget("home", clearBackStack = true))
        }
    } else if (routeBase(currentBackStackEntry?.destination?.route) != "home") {
        navigateTo(NavTarget("home", clearBackStack = true))
    }
}
