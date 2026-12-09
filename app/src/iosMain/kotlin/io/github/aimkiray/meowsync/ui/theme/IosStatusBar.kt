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
    /** true=深底（状态栏后为深色机身/黑边/深色主题）→ VC 应报 lightContent */
    var darkTheme: Boolean = false
        private set

    /** 应用内容强制色板：dark/light → true/false，system → null（nil=不覆写、随系统） */
    var schemeOverride: Boolean? = null
        private set

    /**
     * SwiftUI WindowGroup 顶层色板覆写：在强制主题模式下跟随 [darkTheme]（解决 iPod
     * 「浅色 LCD + 黑色机身/黑边」或「深色 LCD + 银色机身」时 UIHostingController 状态栏
     * 字色与机身底色冲突）；system 模式下保持 null 防止覆写 traitCollection 导致
     * `isSystemInDarkTheme()` 自锁。
     */
    val windowSchemeOverride: Boolean?
        get() = if (schemeOverride != null) darkTheme else null

    /** true = iPod 沉浸式全屏（隐藏状态栏与 Home 指示条、边缘手势二次确认） */
    var statusBarHidden: Boolean = false
        private set

    private val listeners = mutableListOf<() -> Unit>()

    /** Swift 容器/Scene 注册：值变更后沿回调刷状态栏字色/显隐与色板覆写；返回幂等注销闭包 */
    fun addListener(block: () -> Unit): () -> Unit {
        listeners += block
        var active = true
        return {
            if (active) {
                active = false
                listeners.remove(block)
            }
        }
    }

    internal fun update(dark: Boolean, schemeOverride: Boolean?) {
        if (darkTheme == dark && this.schemeOverride == schemeOverride) return
        darkTheme = dark
        this.schemeOverride = schemeOverride
        notifyListeners()
    }

    internal fun updateFullscreen(hidden: Boolean) {
        if (statusBarHidden == hidden) return
        statusBarHidden = hidden
        notifyListeners()
    }

    private fun notifyListeners() {
        listeners.toList().forEach { it() }
    }
}
