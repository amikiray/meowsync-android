package io.github.aimkiray.meowsync.ui.nav

/**
 * `startDestination` ↔ icicle 持久化串 codec（`MainActivity` onSaveInstanceState /
 * onCreate 恢复分支往返）。抽为纯对象供 JVM 单测（审计 A-⑤ 编排层测试盲区），
 * MainActivity 委托调用。
 *
 * decode 未知串兜底 `Home`（Q6）——仅 `"login"` 精确匹配或 `"login?"` 前缀
 * 走 `Routes.Login` 解码，其余（历史坏数据/未来新增路由的降级读法，含
 * `"loginxyz"`/`"login2"` 这类前缀巧合串）绝不误解码成 login。
 */
internal object StartDestinationCodec {

    fun encode(dest: Any): String = when (dest) {
        Routes.Onboarding -> "onboarding"
        is Routes.Login -> "login?setup=${dest.setup}"
        Routes.Downloads -> "downloads"
        Routes.Player -> "player"
        else -> "home"
    }

    fun decode(raw: String): Any = when (raw) {
        "onboarding" -> Routes.Onboarding
        "downloads" -> Routes.Downloads
        "player" -> Routes.Player
        "home" -> Routes.Home
        else -> if (raw == "login" || raw.startsWith("login?")) {
            Routes.Login(setup = raw.substringAfter("setup=", "false") == "true")
        } else {
            Routes.Home
        }
    }
}
