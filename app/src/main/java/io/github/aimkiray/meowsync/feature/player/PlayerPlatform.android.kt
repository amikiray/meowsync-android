package io.github.aimkiray.meowsync.feature.player

import android.os.SystemClock
import android.widget.Toast
import coil3.PlatformContext

/** Android actual：与原 `Toast.makeText(context, msg, LENGTH_SHORT).show()` 同一调用链逐字保留。 */
internal actual fun showShortToast(context: PlatformContext, message: String) {
    Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
}

/** Android actual：`SystemClock.uptimeMillis()`——与 `PointerInputChange.uptimeMillis`（MotionEvent 基）同基。 */
internal actual fun platformUptimeMillis(): Long = SystemClock.uptimeMillis()
