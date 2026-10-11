package app.meowsync.core.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged

/**
 * U2 在线态观察口（U3 `StreamUrlResolver` 无网判定 / U4 Wi-Fi only 调度 /
 * U2 `SyncRepository` 回网补拉消费）。
 */
interface ConnectivityObserver {
    /** 在线态流：默认网络具备 NET_CAPABILITY_VALIDATED 即 true；变化才发 */
    val isOnline: Flow<Boolean>

    /** 当前快照（非挂起读口） */
    fun isOnlineNow(): Boolean

    /** 当前默认网络是否非计量（Wi-Fi/以太网）——§11.2 wifi_only 调度用 */
    fun isUnmeteredNow(): Boolean
}

/** ConnectivityManager NetworkCallback 包装 */
@Singleton
class ConnectivityManagerObserver @Inject constructor(
    @ApplicationContext context: Context,
) : ConnectivityObserver {
    private val cm = context.getSystemService(ConnectivityManager::class.java)

    private fun capabilities(): NetworkCapabilities? =
        cm?.activeNetwork?.let(cm::getNetworkCapabilities)

    private fun computeOnline(): Boolean =
        capabilities()?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true

    override fun isOnlineNow(): Boolean = computeOnline()

    override fun isUnmeteredNow(): Boolean =
        capabilities()?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) == true

    override val isOnline: Flow<Boolean> = callbackFlow {
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                trySend(computeOnline())
            }

            override fun onCapabilitiesChanged(
                network: Network,
                caps: NetworkCapabilities,
            ) {
                trySend(computeOnline())
            }

            override fun onLost(network: Network) {
                // 默认网络已丢=当前离线——直发 false。不能重读 activeNetwork：
                // MIUI 等 ROM 拆除 network agent 的窗口内它仍返回带 VALIDATED
                // 的将死网络 → trySend(true) 被 distinct 滤掉 → 下线沿丢帧。
                // 新默认网络就绪后 onAvailable/onCapabilitiesChanged 会补发 true。
                trySend(false)
            }

            override fun onUnavailable() {
                trySend(false)
            }
        }
        trySend(computeOnline())
        cm?.registerDefaultNetworkCallback(callback)
        awaitClose {
            if (cm != null) {
                runCatching { cm.unregisterNetworkCallback(callback) }
            }
        }
    }.distinctUntilChanged()
}
