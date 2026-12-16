package io.github.aimkiray.meowsync.core.network

import io.github.aimkiray.meowsync.core.download.PlatformLock
import io.github.aimkiray.meowsync.core.download.withLock
import io.github.aimkiray.meowsync.core.model.AuthStatus
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.AtomicLong
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.concurrent.atomics.incrementAndFetch
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withTimeoutOrNull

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

    /** Monotonic session generation preventing stale logout completions from clobbering a fresh login. */
    private val sessionGen = AtomicLong(0L)

    /** Serializes local state + cookieJar transitions so expiry/logout cannot wipe a concurrent fresh login. */
    private val stateLock = PlatformLock()

    /**
     * 主动登出沿标记（F4）：`logout` 不发 SessionExpired 事件，但其派生的
     * LOGGED_OUT 沿在 state 收集侧与「被踢过期」不可区分——settings→logout
     * 快路径下 snackbar「登录已过期」误弹。`logout` 入口置位，UI 层沿判定
     * 处 [consumeVoluntaryLogoutEdge] 消费后跳过过期文案（导航照常）。
     */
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
        stateLock.withLock {
            sessionGen.incrementAndFetch()
            when {
                s.setupRequired -> {
                    voluntaryLogoutEdge.store(false)
                    _state.value = SessionState.SETUP_REQUIRED
                    _username.value = null
                }
                !s.authEnabled -> {
                    voluntaryLogoutEdge.store(false)
                    _state.value = SessionState.OPEN
                    _username.value = null
                }
                s.authenticated -> {
                    voluntaryLogoutEdge.store(false)
                    _state.value = SessionState.LOGGED_IN
                    _username.value = s.username
                }
                else -> {
                    _state.value = SessionState.LOGGED_OUT
                    _username.value = null
                }
            }
        }
    }

    /**
     * 换服迁移（`ServerSwitchJanitor.migrate`，S3-3）：会话态回 UNKNOWN——
     * 旧部署的 LOGGED_IN/OPEN 属上一台服务器，归零消除残留窗口。
     */
    fun resetToUnknown() {
        stateLock.withLock {
            sessionGen.incrementAndFetch()
            voluntaryLogoutEdge.store(false)
            _state.value = SessionState.UNKNOWN
            _username.value = null
        }
    }

    /** 拦截器/播放器线程同步入口（tryEmit 不挂起）；已是 LOGGED_OUT 时幂等，不重复发事件 */
    fun notifySessionExpired() {
        val transitioned = stateLock.withLock {
            if (_state.value == SessionState.LOGGED_OUT) return@withLock false
            sessionGen.incrementAndFetch()
            runCatching { cookieJar.clear() }
            _username.value = null
            _state.value = SessionState.LOGGED_OUT
            true
        }
        if (transitioned) _events.tryEmit(SessionEvent.SessionExpired)
    }

    suspend fun onSessionExpired() {
        val transitioned = stateLock.withLock {
            if (_state.value == SessionState.LOGGED_OUT) return@withLock false
            sessionGen.incrementAndFetch()
            runCatching { cookieJar.clear() }
            _username.value = null
            _state.value = SessionState.LOGGED_OUT
            true
        }
        if (transitioned) _events.emit(SessionEvent.SessionExpired)
    }

    suspend fun logout(api: MeowSyncApi, timeoutMs: Long = Long.MAX_VALUE) {
        val genAtStart = stateLock.withLock {
            if (_state.value != SessionState.LOGGED_OUT) {
                voluntaryLogoutEdge.store(true)
            }
            sessionGen.load()
        }
        try {
            if (timeoutMs < Long.MAX_VALUE) {
                withTimeoutOrNull(timeoutMs) { api.authLogout() }
            } else {
                api.authLogout()
            }
        } catch (e: CancellationException) {
            stateLock.withLock {
                if (_state.value != SessionState.LOGGED_OUT) {
                    voluntaryLogoutEdge.store(false)
                }
            }
            throw e    // 协程取消不可吞——runCatching 会连带 CancellationException
        } catch (_: Exception) {
            // 服务端不可达等照常本地登出
        }
        // Atomically clear local state + cookies only if no newer login/applyStatus superseded this logout.
        stateLock.withLock {
            if (sessionGen.load() == genAtStart) {
                sessionGen.incrementAndFetch()
                runCatching { cookieJar.clear() }
                _username.value = null
                _state.value = SessionState.LOGGED_OUT
            }
        }
    }
}
