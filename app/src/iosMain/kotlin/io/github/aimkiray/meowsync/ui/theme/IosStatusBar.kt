package io.github.aimkiray.meowsync.ui.theme

/**
 * F-08 iOS 状态栏前景桥接单例——K/N object 导出 `IosStatusBarAppearance.shared`，
 * Compose 解析后主题 → iOS 系统栏外观桥（写入方：`SystemBarAppearanceEffect`；
 * 消费方：Swift 容器 `preferredStatusBarStyle` + SwiftUI `preferredColorScheme`
 * 双通道同源）：
 * - [darkTheme]：解析后暗色（含 system 跟随）——`SystemBarAppearanceEffect`
 *   每重组校写的真值源；VC `preferredStatusBarStyle` 读它答 `.lightContent`
 *   （深底）/`.darkContent`（浅底）；
 * - [schemeOverride]：应用强制色板（theme_mode=dark/light → true/false，
 *   system → null——覆写 trait 只在强制模式下挂，否则 `isSystemInDarkTheme()`
 *   读到的是覆写值而非系统值，system 跟随将自锁失效——此门控是本设计正确性
 *   前提）；
 * - [addListener]：Swift 侧 `viewDidLoad`/`onAppear` 注册的翻转沿回调——写值
 *   本身不推 UIKit/SwiftUI，须由此回调触发 `setNeedsStatusBarAppearanceUpdate`
 *   与 `StatusBarTheme` 刷新，否则 App 内切主题后状态栏字色滞留旧值。
 *
 * `Info.plist` 不加 `UIViewControllerBasedStatusBarAppearance`——缺省
 * true=VC 制，正是本桥所需（SPEC-components F-08）。
 */
object IosStatusBarAppearance {
    /** true=深底（App 深色主题）→ VC 应报 lightContent */
    var darkTheme: Boolean = false
        private set

    /** 强制色板：dark/light → true/false，system → null（nil=不覆写、随系统） */
    var schemeOverride: Boolean? = null
        private set

    private val listeners = mutableListOf<() -> Unit>()

    /** Swift 容器/Scene 注册：值变更后沿回调刷状态栏字色与色板覆写 */
    fun addListener(block: () -> Unit) {
        listeners += block
    }

    internal fun update(dark: Boolean, schemeOverride: Boolean?) {
        if (darkTheme == dark && this.schemeOverride == schemeOverride) return
        darkTheme = dark
        this.schemeOverride = schemeOverride
        listeners.forEach { it() }
    }
}
