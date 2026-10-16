package io.github.aimkiray.meowsync.ui.nav

import androidx.lifecycle.SavedStateHandle

/**
 * `playlist/{id}` 路由参数解码（`PlaylistViewModel` 用）——
 * - androidMain：委托 `SavedStateHandle.toRoute<Routes.Playlist>()`（Navigation
 *   typed-route 真解码——URL 解码/默认值/类型转换语义逐字保真）；
 * - iosMain：`SavedStateHandle["id"]` 直取（iOS 无 nav-compose；键名=属性名，
 *   缺键按 toRoute 同口径抛错）。
 */
internal expect fun SavedStateHandle.toPlaylistRoute(): Routes.Playlist
