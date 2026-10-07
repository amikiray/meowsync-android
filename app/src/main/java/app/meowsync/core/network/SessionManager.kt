package app.meowsync.core.network

import app.meowsync.core.model.AuthStatus
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow

/** §6.8 会话事件总线 + 会话状态机 */
@Singleton
class SessionManager @Inject constructor(private val cookieJar: SessionCookieJar) {

    sealed interface SessionEvent { data object SessionExpired : SessionEvent }

    private val _events = MutableSharedFlow<SessionEvent>(extraBufferCapacity = 8)
    val events: SharedFlow<SessionEvent> = _events

    enum class SessionState { UNKNOWN, OPEN, SETUP_REQUIRED, LOGGED_OUT, LOGGED_IN }

    private val _state = MutableStateFlow(SessionState.UNKNOWN)
    val state: StateFlow<SessionState> = _state

    private val _username = MutableStateFlow<String?>(null)
    val username: StateFlow<String?> = _username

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
