package io.github.aimkiray.meowsync.core.network

import io.github.aimkiray.meowsync.core.model.AuthStatus
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow

/** §6.8 会话事件总线 + 会话状态机 */
@OptIn(ExperimentalAtomicApi::class)
class SessionManager(private val cookieJar: SessionCookieJar) {

    sealed interface SessionEvent { data object SessionExpired : SessionEvent }

    private val _events = MutableSharedFlow<SessionEvent>(extraBufferCapacity = 8)
    val events: SharedFlow<SessionEvent> = _events

    enum class SessionState { UNKNOWN, OPEN, SETUP_REQUIRED, LOGGED_OUT, LOGGED_IN }

    private val _state = MutableStateFlow(SessionState.UNKNOWN)
    val state: StateFlow<SessionState> = _state

    private val _username = MutableStateFlow<String?>(null)
    val username: StateFlow<String?> = _username

    /**
     * 主动登出沿标记（F4）：`logout` 不发 SessionExpired 事件，但其派生的
     * LOGGED_OUT 沿在 state 收集侧与「被踢过期」不可区分——settings→logout
     * 快路径下 snackbar「登录已过期」误弹。`logout` 入口置位，UI 层沿判定
     * 处 [consumeVoluntaryLogoutEdge] 消费后跳过过期文案（导航照常）。
     */
    // kotlin.concurrent.atomics：java.util.concurrent.AtomicBoolean 的公共
    // 对等型（CAS 语义同源，JVM 即其实现）
    private val voluntaryLogoutEdge = AtomicBoolean(false)

    /**
     * 消费语义——exchange(false)（=java getAndSet）至多吞一次 LOGGED_OUT 沿；
     * logout 与真过期沿交错的竞态误吞可接受（提示缺失而非错误提示）。
     */
    fun consumeVoluntaryLogoutEdge(): Boolean = voluntaryLogoutEdge.exchange(false)

    /**
     * 按 /auth/status 三态判定写 _state/username（§4.2 部署形态三态）。
     * `setupRequired` 必须先判——服务端 `setupRequired = !authEnabled` 严格互反，
     * 新部署回 `{authEnabled:false, setupRequired:true}`，先判 `!authEnabled` 会错判 OPEN。
     */
    fun applyStatus(s: AuthStatus) {
        when {
            s.setupRequired -> {
                _state.value = SessionState.SETUP_REQUIRED
                _username.value = null
            }
            !s.authEnabled -> {
                _state.value = SessionState.OPEN
                _username.value = null
            }
            s.authenticated -> {
                _state.value = SessionState.LOGGED_IN
                _username.value = s.username
            }
            else -> {
                _state.value = SessionState.LOGGED_OUT
                _username.value = null
            }
        }
    }

    /**
     * 换服迁移（`ServerSwitchJanitor.migrate`，S3-3）：会话态回 UNKNOWN——
     * 旧部署的 LOGGED_IN/OPEN 属上一台服务器，归零消除残留窗口（否则换址
     * 后、新服探针返回前 UI/导航仍按旧态放行）。与 `applyStatus` 的分工：
     * 本口是「未知化」复位，applyStatus 是探明后落态——后者随时可再覆盖；
     * 不发 SessionExpired 事件（语义是换服清零而非会话过期踢出）。
     */
    fun resetToUnknown() {
        _state.value = SessionState.UNKNOWN
        _username.value = null
    }

    /** 拦截器/播放器线程同步入口（tryEmit 不挂起）；已是 LOGGED_OUT 时幂等，不重复发事件 */
    fun notifySessionExpired() {
        if (_state.value == SessionState.LOGGED_OUT) return
        cookieJar.clear()
        _state.value = SessionState.LOGGED_OUT
        _username.value = null
        _events.tryEmit(SessionEvent.SessionExpired)
    }

    suspend fun onSessionExpired() {
        if (_state.value == SessionState.LOGGED_OUT) return
        cookieJar.clear()
        _state.value = SessionState.LOGGED_OUT
        _username.value = null
        _events.emit(SessionEvent.SessionExpired)
    }

    suspend fun logout(api: MeowSyncApi) {
        voluntaryLogoutEdge.store(true)
        try {
            api.authLogout()
        } catch (e: CancellationException) {
            throw e    // 协程取消不可吞——runCatching 会连带 CancellationException
        } catch (_: Exception) {
            // 服务端不可达等照常本地登出
        }
        cookieJar.clear()
        _state.value = SessionState.LOGGED_OUT
        _username.value = null
    }
}
