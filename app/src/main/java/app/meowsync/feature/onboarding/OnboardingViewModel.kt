package app.meowsync.feature.onboarding

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.meowsync.core.data.SettingsRepository
import app.meowsync.core.network.MeowSyncApi
import app.meowsync.core.network.PingRepository
import app.meowsync.core.network.SessionCookieJar
import app.meowsync.core.network.SessionManager
import app.meowsync.core.network.apiCall
import app.meowsync.core.network.PingResult
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * §13.1 路由跳转指令（route 串见 §13.1 路由表）。
 * `clearBackStack=true` → 目标为终态页（home/login）时 `popUpTo(0) inclusive` 清栈。
 * U7 各 ViewModel 共用的导航事件载体。
 */
data class NavTarget(val route: String, val clearBackStack: Boolean = false)

/**
 * §4.3 `PingResult.Fail` → 用户可读错误文案（onboarding/settings 共用归一口径）：
 * TLS（自签/hostname 不匹配）、超时、不可达、HTTP 非 2xx、响应体断言失败、非法 URL。
 */
internal fun pingErrorMessage(fail: PingResult.Fail): String = when (fail) {
    PingResult.Fail.InvalidUrl ->
        "地址格式不正确，示例：http://192.168.1.5:3101 或 https://nas.lan/meowsync"
    PingResult.Fail.Timeout ->
        "连接超时——请检查服务器负载与网络后重试"
    PingResult.Fail.Tls ->
        "证书校验失败：服务器证书不受信任（自签名？），请改用 http:// 或部署受信证书"
    PingResult.Fail.Unreachable ->
        "无法连接，检查地址、端口与网络；若经反代部署请确认 /ping 可达"
    is PingResult.Fail.Http ->
        "服务器返回错误（HTTP ${fail.code}）——请确认该地址是 MeowSync 服务"
    PingResult.Fail.BadResponse ->
        "服务器响应异常——/ping 未返回 ok，请确认该地址是 MeowSync 服务"
}

/** server URL 归一化结果（纯数据，JVM 可测） */
data class UrlNormalization(
    /** 归一化后的 http(s) URL 原文（`HttpUrl.toString()`，尾部带 `/`）；非法输入为 null */
    val url: String?,
    /** `http://` 明文连接标记（UI 警告文案用） */
    val cleartext: Boolean,
    /** 非法输入的原因文案；输入为空/合法时为 null */
    val error: String?,
)

/**
 * §13.1 onboarding server URL 归一化：
 * - trim；无 scheme 时补 `http://`（自建部署多为 LAN 明文，https 需显式输入）；
 * - `toHttpUrlOrNull` 解析——非 http(s) scheme、缺 host 等一律判非法；
 * - base-path 原样透传（`/meowsync` 不变）；仅空路径由 HttpUrl 序列化为 `/`。
 */
internal fun normalizeServerUrl(raw: String): UrlNormalization {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return UrlNormalization(url = null, cleartext = false, error = null)
    val withScheme = if ("://" in trimmed) trimmed else "http://$trimmed"
    val http = withScheme.toHttpUrlOrNull()
        ?: return UrlNormalization(
            url = null,
            cleartext = false,
            error = "地址格式不正确，示例：http://192.168.1.5:3101 或 https://nas.lan/meowsync",
        )
    return UrlNormalization(
        url = http.toString(),
        cleartext = http.scheme == "http",
        error = null,
    )
}

/**
 * §13.1 onboarding：server URL 输入 → `PingRepository` 根级探活 →
 * `SettingsRepository.setServerUrl`（内部双写 `SharedPrefsServerUrlStore`，
 * 拦截器即刻可见）→ 复用启动路由决策（authStatus 三态）导航。
 *
 * §14「改地址」语义并入此处：前后地址不同 → `SessionCookieJar.clear()`
 * （旧 host 的 ms_session 失效，后续由 login 路由体现重新登录）。
 */
@HiltViewModel
class OnboardingViewModel @Inject constructor(
    private val pingRepository: PingRepository,
    private val settings: SettingsRepository,
    private val api: MeowSyncApi,
    private val sessionManager: SessionManager,
    private val cookieJar: SessionCookieJar,
    private val json: Json,
) : ViewModel() {

    data class UiState(
        val input: String = "",
        val checking: Boolean = false,
        /** 探活/保存阶段失败原因（非法输入错误走 [UrlNormalization.error] 即时展示） */
        val error: String? = null,
    ) {
        /** 输入实时归一化预览（hint/明文警告用） */
        val normalized: UrlNormalization get() = normalizeServerUrl(input)

        /** 可提交：非空且归一化成功且未在探活中 */
        val submittable: Boolean get() = normalized.url != null && !checking
    }

    private val _uiState = MutableStateFlow(UiState())
    val uiState: StateFlow<UiState> = _uiState.asStateFlow()

    /** Channel+receiveAsFlow：无订阅者时事件缓冲不丢（SharedFlow replay=0 有空窗） */
    private val _navEvents = Channel<NavTarget>(Channel.BUFFERED)
    val navEvents: Flow<NavTarget> = _navEvents.receiveAsFlow()

    fun onInputChange(value: String) {
        _uiState.update { it.copy(input = value, error = null) }
    }

    /** 探活 → 保存 → §13.1 决策导航；幂等（checking 期间忽略重复点击） */
    fun submit() {
        val state = _uiState.value
        val normalized = state.normalized
        if (state.checking) return
        if (normalized.url == null) {
            _uiState.update {
                it.copy(error = normalized.error ?: "请输入服务器地址")
            }
            return
        }
        val url = normalized.url
        _uiState.update { it.copy(checking = true, error = null) }
        viewModelScope.launch {
            // §4.3 /ping 根级豁免：剥离用户 base-path 探测可达性
            val ping = runCatching { pingRepository.ping(url) }
                .getOrElse { PingResult.Fail.Unreachable }
            if (ping is PingResult.Fail) {
                _uiState.update {
                    it.copy(checking = false, error = pingErrorMessage(ping))
                }
                return@launch
            }
            val previous = settings.serverUrl.first()
            runCatching { settings.setServerUrl(url) }
                .onFailure { e ->
                    _uiState.update {
                        it.copy(checking = false, error = "保存地址失败：${e.message ?: "未知错误"}")
                    }
                    return@launch
                }
            if (previous.isNotBlank() && previous != url) {
                // §14 改地址 → 清会话凭据（新 host 本就无 cookie，清的是旧 host 残留）
                cookieJar.clear()
            }
            // §13.1 启动路由决策复用（与 SessionManager.applyStatus 三态同序：
            // 服务端 `setupRequired = !authEnabled` 互反，setupRequired 必须先判）
            val status = runCatching { apiCall(json) { api.authStatus() } }.getOrNull()?.data
            if (status != null) {
                sessionManager.applyStatus(status)
            } else {
                // 状态未知但已换址——旧会话信息属上一部署，best-effort 清到 LOGGED_OUT
                //（公有面无 UNKNOWN 复位口；logout 语义最贴近且不发 SessionExpired 事件）
                launch { runCatching { sessionManager.logout(api) } }
            }
            val route = when {
                // ping 已过但 status 拉取失败——保守进 home，鉴权拦截器会在需要时兜底踢回
                status == null -> "home"
                status.setupRequired -> "login?setup=true"
                !status.authEnabled -> "home"
                !status.authenticated -> "login"
                else -> "home"
            }
            _uiState.update { it.copy(checking = false) }
            _navEvents.send(NavTarget(route, clearBackStack = route == "home"))
        }
    }
}
