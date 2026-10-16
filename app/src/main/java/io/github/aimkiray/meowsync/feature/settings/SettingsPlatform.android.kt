package io.github.aimkiray.meowsync.feature.settings

import io.github.aimkiray.meowsync.BuildConfig

/**
 * Android actual：`BuildConfig.VERSION_NAME`/`VERSION_CODE`——与搬迁前
 * `AboutSheet` 直接引用逐字等价（`toString()` 渲染同 `${Int}` 插值结果）。
 */
internal actual val appVersionName: String
    get() = BuildConfig.VERSION_NAME
internal actual val appVersionCode: String
    get() = BuildConfig.VERSION_CODE.toString()
