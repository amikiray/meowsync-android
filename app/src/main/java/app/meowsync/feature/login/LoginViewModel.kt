package app.meowsync.feature.login

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.meowsync.core.model.AuthStatus
import app.meowsync.core.model.CredentialsBody
import app.meowsync.core.network.ApiException
import app.meowsync.core.network.MeowSyncApi
import app.meowsync.core.network.SessionManager
import app.meowsync.core.network.apiCall
import app.meowsync.feature.onboarding.NavTarget
import dagger.hilt.android.lifecycle.HiltViewModel
import java.io.IOException
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json

/**
 * §4.2/§13.1 登录错误文案归一（纯函数，JVM 可测）：
 * - 401 → 用户名或密码错误（裸 401 不带 x-ms-auth，不触发登出——拦截器已保证）；
 * - 409 → setup 语义「管理员已存在」（authEnabled 部署首建后重入 setup）；
 * - 429 → 限流（auth-login 桶 20/10min/IP + 8/10min/账号）；
 * - 其余 ApiException 透传服务端 message；IO 类归一「网络错误」。
 */
internal fun loginErrorMessage(e: Throwable, isSetup: Boolean): String = when (e) {
    is ApiException -> when (e.code) {
        401 -> if (isSetup) "创建账号失败：${e.message}" else "用户名或密码错误"
        409 -> "管理员已存在，请直接登录"
        429 -> "请求太频繁，请稍后再试"
        else -> e.message.takeUnless { it.isNullOrBlank() } ?: "服务器错误（${e.code}）"
    }
    is IOException -> "网络错误：无法连接服务器"
    else -> e.message?.takeIf { it.isNotBlank() } ?: "未知错误"
}

/**
 * §13.1 login 屏 ViewModel——`?setup=true` 双模：
 * setup 调 `/auth/setup`（建号即登录），login 调 `/auth/login`。
 *
 * 防护性路由：init 拉 `/auth/status`——`authEnabled=false`（开放部署）或
 * 已 authenticated 的部署不该停在本页 → 直达 home（§验收）。
 */
@HiltViewModel
class LoginViewModel @Inject constructor(
    private val api: MeowSyncApi,
    private val sessionManager: SessionManager,
    private val json: Json,
    savedStateHandle: SavedStateHandle,
) : ViewModel() {

    /**
     * `login?setup={setup}` 参数：U5 NavHost 可声明为 Bool 或 String navArg，
     * 两种承载都兼容读取；缺省 false（login 模式）。
     */
    val isSetup: Boolean = when (val v = savedStateHandle.get<Any?>("setup")) {
        is Boolean -> v
        is String -> v.equals("true", ignoreCase = true)
        else -> false
    }

    data class UiState(
        val username: String = "",
        val password: String = "",
        val confirm: String = "",
        val submitting: Boolean = false,
        val error: String? = null,
    )

    private val _uiState = MutableStateFlow(UiState())
    val uiState: StateFlow<UiState> = _uiState.asStateFlow()

    private val _navEvents = MutableSharedFlow<NavTarget>(extraBufferCapacity = 4)
    val navEvents: SharedFlow<NavTarget> = _navEvents

    init {
        // 防护性直达：开放部署/已登录不应停留本页（§13.1 决策同口径）
        viewModelScope.launch {
            val status = runCatching { apiCall(json) { api.authStatus() } }.getOrNull()?.data
                ?: return@launch          // 拉不到状态就留在表单（错误由提交路径兜底）
            sessionManager.applyStatus(status)
            if (!status.authEnabled || status.authenticated) {
                _navEvents.emit(NavTarget("home", clearBackStack = true))
            }
        }
    }

    fun onUsernameChange(value: String) {
        _uiState.update { it.copy(username = value, error = null) }
    }

    fun onPasswordChange(value: String) {
        _uiState.update { it.copy(password = value, error = null) }
    }

    fun onConfirmChange(value: String) {
        _uiState.update { it.copy(confirm = value, error = null) }
    }

    fun submit() {
        val state = _uiState.value
        if (state.submitting) return
        val username = state.username.trim()
        if (username.isEmpty() || state.password.isEmpty()) {
            _uiState.update { it.copy(error = "请输入用户名和密码") }
            return
        }
        if (isSetup && state.password != state.confirm) {
            _uiState.update { it.copy(error = "两次输入的密码不一致") }
            return
        }
        _uiState.update { it.copy(submitting = true, error = null) }
        viewModelScope.launch {
            try {
                val body = CredentialsBody(username = username, password = state.password)
                val resp = apiCall(json) {
                    if (isSetup) api.authSetup(body) else api.authLogin(body)
                }
                if (resp.code != 200) {
                    throw ApiException(resp.code, "unexpected code ${resp.code}", httpStatus = 200)
                }
                // 以 /auth/status 为会话事实源刷新状态（含 username）；失败按登录回包兜底
                val status = runCatching { apiCall(json) { api.authStatus() } }
                    .getOrNull()?.data
                sessionManager.applyStatus(
                    status ?: AuthStatus(
                        authEnabled = true,
                        setupRequired = false,
                        authenticated = true,
                        username = resp.data?.username,
                    ),
                )
                _uiState.update { it.copy(submitting = false) }
                _navEvents.emit(NavTarget("home", clearBackStack = true))
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(submitting = false, error = loginErrorMessage(e, isSetup))
                }
            }
        }
    }
}
