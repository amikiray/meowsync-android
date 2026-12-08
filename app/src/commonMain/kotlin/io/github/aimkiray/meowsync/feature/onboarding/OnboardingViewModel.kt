package io.github.aimkiray.meowsync.feature.onboarding

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.aimkiray.meowsync.core.data.PendingServerSwitchResumer
import io.github.aimkiray.meowsync.core.data.ServerSwitchJanitor
import io.github.aimkiray.meowsync.core.data.SettingsRepository
import io.github.aimkiray.meowsync.core.data.normalizeHttpUrlOrNull
import io.github.aimkiray.meowsync.core.data.serverSwitchKey
import io.github.aimkiray.meowsync.core.network.MeowSyncApi
import io.github.aimkiray.meowsync.core.network.PingRepository
import io.github.aimkiray.meowsync.core.network.SessionCookieJar
import io.github.aimkiray.meowsync.core.network.SessionManager
import io.github.aimkiray.meowsync.core.network.apiCall
import io.github.aimkiray.meowsync.core.network.PingResult
import kotlinx.coroutines.CancellationException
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

/**
 * §13.1 路由跳转指令（route 串见 §13.1 路由表）。
 * `clearBackStack=true` → 目标为终态页（home/login）时 `popUpTo(0) inclusive` 清栈。
 * U7 各 ViewModel 共用的导航事件载体。
 */
data class NavTarget(val route: String, val clearBackStack: Boolean = false)

/**
 * §4.3 `PingResult.Fail` → 用户可读错误文案（onboarding/settings 共用归一口径）：
 * TLS（自签/hostname 不匹配）、明文被平台安全策略拦截（iOS ATS）、超时、
 * 不可达、HTTP 非 2xx、响应体断言失败、非法 URL。
 */
// 分支一律 `is` 类型判而非 object 等值判——G3 实跑取证：本 when 在 K/N 下
// 对 Fail.Http 之外的 object 单例返回点落空抛 NoWhenBranchMatchedException
//（ips 143103 帧 pingErrorMessage+771），同判据的 is 写法逐字等价且
// 对新增 Fail 子类以 else 兜底文案代替 crash。
internal fun pingErrorMessage(fail: PingResult.Fail): String = when {
    fail is PingResult.Fail.InvalidUrl ->
        "地址格式不正确，示例：http://192.168.1.5:3101 或 https://nas.lan/meowsync"
    fail is PingResult.Fail.Timeout ->
        "连接超时——请检查服务器负载与网络后重试"
    fail is PingResult.Fail.Tls ->
        "证书校验失败：服务器证书不受信任（自签名？），请改用 http:// 或部署受信证书"
    fail is PingResult.Fail.CleartextBlocked ->
        "公网明文 http 被 iOS 安全策略拒绝——请改用 https:// 或局域网地址"
    fail is PingResult.Fail.Unreachable ->
        "无法连接，检查地址、端口与网络；若经反代部署请确认 /ping 可达"
    fail is PingResult.Fail.Http ->
        "服务器返回错误（HTTP ${fail.code}）——请确认该地址是 MeowSync 服务"
    fail is PingResult.Fail.BadResponse ->
        "服务器响应异常——/ping 未返回 ok，请确认该地址是 MeowSync 服务"
    else -> "连接失败——请确认该地址是 MeowSync 服务"
}

/** server URL 归一化结果（纯数据，JVM 可测） */
data class UrlNormalization(
    /** 归一化后的 http(s) URL 原文（android=`HttpUrl.toString()`，尾部带 `/`）；非法输入为 null */
    val url: String?,
    /** `http://` 明文连接标记（UI 警告文案用） */
    val cleartext: Boolean,
    /** 非法输入的原因文案；输入为空/合法时为 null */
    val error: String?,
)

/**
 * §13.1 onboarding server URL 归一化：
 * - trim；无 scheme 时补 `http://`（自建部署多为 LAN 明文，https 需显式输入）；
 * - `normalizeHttpUrlOrNull` 平台解析（android=okhttp `toHttpUrlOrNull`，
 *   接受/拒绝集合与序列化输出不变）——非 http(s) scheme、缺 host 等一律判非法；
 * - base-path 原样透传（`/meowsync` 不变）；仅空路径序列化为 `/`。
 */
internal fun normalizeServerUrl(raw: String): UrlNormalization {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return UrlNormalization(url = null, cleartext = false, error = null)
    val withScheme = if ("://" in trimmed) trimmed else "http://$trimmed"
    val url = normalizeHttpUrlOrNull(withScheme)
        ?: return UrlNormalization(
            url = null,
            cleartext = false,
            error = "地址格式不正确，示例：http://192.168.1.5:3101 或 https://nas.lan/meowsync",
        )
    return UrlNormalization(
        url = url,
        // scheme 判据等价 `http.scheme == "http"`：归一化串 scheme 段小写
        // 且恒含 "://"（okhttp/ktor 序列化同形），前缀判定逐字等价
        cleartext = url.startsWith("http://"),
        error = null,
    )
}

/**
 * §13.1 onboarding：server URL 输入 → `PingRepository` 根级探活 →
 * `PendingServerSwitchResumer.saveServer`（持久化有效地址，
 * 拦截器即刻可见）→ 复用启动路由决策（authStatus 三态）导航。
 *
 * §14「改地址」语义并入此处：前后地址不同 → `ServerSwitchJanitor.migrate`
 * 的 flip（写地址 + `SessionCookieJar.clear()`——旧 host 的 ms_session
 * 失效，后续由 login 路由体现重新登录），与迁移清域同一 syncMutex 临界区。
 */
class OnboardingViewModel(
    private val pingRepository: PingRepository,
    private val settings: SettingsRepository,
    private val api: MeowSyncApi,
    private val sessionManager: SessionManager,
    private val cookieJar: SessionCookieJar,
    private val janitor: ServerSwitchJanitor,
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

    private val pendingSwitchResumer = PendingServerSwitchResumer(settings, janitor, cookieJar)

    init {
        viewModelScope.launch {
            try {
                pendingSwitchResumer.resumePendingServerSwitch()
                val current = settings.serverUrl.first()
                if (current.isNotBlank()) {
                    _uiState.update { if (it.input.isBlank()) it.copy(input = current) else it }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _uiState.update { it.copy(error = "无法读取或恢复服务器设置，请重试") }
            }
        }
    }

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
            try {
                val ping = try {
                    pingRepository.ping(url)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    PingResult.Fail.Unreachable
                }
                // Identity comparison avoids the Kotlin/Native nested sealed-interface is-check bug.
                if (ping !== PingResult.Ok) {
                    val message = if (ping is PingResult.Fail) pingErrorMessage(ping)
                    else "连接失败——请确认该地址是 MeowSync 服务"
                    _uiState.update { it.copy(error = message) }
                    return@launch
                }
                val previousUrl = settings.serverUrl.first().trim()
                val switchedServer = previousUrl.isNotEmpty() &&
                    serverSwitchKey(previousUrl) != serverSwitchKey(url)
                pendingSwitchResumer.saveServer(url)
                val status = try {
                    apiCall(json) { api.authStatus() }.data
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
                if (status != null) sessionManager.applyStatus(status)
                else sessionManager.resetToUnknown()
                val route = when {
                    status?.setupRequired == true -> "login?setup=true"
                    status != null && status.authEnabled && !status.authenticated -> "login"
                    sessionManager.state.value == SessionManager.SessionState.LOGGED_OUT -> "login"
                    else -> "home"
                }
                _navEvents.send(NavTarget(route, clearBackStack = route == "home" || switchedServer))
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _uiState.update { it.copy(error = "保存地址或恢复换服失败，请重试") }
            } finally {
                _uiState.update { it.copy(checking = false) }
            }
        }
    }
}
