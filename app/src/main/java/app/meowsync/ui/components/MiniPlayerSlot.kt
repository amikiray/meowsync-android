package app.meowsync.ui.components

import androidx.compose.runtime.Composable
import app.meowsync.feature.player.MiniPlayer

/**
 * §13.2 MiniPlayer 槽位契约（§17.5）：U5 声明签名，U6
 * `feature/player/MiniPlayer.kt` 提供实现，MainActivity 的 Scaffold
 * bottomBar 调本槽。
 *
 * 显隐门控由 U6 MiniPlayer 内置（隐藏路由 = player/queue/lyrics/onboarding/
 * login，`queueState.current == null` 不渲染）——本槽纯透传，不重复判定。
 */
@Composable
fun MiniPlayerSlot(
    currentRoute: String?,
    onExpand: () -> Unit,
) {
    MiniPlayer(currentRoute = currentRoute, onExpand = onExpand)
}
