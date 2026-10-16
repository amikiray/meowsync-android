package io.github.aimkiray.meowsync.feature.settings

/**
 * `AboutSheet`「版本」行数据源——`BuildConfig` 仅 Android Gradle 生成：
 * - androidMain：`BuildConfig.VERSION_NAME`/`VERSION_CODE`；
 * - iosMain：`NSBundle` `CFBundleShortVersionString`/`CFBundleVersion`
 *   （键缺失时回落 "?" 占位——显示件，不影响行为）。
 * `appVersionCode` 取 String 承载：Android `VERSION_CODE.toString()` 与 iOS
 * `CFBundleVersion` 原文逐字渲染，避免 iOS 非数字构建号被 `toInt` 吞掉。
 */
internal expect val appVersionName: String
internal expect val appVersionCode: String
