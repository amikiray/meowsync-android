package io.github.aimkiray.meowsync.core.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onStart

/**
 * 在线判据（internal 供单测直测）：默认网络存在且已连接——
 * `NET_CAPABILITY_INTERNET`（链路能力）即在线。
 */
internal fun NetworkCapabilities?.hasInternetLink(): Boolean =
    this?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true

/** ConnectivityManager NetworkCallback 包装（多订阅方共享单一引用计数回调，与 iOS NWPathMonitor 同口径） */
class ConnectivityManagerObserver(
    context: Context,
) : ConnectivityObserver {
    private val cm = context.getSystemService(ConnectivityManager::class.java)
    private val lock = Any()
    private val onlineState = MutableStateFlow(computeOnline())
    private var activeCollectors = 0
    private var sharedCallback: ConnectivityManager.NetworkCallback? = null

    private fun capabilities(): NetworkCapabilities? =
        cm?.activeNetwork?.let(cm::getNetworkCapabilities)

    private fun computeOnline(): Boolean = capabilities().hasInternetLink()

    override fun isOnlineNow(): Boolean = computeOnline()

    override fun isUnmeteredNow(): Boolean =
        capabilities()?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) == true

    private fun acquireCallback() {
        synchronized(lock) {
            if (activeCollectors++ > 0 && sharedCallback != null) return
            // 先写初值再注册回调，且所有回调内加锁校验 sharedCallback === this，
            // 防止旧回调延迟投递覆写新状态或初始快照覆写首帧 onLost。
            onlineState.value = computeOnline()
            val manager = cm ?: return
            val cb = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    synchronized(lock) {
                        if (sharedCallback !== this) return
                        onlineState.value = computeOnline()
                    }
                }

                override fun onCapabilitiesChanged(
                    network: Network,
                    caps: NetworkCapabilities,
                ) {
                    synchronized(lock) {
                        if (sharedCallback !== this) return
                        onlineState.value = caps.hasInternetLink()
                    }
                }

                override fun onLost(network: Network) {
                    synchronized(lock) {
                        if (sharedCallback !== this) return
                        // registerDefaultNetworkCallback 的默认网络切换是 make-before-break 序：
                        // 仅当 lost 的仍是当前默认网络（或已无默认网络）才判离线；否则按新默认网络重读。
                        val active = manager.activeNetwork
                        onlineState.value =
                            if (active == null || active == network) false else computeOnline()
                    }
                }

                override fun onUnavailable() {
                    synchronized(lock) {
                        if (sharedCallback !== this) return
                        onlineState.value = false
                    }
                }
            }
            sharedCallback = cb
            if (runCatching { manager.registerDefaultNetworkCallback(cb) }.isFailure) {
                sharedCallback = null
            }
        }
    }

    private fun releaseCallback() {
        synchronized(lock) {
            if (activeCollectors <= 0) return
            if (--activeCollectors == 0) {
                val cb = sharedCallback
                sharedCallback = null
                if (cb != null && cm != null) {
                    runCatching { cm.unregisterNetworkCallback(cb) }
                }
            }
        }
    }

    override val isOnline: Flow<Boolean> = onlineState
        .onStart { acquireCallback() }
        .onCompletion { releaseCallback() }
        .distinctUntilChanged()
}
