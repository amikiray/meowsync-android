package app.meowsync.core.network

import app.meowsync.core.model.AuthStatus
import javax.inject.Inject
import javax.inject.Singleton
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
    val username = MutableStateFlow<String?>(null)

    /** 按 /auth/status 三态判定写 _state/username（§4.2 部署形态三态） */
    fun applyStatus(s: AuthStatus) {
        when {
            !s.authEnabled -> _state.value = SessionState.OPEN
            s.setupRequired -> _state.value = SessionState.SETUP_REQUIRED
            s.authenticated -> {
                _state.value = SessionState.LOGGED_IN
                username.value = s.username
            }
            else -> {
                _state.value = SessionState.LOGGED_OUT
                username.value = null
            }
        }
    }

    /** 拦截器/播放器线程同步入口（tryEmit 不挂起） */
    fun notifySessionExpired() {
        cookieJar.clear()
        _state.value = SessionState.LOGGED_OUT
        username.value = null
        _events.tryEmit(SessionEvent.SessionExpired)
    }

    suspend fun onSessionExpired() {
        cookieJar.clear()
        _state.value = SessionState.LOGGED_OUT
        username.value = null
        _events.emit(SessionEvent.SessionExpired)
    }

    suspend fun logout(api: MeowSyncApi) {
        runCatching { api.authLogout() }
        cookieJar.clear()
        _state.value = SessionState.LOGGED_OUT
        username.value = null
    }
}
