package io.github.aimkiray.meowsync.feature.settings

import androidx.compose.runtime.Composable
import okio.Path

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

/** iPod 沉浸式全屏显示支持：Android = true（隐藏系统栏）；iOS = false。 */
internal expect val ipodFullscreenSupported: Boolean

/**
 * 主题包文件选择缝（themepack-A §5.5）：
 * - Android：SAF `OpenDocument`（zip mime + 通配兜底）→ contentResolver 有界流拷到
 *   `themePacksScratch` 暂存件后回调 Path + DISPLAY_NAME 文件名（取不到则 null）；
 * - iOS：`UIDocumentPickerViewController`（UTTypeZIP + UTTypeData 兜底）→
 *   security-scoped 源经 `NSFileHandle` 有界流拷到 `themePacksScratch` 暂存件
 *   后回调 Path + `lastPathComponent` 文件名。
 *
 * 返回值为「拉起系统选择器」的 launcher 闭包；选择器取消 → 静默不回调。
 * 拷贝层只保证有界（64MiB 硬上限截断）——大小/格式护栏仍归 parser/store
 * 统一判定（§4.3），错误文案经 `ThemePackError` 映射出口。
 */
@Composable
internal expect fun rememberThemePackPicker(
    onPicked: (path: Path, fileNameHint: String?) -> Unit,
): (() -> Unit)?
