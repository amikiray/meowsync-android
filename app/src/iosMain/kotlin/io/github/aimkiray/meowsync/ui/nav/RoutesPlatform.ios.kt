package io.github.aimkiray.meowsync.ui.nav

import androidx.lifecycle.SavedStateHandle

/**
 * iOS actual：路由参数经 `SavedStateHandle` 按属性名直取——本 actual 的
 * 存在理由即此直取口径（非 nav-compose 缺 iOS typed-route：JetBrains
 * navigation fork 的 iOS 变体本具 `toRoute` 面）；缺键抛
 * `IllegalStateException`（android `toRoute` 参数缺失同归异常）。
 */
internal actual fun SavedStateHandle.toPlaylistRoute(): Routes.Playlist =
    Routes.Playlist(id = checkNotNull(get<String>("id")) { "playlist route missing id" })
