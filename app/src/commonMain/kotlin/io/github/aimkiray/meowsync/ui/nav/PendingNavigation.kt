package io.github.aimkiray.meowsync.ui.nav

import io.github.aimkiray.meowsync.core.network.SessionManager
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/**
 * 通知热路径导航事件总线：`NavTrampolineActivity`/`MainActivity` 收到的
 * `navigate_to`（通知点击）触达不到 `AppScaffold` 内部的 navController——经此
 * 投递 route 对象，由 AppScaffold 收集执行 `navigate`（D-10 收口点）。
 *
 * `SharedFlow`（非 StateFlow）——一次性事件语义、无重放：无 collector
 * 时 emit 自然丢弃，故投递统一走 [dispatchTarget]（有存活订阅即 emit，
 * 无则挂起 held 槽，由 AppScaffold 订阅激活时经 onSubscription drain）；
 * 冷路径仍由 `decideStartDestination` 读 `pendingNavigateTo` 兜底起步
 * 路由，无双导航。
 *
 * 载荷直传 `Routes` 对象（`navigate(Any)` 类型安全路由重载），免字符串映射。
 *
 * commonMain 化（T6d）：`ROUTE_*` 目标串单源于此——发送侧（Android 通知 PI /
 * NavTrampoline → `DownloadNotifier`/`MeowSyncPlaybackService`；iOS 端
 * UNUserNotificationCenter 响应）与本侧 [routeFor] 共用同一组常量
 *（spec §5.3：路由常量须解耦至 commonMain 可见层）；`AtomicReference` 换
 * `kotlin.concurrent.atomics`（K/N 无 java.util.concurrent，语义同源）。
 */
@OptIn(ExperimentalAtomicApi::class)
object PendingNavigation {
    /** 下载聚合通知落地路由值——`navigate_to=downloads` */
    const val ROUTE_DOWNLOADS = "downloads"

    /** 播放会话通知体落地路由值——`navigate_to=player` */
    const val ROUTE_PLAYER = "player"

    private val _events = MutableSharedFlow<Any>(
        extraBufferCapacity = 4,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val events: SharedFlow<Any> = _events.asSharedFlow()

    /**
     * `navigate_to` 目标串 → 路由对象的唯一映射（[dispatchTarget] 投递链 /
     * `consumeNavigateExtra` seed 后的 `decideStartDestination`、icicle
     * 恢复分支共用）；未识别目标返回 null（调用侧按忽略处理）。
     */
    fun routeFor(target: String?): Any? = when (target) {
        ROUTE_DOWNLOADS -> Routes.Downloads
        ROUTE_PLAYER -> Routes.Player
        else -> null
    }

    /**
     * 投递 navigate_to 目标串（onNewIntent/NavTrampoline 的 PI 热路径收口）：
     * 映射路由后按订阅态分流——有存活 collector（AppScaffold 已订阅）即时
     * emit navigate；无 collector（delivered-to-top 重建帧中 AppScaffold
     * 尚未订阅——U-REG9 实测 replay=0 下 emit 即丢）挂起 held 槽，由
     * AppScaffold 订阅激活时 drain 叠栈。未识别目标不投递。
     */
    fun dispatchTarget(target: String?) {
        routeFor(target)?.let { route ->
            if (_events.subscriptionCount.value > 0) emit(route) else holdForRestore(route)
        }
    }

    /**
     * 投递一条导航事件；buffer 满时丢弃最旧一条（连击场景旧事件让位新事件）。
     * DROP_OLDEST 下 `tryEmit` 恒 true——`holdForRestore` 回退为防御性死代码；
     * 残余 TOCTOU（`dispatchTarget` 的 `subscriptionCount>0` 判定后订阅者
     * 销毁、事件投出即丢）由跳板二次投递兜底。
     */
    private fun emit(route: Any) {
        if (!_events.tryEmit(route)) holdForRestore(route)
    }

    /**
     * icicle 恢复路径的一次性挂起槽。icicle+navigate_to 同帧时改写
     * startDestination 无效——rememberNavController 恢复的 back stack
     * 遮蔽之（onGraphCreated 忽略 startDestination）；改为挂起 PI 目标，
     * 由 AppScaffold collector 订阅激活时以 onSubscription drain，叠一条
     * navigate 到恢复栈顶（用户可 back 回恢复屏——正确语义）。
     */
    private val held = AtomicReference<Any?>(null)

    /**
     * 挂起恢复后待叠栈的路由（MainActivity icicle 分支与
     * [dispatchTarget] 无订阅分支共用；AtomicReference 单槽，同帧/并发
     * 只留最后一笔——等价 DROP_OLDEST）
     */
    fun holdForRestore(route: Any) {
        held.store(route)
    }

    /** 取走挂起路由（exchange null，=java getAndSet）——一次性消费；无挂起返回 null */
    fun consumeHeld(): Any? = held.exchange(null)
}

/**
 * held-drain/emit 双路放行门槛（纯函数，JVM 可测）——与 MainActivity
 * icicle 恢复分支的 `sessionAuthed` 判定逐字同义：`OPEN`/`LOGGED_IN`
 * 放行；`SETUP_REQUIRED`/`LOGGED_OUT` 丢弃；`UNKNOWN`（进程被杀重建或
 * 首启探针暂失）优先依据实时 [currentRoute]（非 login/onboarding 即已过
 * 认证门），仅当 [currentRoute] 为 null（NavHost 尚未就位）时回退
 * [restoredDest] 代理，保守宁丢 PI 不把 PI 目标叠上未认证栈。
 */
internal fun shouldDeliverPending(
    state: SessionManager.SessionState,
    restoredDest: Any?,
    currentRoute: String? = null,
): Boolean = when (state) {
    SessionManager.SessionState.OPEN,
    SessionManager.SessionState.LOGGED_IN -> true
    SessionManager.SessionState.SETUP_REQUIRED,
    SessionManager.SessionState.LOGGED_OUT -> false
    SessionManager.SessionState.UNKNOWN ->
        if (currentRoute != null) {
            currentRoute !in setOf("login", "onboarding")
        } else {
            restoredDest !is Routes.Login && restoredDest !is Routes.Onboarding
        }
}
