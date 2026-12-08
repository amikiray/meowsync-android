package io.github.aimkiray.meowsync.ui.theme

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat

/** Android actual：按解析后 `dark` 覆写状态栏/导航栏图标亮度（语义逐字原样自 MeowSyncTheme 移出）。`schemeOverride` 形参收下不用——iOS 专用（覆写 traitCollection 色板）；Android system-bars 由下方 WindowCompat `isAppearanceLight*` 全权处理已达同等效果，色板无需覆写（F-08）。 */
@Composable
internal actual fun SystemBarAppearanceEffect(dark: Boolean, schemeOverride: Boolean?) {
    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = view.context.findActivity()?.window ?: return@SideEffect
            WindowCompat.getInsetsController(window, view).apply {
                isAppearanceLightStatusBars = !dark
                isAppearanceLightNavigationBars = !dark
            }
        }
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
