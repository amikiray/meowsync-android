package io.github.aimkiray.meowsync.ui.nav

import androidx.lifecycle.SavedStateHandle
import androidx.navigation.toRoute

/**
 * Android actual：Navigation typed-route `toRoute` 真解码——URL 解码/默认值/
 * 序列化还原语义与搬迁前逐字等价。
 */
internal actual fun SavedStateHandle.toPlaylistRoute(): Routes.Playlist =
    toRoute<Routes.Playlist>()
