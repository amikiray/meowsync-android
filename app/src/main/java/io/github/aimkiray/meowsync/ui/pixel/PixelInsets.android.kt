package io.github.aimkiray.meowsync.ui.pixel

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

/** Android actual：`navigationBars` 即真实系统导航栏高度——全量透传，原语义零变化。 */
internal actual fun Modifier.platformNavBottomPadding(): Modifier =
    navigationBarsPadding()

@Composable
internal actual fun platformNavBottomInsets(): WindowInsets =
    WindowInsets.navigationBars
