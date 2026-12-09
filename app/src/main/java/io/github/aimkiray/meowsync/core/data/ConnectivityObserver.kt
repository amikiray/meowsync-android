package io.github.aimkiray.meowsync.core.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged

/**
 * 在线判据（internal 供单测直测）：默认网络存在且已连接——
 * `NET_CAPABILITY_INTERNET`（链路能力）即在线。
 *
 * **不吃 `NET_CAPABILITY_VALIDATED`**（系统公网探测语义）：本 app 的
 * 服务器常在 LAN/内网，而 VALIDATED 依赖 gstatic 等公网探测——国内 ROM
 * 探测被墙、captive portal 未过检、纯内网 WiFi 都会把它打 false，但此时
 * meowsync 服务器实际可达。旧口径在这些场景误杀播放 resolve
 * （NO_NETWORK_LOCAL_ONLY）、sync 首拉/回网补拉、下载 PAUSED(NETWORK)
 * 归因与水合。链路层 online 只表「有路可走」，「服务器是否答话」的裁定权
 * 在 `ServerReachability`（/ping 看门狗）——两层分工见该类 KDoc。
 */
internal fun NetworkCapabilities?.hasInternetLink(): Boolean =
    this?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true

/** ConnectivityManager NetworkCallback 包装 */
class ConnectivityManagerObserver(
    context: Context,
) : ConnectivityObserver {
    private val cm = context.getSystemService(ConnectivityManager::class.java)

    private fun capabilities(): NetworkCapabilities? =
        cm?.activeNetwork?.let(cm::getNetworkCapabilities)

    private fun computeOnline(): Boolean = capabilities().hasInternetLink()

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
                trySend(caps.hasInternetLink())
            }

            override fun onLost(network: Network) {
                // registerDefaultNetworkCallback 的默认网络切换是
                // make-before-break 序：onAvailable(new) → onCaps(new) →
                // onLost(old)——lost 的旧网络已非默认，无条件发 false 会把
                // 流钉死在离线（新 INTERNET 口径下没有 VALIDATED 翻转帧兜底，
                // 最后事件即为终态）。故仅当 lost 的仍是当前默认网络（或已无
                // 默认网络）才判离线；否则按新默认网络重读。
                // 仍不能无条件重读 computeOnline()：MIUI 等 ROM 拆除 network
                // agent 的窗口内 activeNetwork 仍指向带 INTERNET 能力的将死
                // 网络——network==activeNetwork 判离线正是该窗口的正解
                //（将死网络上的重读得 true，distinct 滤掉 → 下线沿丢帧）。
                val active = cm?.activeNetwork
                trySend(
                    if (active == null || active == network) false else computeOnline(),
                )
            }

            override fun onUnavailable() {
                trySend(false)
            }
        }
        val registered = cm != null && runCatching {
            cm.registerDefaultNetworkCallback(callback)
        }.isSuccess
        // 首帧在注册之后发——先注册不丢「创建→注册」窗口内的网络事件
        //（注册即回放当前默认网络的 onAvailable/onCaps，首帧再读实时态）
        trySend(computeOnline())
        awaitClose {
            if (registered) {
                runCatching { cm.unregisterNetworkCallback(callback) }
            }
        }
    }.distinctUntilChanged()
}
