package io.github.aimkiray.meowsync.ui.theme

import io.github.aimkiray.meowsync.core.download.PlatformLock
import io.github.aimkiray.meowsync.core.download.withLock

/**
 * F-08 iOS 系统栏前景与沉浸式全屏桥接单例——K/N object 导出 `IosStatusBarAppearance.shared`，
 * 由 `HostingContainerViewController`（`window.rootViewController`）直接消费：
 * - [darkTheme]：状态栏背后底色明暗（黑机身/黑边/深色主题 → true → `.lightContent` 白字，
 *   浅底 → false → `.darkContent` 深字），与 [schemeOverride] 完全正交；
 * - [schemeOverride]：应用内容强制色板（dark/light → true/false，system → null）→
 *   驱动 `overrideUserInterfaceStyle`（键盘/弹窗随内容主题，system 模式为 `.unspecified`
 *   确保 `isSystemInDarkTheme()` 永不自锁）；
 * - [statusBarHidden]：iPod 沉浸式全屏（驱动 `prefersStatusBarHidden` /
 *   `prefersHomeIndicatorAutoHidden` / `preferredScreenEdgesDeferringSystemGestures`）；
 * - [addListener]：由 [PlatformLock] 保护并发读写与反注册，通知在锁外按快照派发防止重入死锁。
 */
object IosStatusBarAppearance {
    private val lock = PlatformLock()
    private var _darkTheme: Boolean = false
    private var _schemeOverride: Boolean? = null
    private var _statusBarHidden: Boolean = false
    private val listeners = mutableListOf<() -> Unit>()

    /** true=深底（状态栏后为深色机身/黑边/深色主题）→ root VC 报 `.lightContent` */
    val darkTheme: Boolean
        get() = lock.withLock { _darkTheme }

    /** 应用内容强制色板：dark/light → true/false，system → null（nil=不覆写、随系统） */
    val schemeOverride: Boolean?
        get() = lock.withLock { _schemeOverride }

    /** true = iPod 沉浸式全屏（隐藏状态栏与 Home 指示条、边缘手势二次确认） */
    val statusBarHidden: Boolean
        get() = lock.withLock { _statusBarHidden }

    /** 注册外观变更监听，返回幂等注销闭包（跨线程安全）。 */
    fun addListener(block: () -> Unit): () -> Unit {
        lock.withLock { listeners += block }
        var active = true
        return {
            lock.withLock {
                if (active) {
                    active = false
                    listeners.remove(block)
                }
            }
        }
    }

    internal fun update(dark: Boolean, schemeOverride: Boolean?) {
        val snapshot = lock.withLock {
            if (_darkTheme == dark && _schemeOverride == schemeOverride) return
            _darkTheme = dark
            _schemeOverride = schemeOverride
            listeners.toList()
        }
        snapshot.forEach { it() }
    }

    internal fun updateFullscreen(hidden: Boolean) {
        val snapshot = lock.withLock {
            if (_statusBarHidden == hidden) return
            _statusBarHidden = hidden
            listeners.toList()
        }
        snapshot.forEach { it() }
    }
}
