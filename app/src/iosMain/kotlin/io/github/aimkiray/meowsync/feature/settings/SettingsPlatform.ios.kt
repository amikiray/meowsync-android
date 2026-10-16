package io.github.aimkiray.meowsync.feature.settings

import platform.Foundation.NSBundle

/**
 * iOS actual：`NSBundle` `CFBundleShortVersionString`/`CFBundleVersion`——
 * 同语义字段；键缺失/非 String 时 "?" 占位（AboutSheet 纯展示件，不抛）。
 */
internal actual val appVersionName: String
    get() = NSBundle.mainBundle
        .objectForInfoDictionaryKey("CFBundleShortVersionString") as? String ?: "?"
internal actual val appVersionCode: String
    get() = NSBundle.mainBundle
        .objectForInfoDictionaryKey("CFBundleVersion") as? String ?: "?"
