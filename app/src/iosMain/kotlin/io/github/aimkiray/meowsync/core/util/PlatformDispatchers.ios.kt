package io.github.aimkiray.meowsync.core.util

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers

/**
 * iOS actual：`Dispatchers.Default`——kotlinx-coroutines 在非 JVM 平台上
 * 本就把 IO 请求映射到 Default（无专用 IO dispatcher），同型回落。
 */
internal actual val platformIoDispatcher: CoroutineDispatcher = Dispatchers.Default
