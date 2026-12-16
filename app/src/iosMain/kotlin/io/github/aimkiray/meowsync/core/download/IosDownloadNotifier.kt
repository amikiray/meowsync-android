@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package io.github.aimkiray.meowsync.core.download

import io.github.aimkiray.meowsync.core.data.DownloadEntity
import io.github.aimkiray.meowsync.core.util.iosNsLog
import io.github.aimkiray.meowsync.ui.nav.PendingNavigation
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import platform.Foundation.NSError
import platform.UserNotifications.UNAuthorizationOptionAlert
import platform.UserNotifications.UNAuthorizationStatusAuthorized
import platform.UserNotifications.UNAuthorizationStatusEphemeral
import platform.UserNotifications.UNAuthorizationStatusProvisional
import platform.UserNotifications.UNMutableNotificationContent
import platform.UserNotifications.UNNotification
import platform.UserNotifications.UNNotificationPresentationOptionBanner
import platform.UserNotifications.UNNotificationPresentationOptionList
import platform.UserNotifications.UNNotificationPresentationOptions
import platform.UserNotifications.UNNotificationRequest
import platform.UserNotifications.UNNotificationResponse
import platform.UserNotifications.UNUserNotificationCenter
import platform.UserNotifications.UNUserNotificationCenterDelegateProtocol
import platform.darwin.NSObject

/**
 * iOS 下载完成本地通知（spec §PlatformNotifier 行：NotificationManager →
 * `UNUserNotificationCenter`）——对拍 android `DownloadExecutorService` +
 * `DownloadNotifier` 的观察点与文案口径，形态按 iOS 收敛为「批次完成沿」
 * 单条通知（android 侧 FGS 进度通知在 iOS 无对应物——spec 既定「不做系统级
 * 下载进度通知」，本件只发完成收口一条）：
 *
 * - 行流观察：`TrackDownloadManager.downloads` 共享 StateFlow（F4——与
 *   各 VM/Index 同源的单份上游，本件不再独拉 `dao.observeAll()`），
 *   批内帧不打扰——只在「活跃→0」的批次收尾沿发一条。
 * - 批次口径：`batchStartMs` = 本批首个活跃（RUNNING/QUEUED）帧时刻——对齐
 *   android `batchStartMs`（decideBatchEdge 双端同名闩）：done 只计
 *   此戳之后 `downloadedAt` 的 COMPLETED 行，历史完成不进分母；批间重臂
 *   （活跃再升→再归零）各发一条，跨批不累计虚报。
 * - 冷启首帧豁免：进程拉起后首帧即「活跃=0、历史 done>0」属存量展示，
 *   `sawActive` 闩未置不触发——含「杀进程前批已完成」的重开场景。
 * - 通知体：title「下载完成」+ body「已完成 N 首」（N=本批完成数；
 *   文案对齐 android 聚合通知「已完成 $done」口径）；`userInfo`
 *   `navigate_to=downloads` 对拍 android `EXTRA_NAVIGATE_TO` extra 语义。
 * - tap 收口：`UNUserNotificationCenterDelegateProtocol` 响应读
 *   `navigate_to` → `PendingNavigation.dispatchTarget`——无 collector 时落
 *   held 槽，AppScaffold 订阅激活过会话门槛 drain 叠栈，与 android
 *   NavTrampoline→MainActivity 热路径同语义；`willPresentNotification` 回
 *   `Banner | List`——仅 Banner 前台横幅一闪即逝、不落通知中心（tap
 *   形同虚设），`.list` 保前台送达也沉底 NC（android FGS 通知在
 *   app 前台同样可见）。
 * - 权限：`UNAuthorizationOptionAlert` 于「首个活跃批到达」时申请
 *   （spec「appropriate time」口径——非冷启硬弹）；拒绝则静默降级
 *   （行流观察照跑，仅不发通知，app 无碍）。
 *
 * **类型约束**：本类必须是纯 Kotlin 类（非 NSObject 子类）——Koin
 * `indexPrimaryType` 对 bean KClass 取 hash，K/N 下「Kotlin 子类继承
 * ObjC 类」的 KClass.hashCode 直接抛 `IllegalStateException`（KClass
 * unsupported），整个 iosDownloadModule 装配即崩。UN delegate 故收为
 * 内部件 [CenterDelegate]（同 `IosUrlSessionDownloadTransport.SessionDelegate`
 * 先例——ObjC protocol 实现收 inner class，宿主保持纯 Kotlin）。
 *
 * 装配：`iosDownloadModule` single + `startIosKoin` 预热 `start()`——
 * delegate 挂接落在 didFinishLaunching 窗口（Swift 壳 AppDelegate 经
 * `warmUpIosRuntime` 拉起 startIosKoin），冷启通知 tap 的
 * `didReceiveNotificationResponse` 不丢（UN 要求在启动窗口内挂 delegate）。
 */
@OptIn(ExperimentalAtomicApi::class)
class IosDownloadNotifier(
    /** F4：装配侧传 `TrackDownloadManager.downloads`（共享上游，单份订阅） */
    private val rows: Flow<List<DownloadEntity>>,
    private val scope: CoroutineScope,
    private val clock: () -> Long,
) {

    private val center = UNUserNotificationCenter.currentNotificationCenter()

    /** UN delegate 内部件——NSObject 子类不直接进 Koin 图（见类头记档） */
    private val notificationDelegate = CenterDelegate()

    private var collectJob: Job? = null

    /** 本批起点（首活跃帧时刻）——android `batchStartMs` 同名闩 */
    private var batchStartMs = 0L

    /** 已见活跃批闩——批次收尾沿判定 + 冷启首帧豁免 */
    private var sawActive = false

    /** 权限申请只发一次；投递时动态查询系统当前授权态，兼容延迟授权与系统设置补开 */
    private var authRequested = false

    /** 挂 delegate + 起行流观察（幂等）。由 `startIosKoin` 预热段调用。 */
    fun start() {
        if (collectJob != null) return
        center.delegate = notificationDelegate
        // n2：行流观察异常退避重订阅（比照 TrackDownloadManager
        // watchContinuously——单次 Flow 异常不终身失聪）
        collectJob = scope.launch {
            while (currentCoroutineContext().isActive) {
                try {
                    rows.collect { rows -> onRows(rows) }
                    break                       // Flow 正常完成即退出
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    iosNsLog(
                        "DLNotifier: 行流观察异常，${WATCH_RETRY_MS}ms 后重订阅",
                    )
                    delay(WATCH_RETRY_MS)
                }
            }
        }
    }

    private fun onRows(rows: List<DownloadEntity>) {
        // n7：批次沿判定抽纯函数（decideBatchEdge——iosTest 钉三态）
        val d = decideBatchEdge(rows, sawActive, batchStartMs, clock())
        sawActive = d.sawActive
        batchStartMs = d.batchStartMs
        if (d.armAuth) requestAuthOnce()
        if (d.notifyDone > 0) postCompleted(d.notifyDone)
    }

    /** 「首次有下载批」时机申请 Alert 权限——拒绝静默降级，不反复弹 */
    private fun requestAuthOnce() {
        if (authRequested) return
        authRequested = true
        center.requestAuthorizationWithOptions(UNAuthorizationOptionAlert) { granted, error ->
            if (error != null) {
                iosNsLog("DLNotifier: 通知权限申请失败 code=${error.code}")
            } else {
                iosNsLog("DLNotifier: 通知权限 granted=$granted")
            }
        }
    }

    private fun postCompleted(done: Int) {
        center.getNotificationSettingsWithCompletionHandler { settings ->
            val status = settings?.authorizationStatus
            val allowed = status == UNAuthorizationStatusAuthorized ||
                status == UNAuthorizationStatusProvisional ||
                status == UNAuthorizationStatusEphemeral
            if (!allowed) {
                iosNsLog("DLNotifier: 通知未授权——批次完成沿静默丢弃 done=$done")
                return@getNotificationSettingsWithCompletionHandler
            }
            val content = UNMutableNotificationContent().apply {
                setTitle("下载完成")
                setBody("已完成 $done 首")
                setUserInfo(mapOf<Any?, Any>(EXTRA_NAVIGATE_TO to PendingNavigation.ROUTE_DOWNLOADS))
            }
            center.addNotificationRequest(
                UNNotificationRequest.requestWithIdentifier(
                    identifier = NOTIFICATION_IDENTIFIER,
                    content = content,
                    trigger = null,     // 立即投递
                ),
            ) { error: NSError? ->
                if (error != null) {
                    iosNsLog("DLNotifier: 通知投递失败 code=${error.code}")
                } else {
                    iosNsLog("DLNotifier: 下载完成通知已发 done=$done")
                }
            }
        }
    }

    /**
     * `UNUserNotificationCenterDelegate` 实现件（ObjC protocol 成员=Kotlin
     * 接口方法，非 selector 派发）。响应携带的 userInfo 导航键读回→
     * `PendingNavigation.dispatchTarget`（对拍 android NavTrampoline 语义）。
     */
    private inner class CenterDelegate :
        NSObject(),
        UNUserNotificationCenterDelegateProtocol {

        /** 通知 tap：读 `navigate_to` → PendingNavigation 热路径 */
        override fun userNotificationCenter(
            center: UNUserNotificationCenter,
            didReceiveNotificationResponse: UNNotificationResponse,
            withCompletionHandler: () -> Unit,
        ) {
            val target = didReceiveNotificationResponse.notification.request.content
                .userInfo[EXTRA_NAVIGATE_TO] as? String
            PendingNavigation.dispatchTarget(target)
            withCompletionHandler()
        }

        /**
         * 前台到达仍出横幅+落通知中心（对齐 android 通知在 app 前台可见的
         * 口径）——S1：仅 Banner 不落 NC，横幅消逝后 tap 无从谈起；
         * `.list` 保前台送达的通知沉底通知中心（iOS 14+ 语义）。
         */
        override fun userNotificationCenter(
            center: UNUserNotificationCenter,
            willPresentNotification: UNNotification,
            withCompletionHandler: (UNNotificationPresentationOptions) -> Unit,
        ) {
            withCompletionHandler(
                UNNotificationPresentationOptionBanner or
                    UNNotificationPresentationOptionList,
            )
        }
    }
}

/** 通知请求 id 固定——重复投递同 id 覆盖（android NOTIFICATION_ID 同义） */
private const val NOTIFICATION_IDENTIFIER = "io.github.aimkiray.meowsync.download.completed"

/** userInfo 导航键——对拍 android `DownloadNotifier.EXTRA_NAVIGATE_TO` */
private const val EXTRA_NAVIGATE_TO = "navigate_to"

/** n2：行流观察异常重订阅退避（比照 TrackDownloadManager.WATCH_RETRY_MS） */
private const val WATCH_RETRY_MS = 1_000L

// `BatchEdgeDecision`/`decideBatchEdge`（n7 批次沿判定纯函数）已平移
// commonMain `BatchEdge.kt`——android `DownloadExecutorService` 批次收口
// 通知复用同一判定矩阵；本类 onRows 调用面不变（同包无需 import）。
