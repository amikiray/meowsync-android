package io.github.aimkiray.meowsync.core.util

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers

/** Android actual：`Dispatchers.IO` 逐字透传。 */
internal actual val platformIoDispatcher: CoroutineDispatcher = Dispatchers.IO

/**
 * Android actual：`Dispatchers.Main.immediate`——播放器域（ExoPlayer 应用
 * looper）的调用线程。`immediate` 保证已在主线程时零派发。
 *
 * 注意用 getter 而非缓存顶层 val：`Dispatchers.setMain`（单测）会替换 Main
 * 实例，缓存会在 resetMain 后留下失效引用（"Main dispatcher had failed to
 * initialize"）。生产路径 Main 恒定，取值开销仅为一次同步判断。
 */
internal actual val platformMainDispatcher: CoroutineDispatcher
    get() = Dispatchers.Main.immediate
