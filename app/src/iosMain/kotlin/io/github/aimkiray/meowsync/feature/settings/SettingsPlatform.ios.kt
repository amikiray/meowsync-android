package io.github.aimkiray.meowsync.feature.settings

import androidx.compose.runtime.Composable
import okio.Path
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

/**
 * iOS actual：v1 无导入能力（themepack-A §8.2 降级）——恒 null，
 * 调用侧经 `themePackImportSupported` 门控不渲染入口，不会触达本缝。
 */
@Composable
internal actual fun rememberThemePackPicker(
    onPicked: (path: Path, fileNameHint: String?) -> Unit,
): (() -> Unit)? = null
