package io.github.aimkiray.meowsync.core.util

import android.os.SystemClock

/** Android actual：`SystemClock.elapsedRealtime()` 逐字委托（含 deep sleep 计时）。 */
internal actual fun platformMonotonicMillis(): Long = SystemClock.elapsedRealtime()
