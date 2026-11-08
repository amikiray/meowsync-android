package io.github.aimkiray.meowsync.ui.pixel

import android.graphics.Bitmap
import coil3.request.ImageRequest
import coil3.request.allowHardware
import coil3.request.bitmapConfig

/**
 * Android actual：采样请求钉 `bitmapConfig(ARGB_8888)` 软件位图——coil3
 * Android 默认给可硬件加速的位图解 HARDWARE config，`renderPainterAvg`
 * 把该 BitmapPainter 重绘进软件 ImageBitmap canvas 即抛
 * `Software rendering doesn't support hardware bitmaps`（release 实机
 * 崩溃锚）。`bitmapConfig`/`allowHardware` 为 coil3 android-only 扩展
 *（commonMain 无此 API，故走 expect/actual 接缝）。
 *
 * 另两道护栏针对 coil 内存缓存共享：bitmapConfig/size 均**不入**内存键，
 * 热缓存下采样链会命中展示链 entry——`allowHardware(false)` 使
 * `isCacheValueValid` 拒绝读回展示链的 HARDWARE 位图值（不拒则读到硬件
 * 位图、被 `rememberDecorImgAvg` 的 runCatching 吞成 null，功能稳态静默
 * 失效）；`memoryCacheKeyExtra("decor_sample", "64")` 把内存键与展示链
 * 解耦，采样链读写自己的 64px 软图 entry，不挤展示链。
 */
internal actual fun ImageRequest.Builder.forceSoftwareBitmap(): ImageRequest.Builder =
    bitmapConfig(Bitmap.Config.ARGB_8888)
        .allowHardware(false)                          // isCacheValueValid 拒 hardware 值——关键
        .memoryCacheKeyExtra("decor_sample", "64")     // 键解耦：采样读自己的 64px 软图，不挤展示链 entry
