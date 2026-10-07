package app.meowsync.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.unit.sp

/** §13.3 M3 默认字体族——仅 `labelLarge` 收紧字距（badge/按钮文案观感贴近 Web 端）。 */
val MeowTypography = Typography(
    labelLarge = Typography().labelLarge.copy(letterSpacing = 0.sp),
)
