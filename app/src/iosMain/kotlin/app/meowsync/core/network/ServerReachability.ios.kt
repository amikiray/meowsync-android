package app.meowsync.core.network

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * iOS actual（编译期占位壳）：iOS 可达性看门狗未建——`reachable` 恒持
 * 乐观初值 true（与 Android 看门狗初值同口径，防冷启动闪横幅），不探测。
 * 随 iOS 网络可达性接入换真实现（Android 等价实现见
 * `app.meowsync.core.network.ServerReachability`——contact 证活 +
 * 看门狗自适应间隔 + 连通性边沿戳醒）。
 */
actual class ServerReachability {
    actual val reachable: StateFlow<Boolean> = MutableStateFlow(true)
}
