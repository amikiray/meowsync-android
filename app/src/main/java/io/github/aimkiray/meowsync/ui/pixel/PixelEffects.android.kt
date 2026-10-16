package io.github.aimkiray.meowsync.ui.pixel

import android.provider.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext

/** Android actual：`animator_duration_scale==0` 即系统关动画（一次性快照，与原实现同口径）。 */
@Composable
internal actual fun platformReducedMotionEnabled(): Boolean {
    val context = LocalContext.current
    return remember {
        Settings.Global.getFloat(
            context.contentResolver,
            Settings.Global.ANIMATOR_DURATION_SCALE,
            1f,
        ) == 0f
    }
}
