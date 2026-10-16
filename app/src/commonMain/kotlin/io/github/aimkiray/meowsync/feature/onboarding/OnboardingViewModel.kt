package io.github.aimkiray.meowsync.feature.onboarding

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.aimkiray.meowsync.core.data.ServerSwitchJanitor
import io.github.aimkiray.meowsync.core.data.SettingsRepository
import io.github.aimkiray.meowsync.core.data.normalizeHttpUrlOrNull
import io.github.aimkiray.meowsync.core.network.MeowSyncApi
import io.github.aimkiray.meowsync.core.network.PingRepository
import io.github.aimkiray.meowsync.core.network.SessionCookieJar
import io.github.aimkiray.meowsync.core.network.SessionManager
import io.github.aimkiray.meowsync.core.network.apiCall
import io.github.aimkiray.meowsync.core.network.PingResult
import io.github.aimkiray.meowsync.core.util.platformLogWarn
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
 * TLS（自签/hostname 不匹配）、超时、不可达、HTTP 非 2xx、响应体断言失败、非法 URL。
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
 * `SettingsRepository.setServerUrl`（内部双写 `SharedPrefsServerUrlStore`，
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

    init {
        // §14 改地址再入回填：已配置地址时预填输入框（登录页/设置页跳来皆
        // "编辑"而非重填）；首装 serverUrl 为空串则不动——placeholder 提示保持原样
        viewModelScope.launch {
            val cur = settings.serverUrl.first()
            if (cur.isNotBlank()) {
                _uiState.update { if (it.input.isBlank()) it.copy(input = cur) else it }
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
          // G3-诊断：本协程体内任一漏网异常在 K/N 即 terminate（无 JVM
          // 默认 handler）——日志留证后原样重抛，iOS 侧 NSLog 可捞。
          try {
            // §4.3 /ping 根级豁免：剥离用户 base-path 探测可达性
            val ping = runCatching { pingRepository.ping(url) }
                .getOrElse { PingResult.Fail.Unreachable }
            // 判成功用 `=== Ok` 恒等判而非 `is Fail` 反向判——G3 实跑取证：
            // K/N 下 `PingResult.Ok is PingResult.Fail` 误判 true（嵌套 sealed
            // interface 的 is 塌缩到根接口表，`log show` 实证 fail class=Ok），
            // 原写法 Ok 落进 Fail 分支经 pingErrorMessage 抛
            // NoWhenBranchMatchedException 杀进程（ips 142554）。
            if (ping !== PingResult.Ok) {
                val msg = if (ping is PingResult.Fail) {
                    pingErrorMessage(ping)
                } else {
                    "连接失败——请确认该地址是 MeowSync 服务"
                }
                _uiState.update { it.copy(checking = false, error = msg) }
                return@launch
            }
            val previous = settings.serverUrl.first()
            // §14 改地址判等先归一化存量串——历史/SP 兜底写入的非归一形态
            //（如 "http://a:3101" 缺尾斜杠）不应误判为地址变更而误清 cookie；
            // 存量无法归一（非法串）时视为不同地址，照常清
            if (previous.isNotBlank() && normalizeServerUrl(previous).url != url) {
                // S1 换服迁移：flip 与清域同锁（获锁→翻址→清域→释锁）——
                // setServerUrl 的 SP 提交即刻对拦截器可见，锁外先翻址会在
                // [翻址→获锁] 窗口放进在途 sync，携旧墓碑/dirty lib:index/旧
                // token 打向新服；会话凭据（旧 host 残留 cookie）同窗口清
                runCatching {
                    janitor.migrate {
                        settings.setServerUrl(url)
                        cookieJar.clear()
                    }
                }.onFailure { e ->
                    _uiState.update {
                        it.copy(checking = false, error = "保存地址失败：${e.message ?: "未知错误"}")
                    }
                    return@launch
                }
            } else {
                // 同址/首配：归一化值回写（trim/补 scheme/尾斜杠形态归一）
                runCatching { settings.setServerUrl(url) }
                    .onFailure { e ->
                        _uiState.update {
                            it.copy(checking = false, error = "保存地址失败：${e.message ?: "未知错误"}")
                        }
                        return@launch
                    }
            }
            // §13.1 启动路由决策复用（与 SessionManager.applyStatus 三态同序：
            // 服务端 `setupRequired = !authEnabled` 互反，setupRequired 必须先判）
            val statusResp = runCatching { apiCall(json) { api.authStatus() } }
            statusResp.exceptionOrNull()?.let {
                platformLogWarn("G3", "authStatus probe failed", it)
            }
            val status = statusResp.getOrNull()?.data
            if (status != null) {
                sessionManager.applyStatus(status)
            } else {
                // 状态拉取失败但已换址——旧会话信息属上一部署，复位 UNKNOWN
                //（诚实态，后续探针/401 自然接管）：logout 会向新服发无谓 POST，
                // 且落 LOGGED_OUT 会被 AppScaffold 的 state 派生门槛当「过期
                // 踢出」踢回 login 并误弹过期提示
                sessionManager.resetToUnknown()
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
            // A-③ SessionExpired×submit 竞态收口：探活/状态拉取在途被踢
            // LOGGED_OUT 时压制 home 路由改发 login——不回 home 撞鉴权墙；
            // route 本就指向 login/setup 或会话未失效时原样透传
            val finalRoute = if (route == "home" &&
                sessionManager.state.value == SessionManager.SessionState.LOGGED_OUT
            ) {
                "login"
            } else {
                route
            }
            _navEvents.send(NavTarget(finalRoute, clearBackStack = finalRoute == "home"))
          } catch (e: CancellationException) {
            throw e    // 协程取消不可吞
          } catch (e: Throwable) {
            platformLogWarn("G3", "onboarding submit coroutine failed", e)
            platformLogWarn("G3", "stack: ${e.stackTraceToString().take(4000)}", e)
            throw e
          }
        }
    }
}
