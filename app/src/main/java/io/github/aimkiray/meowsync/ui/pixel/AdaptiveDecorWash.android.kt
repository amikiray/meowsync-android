package io.github.aimkiray.meowsync.ui.pixel

import android.graphics.Bitmap
import coil3.request.ImageRequest
import coil3.request.bitmapConfig

/**
 * Android actual：采样请求钉 `bitmapConfig(ARGB_8888)` 软件位图——coil3
 * Android 默认给可硬件加速的位图解 HARDWARE config，`renderPainterAvg`
 * 把该 BitmapPainter 重绘进软件 ImageBitmap canvas 即抛
 * `Software rendering doesn't support hardware bitmaps`（release 实机
 * 崩溃锚）。`bitmapConfig` 为 coil3 android-only 扩展（commonMain 无此
 * API，故走 expect/actual 接缝）。
 */
internal actual fun ImageRequest.Builder.forceSoftwareBitmap(): ImageRequest.Builder =
    bitmapConfig(Bitmap.Config.ARGB_8888)
