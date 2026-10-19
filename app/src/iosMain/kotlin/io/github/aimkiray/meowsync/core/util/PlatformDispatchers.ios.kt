package io.github.aimkiray.meowsync.core.util

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers

/**
 * iOS actual：`Dispatchers.Default`——kotlinx-coroutines 在非 JVM 平台上
 * 本就把 IO 请求映射到 Default（无专用 IO dispatcher），同型回落。
 */
internal actual val platformIoDispatcher: CoroutineDispatcher = Dispatchers.Default

/**
 * iOS actual：`Dispatchers.Main.immediate`——Darwin 主 dispatch 队列
 *（AVPlayer/UIKit 主线程约束）；`immediate` 使已在主队列的调用零派发。
 *
 * 用 getter 而非缓存顶层 val：与 android 一致——测试/宿主替换 Main 后
 * 不得残留失效引用。
 */
internal actual val platformMainDispatcher: CoroutineDispatcher
    get() = Dispatchers.Main.immediate
