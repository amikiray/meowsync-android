package io.github.aimkiray.meowsync.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect

/**
 * iOS actual（F-08）：把解析后 `dark`+`schemeOverride` 校写进
 * [IosStatusBarAppearance]——Swift 容器 VC `preferredStatusBarStyle` 读
 * `darkTheme` 答字色、`preferredColorScheme`/`overrideUserInterfaceStyle`
 * 随 `schemeOverride` 覆写 trait（system 模式 null 不覆写——否则
 * `isSystemInDarkTheme()` 读覆写值致自锁）。`SideEffect` 无 key、每重组
 * 校写：初值即落真值（VC 首次查询即得），[IosStatusBarAppearance.update]
 * 内部去重、只在变化沿 `addListener` 回调（Swift 侧已挂
 * `setNeedsStatusBarAppearanceUpdate`+`StatusBarTheme` 刷新）——App 内切
 * theme_mode 状态栏字色即时翻转。common 无 `LocalView` 等价物，UIKit 侧
 * 更新只能经此桥。
 */
@Composable
internal actual fun SystemBarAppearanceEffect(dark: Boolean, schemeOverride: Boolean?) {
    SideEffect {
        IosStatusBarAppearance.update(dark, schemeOverride)
    }
}
