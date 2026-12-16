package io.github.aimkiray.meowsync.feature.login

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.aimkiray.meowsync.core.data.SettingsRepository
import io.github.aimkiray.meowsync.core.model.AuthStatus
import io.github.aimkiray.meowsync.core.model.CredentialsBody
import io.github.aimkiray.meowsync.core.network.ApiException
import io.github.aimkiray.meowsync.core.network.MeowSyncApi
import io.github.aimkiray.meowsync.core.network.SessionManager
import io.github.aimkiray.meowsync.core.network.apiCall
import io.github.aimkiray.meowsync.core.util.runSuspendCatching
import io.github.aimkiray.meowsync.core.network.isSslError
import io.github.aimkiray.meowsync.feature.onboarding.NavTarget
import kotlinx.coroutines.CancellationException
import kotlinx.io.IOException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json

/**
 * §4.2/§13.1 登录错误文案归一（纯函数，JVM 可测）：
 * - 401 → 用户名或密码错误（裸 401 不带 x-ms-auth，不触发登出——拦截器已保证）；
 * - 409 → setup 语义「管理员已存在」（authEnabled 部署首建后重入 setup）；
 * - 429 → 限流（auth-login 桶 20/10min/IP + 8/10min/账号）；
 * - 其余 ApiException 透传服务端 message；SSL 类单独归因（自签名证书），
 *   其余 IO 类归一「网络错误」（ApiException 是 IOException 子类，判序不可换）。
 * T6c：`java.io.IOException`→`kotlinx.io.IOException`（JVM 上即前者的 typealias，
 * `is` 判据不变）；`SSLException`→`isSslError(e)` 平台谓词（android 同族判定）。
 */
internal fun loginErrorMessage(e: Throwable, isSetup: Boolean): String = when {
    e is ApiException -> when (e.code) {
        401 -> if (isSetup) "创建账号失败：${e.message}" else "用户名或密码错误"
        409 -> "管理员已存在，请直接登录"
        429 -> "请求太频繁，请稍后再试"
        else -> e.message.takeUnless { it.isNullOrBlank() } ?: "服务器错误（${e.code}）"
    }
    isSslError(e) ->
        "证书校验失败：服务器证书不受信任（自签名？），请改用 http:// 或部署受信证书"
    e is IOException -> "网络错误：无法连接服务器"
    else -> e.message?.takeIf { it.isNotBlank() } ?: "未知错误"
}

/**
 * §13.1 login 屏 ViewModel——`?setup=true` 双模：
 * setup 调 `/auth/setup`（建号即登录），login 调 `/auth/login`。
 *
 * 防护性路由：init 拉 `/auth/status`——`authEnabled=false`（开放部署）或
 * 已 authenticated 的部署不该停在本页 → 直达 home（§验收）。
 */
class LoginViewModel(
    private val api: MeowSyncApi,
    private val sessionManager: SessionManager,
    private val json: Json,
    private val settings: SettingsRepository,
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
        /** §14 当前服务器地址（底部「更换服务器」区展示；null=尚未加载——
         * 区分"未配置"空串，UI 未加载时不渲染地址文本防首帧闪烁） */
        val serverUrl: String? = null,
    )

    private val _uiState = MutableStateFlow(UiState())
    val uiState: StateFlow<UiState> = _uiState.asStateFlow()

    /** Channel+receiveAsFlow：无订阅者时事件缓冲不丢（SharedFlow replay=0 有空窗） */
    private val _navEvents = Channel<NavTarget>(Channel.BUFFERED)
    val navEvents: Flow<NavTarget> = _navEvents.receiveAsFlow()

    private var statusJob: kotlinx.coroutines.Job? = null
    private var submitJob: kotlinx.coroutines.Job? = null

    init {
        // 防护性直达（§13.1 决策同序）：服务端 `setupRequired = !authEnabled` 互反——
        // setupRequired 判在前；另补 login/setup 双模互转（进错模式时纠偏）。
        statusJob = viewModelScope.launch {
            val status = runSuspendCatching { apiCall(json) { api.authStatus() } }.getOrNull()?.data
                ?: return@launch          // 拉不到状态就留在表单（错误由提交路径兜底）
            sessionManager.applyStatus(status)
            val target = when {
                // 开放部署/已登录不该停在本页 → home
                !status.setupRequired && (!status.authEnabled || status.authenticated) ->
                    NavTarget("home", clearBackStack = true)
                // 部署待初始化但落在 login 模式 → setup 模式
                status.setupRequired && !isSetup ->
                    NavTarget("login?setup=true", clearBackStack = true)
                // setup 已完成（authEnabled 且未登录）但落在 setup 模式 → login 模式
                !status.setupRequired && isSetup ->
                    NavTarget("login", clearBackStack = true)
                else -> null
            }
            if (target != null) _navEvents.send(target)
        }
        // §14 底部换服务器区的地址展示源——独立 collect，不与上面的
        // authStatus 一次性探测挤同一 launch（探测失败 return 也不能带走它）
        viewModelScope.launch {
            settings.serverUrl.collect { url ->
                _uiState.update { it.copy(serverUrl = url) }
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

    /**
     * §14「更换服务器」：未登录态的改址出口（连接失败/会话过期/部署错配时
     * 不被卡死在表单）——跳 onboarding 入栈在本页之上，返回键回本页；
     * 地址变更的会话清理见 OnboardingViewModel.submit。与
     * SettingsViewModel.changeServer 同口径。
     */
    fun changeServer() {
        // 离开登录去换服前取消在途探测与提交，防旧服延迟回包污染 SessionManager 或在 _navEvents 滞留旧 home 跳转
        statusJob?.cancel()
        statusJob = null
        submitJob?.cancel()
        submitJob = null
        _uiState.update { it.copy(submitting = false) }
        viewModelScope.launch { _navEvents.send(NavTarget("onboarding")) }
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
        statusJob?.cancel()
        statusJob = null
        _uiState.update { it.copy(submitting = true, error = null) }
        submitJob = viewModelScope.launch {
            try {
                val body = CredentialsBody(username = username, password = state.password)
                val resp = apiCall(json) {
                    if (isSetup) api.authSetup(body) else api.authLogin(body)
                }
                if (resp.code != 200) {
                    throw ApiException(resp.code, "unexpected code ${resp.code}", httpStatus = 200)
                }
                // 以 /auth/status 为会话事实源刷新状态（含 username）；失败按登录回包兜底
                val status = runSuspendCatching { apiCall(json) { api.authStatus() } }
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
                _navEvents.send(NavTarget("home", clearBackStack = true))
            } catch (e: CancellationException) {
                throw e    // 协程取消不可吞
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(submitting = false, error = loginErrorMessage(e, isSetup))
                }
            }
        }
    }
}
