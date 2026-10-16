package io.github.aimkiray.meowsync.core.data

import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.NetworkInfo
import app.cash.turbine.test
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetworkInfo
import org.robolectric.util.ReflectionHelpers

/**
 * N1 在线语义钉测：`hasInternetLink` 判据 = `NET_CAPABILITY_INTERNET`
 * （链路能力），**不吃** `NET_CAPABILITY_VALIDATED`（公网探测）。
 * VALIDATED=false + INTERNET=true 的场景（国内 ROM gstatic 探测失败 /
 * LAN / captive portal）必须判在线——服务器常在局域网，VALIDATED 是
 * 公网语义，不该误杀播放/同步/下载。
 */
// 钉 sdk=26：mNetworkCapabilities 位掩码字段自 API 21 起未变，SDK 越高
// hasCapability 实现层附加校验越多——26 与本仓其它 Robolectric 钉测
// （SettingsRepositoryTest 等）同口径，避开高版本实现的额外约束。
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26])
class ConnectivityObserverOnlineTest {

    /**
     * `addCapability`/`Builder` 在 AOSP 里是 @TestApi/@hide，不进 android.jar
     * stub——编译期构造不了，只能反射直写 `mNetworkCapabilities` 位掩码
     * （`hasCapability` 的真实实现就是读这个字段）。
     */
    private fun capsOf(vararg capabilities: Int): NetworkCapabilities {
        val caps = ReflectionHelpers.callConstructor(NetworkCapabilities::class.java)
        val mask = capabilities.fold(0L) { acc, c -> acc or (1L shl c) }
        ReflectionHelpers.setField(caps, "mNetworkCapabilities", mask)
        return caps
    }

    @Test
    fun `INTERNET 置位 + VALIDATED 缺位 → 在线（portal-LAN 不误杀）`() {
        val caps = capsOf(
            NetworkCapabilities.NET_CAPABILITY_INTERNET,
            NetworkCapabilities.NET_CAPABILITY_NOT_METERED,
            // 无 NET_CAPABILITY_VALIDATED——公网探测失败但链路已连
        )
        assertTrue(caps.hasInternetLink())
    }

    @Test
    fun `INTERNET + VALIDATED 双置位 → 在线（常规 WiFi 不变）`() {
        val caps = capsOf(
            NetworkCapabilities.NET_CAPABILITY_INTERNET,
            NetworkCapabilities.NET_CAPABILITY_VALIDATED,
        )
        assertTrue(caps.hasInternetLink())
    }

    @Test
    fun `无能力位 → 离线`() {
        assertFalse(capsOf().hasInternetLink())
    }

    @Test
    fun `null capabilities → 离线（无默认网络）`() {
        assertFalse((null as NetworkCapabilities?).hasInternetLink())
    }

    // ── 回调序列钉测（registerDefaultNetworkCallback 手驱 shadow 回调）──
    //
    // ShadowConnectivityManager 口径：setActiveNetworkInfo(type) 使
    // cm.activeNetwork = ShadowNetwork.newInstance(type)（Network.equals
    // 按 netId 比）；setNetworkCapabilities(net,caps) 按 Network 记账；
    // registerDefaultNetworkCallback 注册的回调落在 shadow.networkCallbacks，
    // 测试手动按序驱动。setDefaultNetworkActive(true) 会对已注册回调回放
    // onAvailable——故只在收流前调一次。

    private fun netInfo(type: Int): NetworkInfo = ShadowNetworkInfo.newInstance(
        NetworkInfo.DetailedState.CONNECTED, type, 0, true, true,
    )

    private fun internetCaps(): NetworkCapabilities =
        capsOf(NetworkCapabilities.NET_CAPABILITY_INTERNET)

    /**
     * 拉起观察器并把默认网络钉成 [activeType]（带 INTERNET 能力）——
     * 返回 (cm, observer, activeNet)。
     */
    private fun onlineHarness(
        activeType: Int,
    ): Triple<ConnectivityManager, ConnectivityManagerObserver, android.net.Network> {
        val app = RuntimeEnvironment.getApplication()
        val cm = app.getSystemService(ConnectivityManager::class.java)!!
        val shadow = shadowOf(cm)
        shadow.setDefaultNetworkActive(true)
        shadow.setActiveNetworkInfo(netInfo(activeType))
        val activeNet = cm.activeNetwork!!
        shadow.setNetworkCapabilities(activeNet, internetCaps())
        return Triple(cm, ConnectivityManagerObserver(app), activeNet)
    }

    /**
     * make-before-break 序：默认网络切换时 onAvailable(new)→onCaps(new)→
     * onLost(old)——旧网 onLost 时 activeNetwork 已是新网，不得钉 false
     * （修复前无条件 trySend(false) 会把流卡死在离线）。
     */
    @Test
    fun `make-before-break - onLost(旧网) 在新默认网络就绪后不掉线`() = runTest {
        val (cm, observer, oldNet) = onlineHarness(ConnectivityManager.TYPE_WIFI)
        val shadow = shadowOf(cm)

        observer.isOnline.test {
            assertTrue(awaitItem())                       // 首帧在线
            // 实现保证「先注册后发首帧」——首帧到手时回调必已挂上
            val cb = shadow.networkCallbacks.single()
            // 新默认网络（蜂窝）建立：activeNetwork 先指向新网
            shadow.setActiveNetworkInfo(netInfo(ConnectivityManager.TYPE_MOBILE))
            val newNet = cm.activeNetwork!!
            shadow.setNetworkCapabilities(newNet, internetCaps())
            cb.onAvailable(newNet)
            cb.onCapabilitiesChanged(newNet, internetCaps())
            cb.onLost(oldNet)
            // 全程 true——distinct 滤平无任何新事件（修复前此处会收到 false）
            expectNoEvents()
            assertTrue(observer.isOnlineNow())
            cancelAndIgnoreRemainingEvents()
        }
    }

    /**
     * 真下线沿：onLost 丢的仍是当前默认网络（MIUI 等 ROM 拆 agent 窗口内
     * activeNetwork 还指着将死网络）→ 判离线。
     */
    @Test
    fun `onLost 丢的是当前默认网络（将死窗口）→ 离线`() = runTest {
        val (cm, observer, oldNet) = onlineHarness(ConnectivityManager.TYPE_WIFI)
        val shadow = shadowOf(cm)

        observer.isOnline.test {
            assertTrue(awaitItem())
            val cb = shadow.networkCallbacks.single()
            cb.onLost(oldNet)     // activeNetwork 仍 == oldNet → 将死窗口判离线
            assertFalse(awaitItem())
            cancelAndIgnoreRemainingEvents()
        }
    }

    /** onLost 时已无默认网络（activeNetwork==null）→ 判离线 */
    @Test
    fun `onLost 时无默认网络 → 离线`() = runTest {
        val (cm, observer, oldNet) = onlineHarness(ConnectivityManager.TYPE_WIFI)
        val shadow = shadowOf(cm)

        observer.isOnline.test {
            assertTrue(awaitItem())
            val cb = shadow.networkCallbacks.single()
            shadow.setActiveNetworkInfo(null)       // 默认网络彻底消失
            cb.onLost(oldNet)
            assertFalse(awaitItem())
            cancelAndIgnoreRemainingEvents()
        }
    }

    /**
     * onLost 非默认网络但新默认网络无 INTERNET → 按新默认网络重读得离线
     * （钉 else 分支的重读出口——事件不是无条件 false 而是重读结果）。
     */
    @Test
    fun `onLost 旧网且新默认网络无 INTERNET → 重读离线`() = runTest {
        val (cm, observer, oldNet) = onlineHarness(ConnectivityManager.TYPE_WIFI)
        val shadow = shadowOf(cm)

        observer.isOnline.test {
            assertTrue(awaitItem())
            val cb = shadow.networkCallbacks.single()
            // 新默认网络已切换但 INTERNET 位未就绪（如正在拨号的蜂窝）
            shadow.setActiveNetworkInfo(netInfo(ConnectivityManager.TYPE_MOBILE))
            val newNet = cm.activeNetwork!!
            shadow.setNetworkCapabilities(newNet, capsOf())
            // 只驱 onLost：else 分支重读 computeOnline() → false
            cb.onLost(oldNet)
            assertFalse(awaitItem())
            cancelAndIgnoreRemainingEvents()
        }
    }

    /** onUnavailable → 离线（原行为保留钉） */
    @Test
    fun `onUnavailable → 离线`() = runTest {
        val (cm, observer, _) = onlineHarness(ConnectivityManager.TYPE_WIFI)
        val shadow = shadowOf(cm)

        observer.isOnline.test {
            assertTrue(awaitItem())
            val cb = shadow.networkCallbacks.single()
            cb.onUnavailable()
            assertFalse(awaitItem())
            cancelAndIgnoreRemainingEvents()
        }
    }
}
