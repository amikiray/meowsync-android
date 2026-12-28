package io.github.aimkiray.meowsync.core.util

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Shared foreground/background lifecycle signal across Android and iOS.
 * Background loops (reachability probing, sync retries, position/lyrics polling)
 * observe [isForeground] so the app stays idle when no UI is visible.
 */
class AppForegroundState(initialForeground: Boolean = false) {
    private val _isForeground = MutableStateFlow(initialForeground)
    val isForeground: StateFlow<Boolean> = _isForeground.asStateFlow()

    fun setForeground(foreground: Boolean) {
        _isForeground.value = foreground
    }
}
