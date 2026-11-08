package io.github.aimkiray.meowsync.ui.pixel

import coil3.request.ImageRequest

/**
 * iOS actual：Skia 位图恒 raster 可读回、无 HARDWARE config 语义——
 * `bitmapConfig`/`allowHardware` 不需（Android 那段是软件 canvas 崩溃修复，
 * 且二者本就 android-only）。但内存键解耦同 Android 必需：两端 ImageLoader
 * 均默认 Precision.EXACT，`IsCacheValueValidForSize` 要求 cached 尺寸 ==
 * 请求尺寸——64px 采样请求与展示链 ~750px entry 共享内存键会互判 invalid
 * → remove → 交替 ping-pong 剔除，每轮多一次全图解码。`memoryCacheKeyExtra`
 * 让采样链读写自己的 64px entry，不挤展示链。
 */
internal actual fun ImageRequest.Builder.forceSoftwareBitmap(): ImageRequest.Builder =
    memoryCacheKeyExtra("decor_sample", "64")
