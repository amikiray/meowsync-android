package io.github.aimkiray.meowsync.ui.pixel

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import platform.UIKit.UIAccessibilityIsReduceMotionEnabled

/** iOS actual：`UIAccessibilityIsReduceMotionEnabled()`（与 Android 快照口径一致，compose 时取一次）。 */
@Composable
internal actual fun platformReducedMotionEnabled(): Boolean =
    remember { UIAccessibilityIsReduceMotionEnabled() }
