package io.github.aimkiray.meowsync.feature.onboarding

import androidx.navigation.NavController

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
 * 返回兜底（Q5/S2-4）：`popBackStack` 栈空返回 false 时兜底跳 home 清栈——
 * 通知落地单栈（routeFor 只映射 player/downloads，作 startDestination 时
 * 返回栈为空）返回键/关闭钮不会退壳白屏。queue/lyrics 不会真作落地页，
 * 对它们本收口是防御性兜底。player/queue/lyrics/downloads 四屏共用。
 */
internal fun NavController.popOrHome() {
    if (!popBackStack()) {
        navigateTo(NavTarget("home", clearBackStack = true))
    }
}
