package io.github.aimkiray.meowsync.ui.pixel

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

/**
 * 平台底垫收口（v5 C-3 续作）：iOS `WindowInsets.navigationBars` 返回 home
 * 手势条区（~34pt），约为 Android 手势导航（~16dp）两倍——miniplayer 丸底
 * 到屏底空出大条透底带、播放页底操作行同被顶高。分台收口：
 * - androidMain = 真实 `navigationBars` 全量（系统导航栏原高度，不动）；
 * - iosMain = 同一 inset 底边截顶 12dp（手势条区视觉死带收敛，丸/底栏
 *   不再悬空）。
 *
 * 两个入口同口径，按消费面二选一：
 * - [platformNavBottomPadding]：视觉垫，`navigationBarsPadding()` 同位替换；
 *   内部经 `windowInsetsPadding` 实现——下游 consumed-insets 抵扣语义保留
 *   （上游已消费处依旧量到 0 不双垫，如 M3 ModalBottomSheet 内）。
 * - [platformNavBottomInsets]：Insets 版，供 `contentWindowInsets` 等需要
 *   `WindowInsets` 值的参数位（@Composable——`navigationBars` 取值本就需要
 *   composition 上下文）。
 *
 * 只收 `navigationBars` 底边：statusBars/ime/safeDrawing 等一律不在本收口
 * 范围，`consumeWindowInsets` 语义调用（防双垫标记，非视觉垫）不经本 helper。
 */
internal expect fun Modifier.platformNavBottomPadding(): Modifier

@Composable
internal expect fun platformNavBottomInsets(): WindowInsets
