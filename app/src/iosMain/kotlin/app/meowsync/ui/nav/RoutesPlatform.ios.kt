package app.meowsync.ui.nav

import androidx.lifecycle.SavedStateHandle

/**
 * iOS actual：iOS 无 nav-compose typed-route——`SavedStateHandle` 按属性名直取；
 * 缺键抛 `IllegalStateException`（android `toRoute` 参数缺失同归异常）。
 */
internal actual fun SavedStateHandle.toPlaylistRoute(): Routes.Playlist =
    Routes.Playlist(id = checkNotNull(get<String>("id")) { "playlist route missing id" })
