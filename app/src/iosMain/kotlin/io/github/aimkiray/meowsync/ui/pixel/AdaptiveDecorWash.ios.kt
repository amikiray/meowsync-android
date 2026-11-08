package io.github.aimkiray.meowsync.ui.pixel

import coil3.request.ImageRequest

/**
 * iOS actual：Skia 位图无 HARDWARE config 语义、绘入软件 ImageBitmap
 * canvas 合法——采样链无需平台位图约束，no-op 直通。
 */
internal actual fun ImageRequest.Builder.forceSoftwareBitmap(): ImageRequest.Builder = this
