package io.github.aimkiray.meowsync.feature.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.aimkiray.meowsync.core.data.SettingsRepository
import io.github.aimkiray.meowsync.core.network.MeowSyncApi
import io.github.aimkiray.meowsync.core.network.PingRepository
import io.github.aimkiray.meowsync.core.network.PingResult
import io.github.aimkiray.meowsync.core.network.SessionManager
import io.github.aimkiray.meowsync.core.network.apiCall
import io.github.aimkiray.meowsync.core.util.platformClearAppCacheDir
import io.github.aimkiray.meowsync.core.util.platformIoDispatcher
import io.github.aimkiray.meowsync.feature.onboarding.NavTarget
import io.github.aimkiray.meowsync.feature.onboarding.pingErrorMessage
import coil3.PlatformContext
import coil3.SingletonImageLoader
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json

/** §14 账号区展示态（authStatus + auth/me 聚合） */
data class AccountInfo(
    val authEnabled: Boolean,
    val authenticated: Boolean,
    val username: String? = null,
    val role: String? = null,
)

/**
 * §14 设置屏 ViewModel：DataStore 五档设置 + 账号信息 + 服务器测试/更换 +
 * 缓存清理 + 退出登录。全部写操作走 `SettingsRepository`（双写 SP 同步口）。
 *
 * 缓存清理需要 `PlatformContext`（Coil `SingletonImageLoader` + 平台
 * cacheDir 缝 `platformClearAppCacheDir`——`PlatformContext` 在 Android 即
 * `Context` typealias，Screen 侧调用面零变）——由 Screen 在点击时传入，
 * 保持本 VM 可 JVM 构造。
 */
@OptIn(ExperimentalAtomicApi::class)
class SettingsViewModel(
    private val settings: SettingsRepository,
    private val api: MeowSyncApi,
    private val sessionManager: SessionManager,
    private val pingRepository: PingRepository,
    private val json: Json,
    private val appScope: CoroutineScope,
) : ViewModel() {

    data class UiState(
        val serverUrl: String = "",
        val audioQuality: Int = SettingsRepository.DEFAULT_AUDIO_QUALITY,
        val wifiOnly: Boolean = true,
        val themeMode: String = SettingsRepository.DEFAULT_THEME_MODE,
        /** null = 未配置 */
        val downloadToken: String? = null,
        val session: SessionManager.SessionState = SessionManager.SessionState.UNKNOWN,
        /** 账号区；null = 尚未拉取 */
        val account: AccountInfo? = null,
        /** 「测试连接」/关于面板共享的 ping 结果文案 */
        val pingResult: String? = null,
        /** ping 在飞态——Screen 据此禁用「测试连接」（AtomicBoolean 不入重组，镜像入 UiState） */
        val pingInFlight: Boolean = false,
        /** 一次性提示（缓存清理结果等），Screen snackbar 展示后 [consumeNotice] */
        val notice: String? = null,
        /** §7.3/§8 CRT 扫描线开关（全局叠层总开关） */
        val pixelScanlines: Boolean = SettingsRepository.DEFAULT_PIXEL_SCANLINES,
        /** §8.3 播放器底衬 Bayer 抖动开关 */
        val pixelDither: Boolean = SettingsRepository.DEFAULT_PIXEL_DITHER,
        /** §9.1 循环模式偏好（`LoopMode.name` 串——NONE/ALL/ONE） */
        val loopMode: String = SettingsRepository.DEFAULT_LOOP_MODE,
    )

    private data class Prefs(
        val serverUrl: String,
        val audioQuality: Int,
        val wifiOnly: Boolean,
        val themeMode: String,
        val downloadToken: String?,
    )

    /** 像素特效两开关（LocalPixelEffects 的数据侧）+ 循环模式偏好；独立于 Prefs——combine 类型化上限 5 流 */
    private data class MiscPrefs(val scanlines: Boolean, val dither: Boolean, val loopMode: String)

    private data class Ephemeral(
        val pingResult: String? = null,
        /** pingResult 归属的服务器地址——换址后旧结果即陈旧，uiState 出口按此过滤（S3） */
        val pingedUrl: String? = null,
        val notice: String? = null,
        val pingInFlight: Boolean = false,
    )

    private val _account = MutableStateFlow<AccountInfo?>(null)
    private val _ephemeral = MutableStateFlow(Ephemeral())

    /** Channel+receiveAsFlow：无订阅者时事件缓冲不丢（SharedFlow replay=0 有空窗） */
    private val _navEvents = Channel<NavTarget>(Channel.BUFFERED)
    val navEvents: Flow<NavTarget> = _navEvents.receiveAsFlow()

    private val prefsFlow = combine(
        settings.serverUrl,
        settings.audioQuality,
        settings.wifiOnly,
        settings.themeMode,
        settings.downloadToken,
    ) { url, quality, wifi, theme, token -> Prefs(url, quality, wifi, theme, token) }

    private val miscPrefsFlow = combine(
        settings.pixelScanlines,
        settings.pixelDither,
        settings.loopMode,
        ::MiscPrefs,
    )

    val uiState: StateFlow<UiState> = combine(
        prefsFlow, sessionManager.state, _account, _ephemeral, miscPrefsFlow,
    ) { prefs, session, account, ep, misc ->
        UiState(
            serverUrl = prefs.serverUrl,
            audioQuality = prefs.audioQuality,
            wifiOnly = prefs.wifiOnly,
            themeMode = prefs.themeMode,
            downloadToken = prefs.downloadToken,
            session = session,
            account = account,
            // S3：pingResult 只在其归属地址下展示——serverUrl 变更（更换服务器回来）
            // 后旧地址的结果即陈旧，比对不一致视为已清；在飞态豁免（「检测中…」与
            // 结果落位瞬间 pingedUrl 仍是上一轮地址，结果写出时才更新）
            pingResult = ep.pingResult.takeIf {
                ep.pingInFlight || ep.pingedUrl == prefs.serverUrl
            },
            pingInFlight = ep.pingInFlight,
            notice = ep.notice,
            pixelScanlines = misc.scanlines,
            pixelDither = misc.dither,
            loopMode = misc.loopMode,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), UiState())

    init {
        refreshAccount()
    }

    /** §14 账号信息：authStatus 定部署态；已登录时补 /auth/me 的 role */
    fun refreshAccount() {
        viewModelScope.launch {
            val status = runCatching { apiCall(json) { api.authStatus() } }.getOrNull()?.data
            if (status != null) {
                sessionManager.applyStatus(status)
                if (status.authEnabled && status.authenticated) {
                    val me = runCatching { apiCall(json) { api.authMe() } }.getOrNull()?.data
                    _account.value = AccountInfo(
                        authEnabled = true,
                        authenticated = true,
                        username = me?.username ?: status.username,
                        role = me?.role,
                    )
                } else {
                    _account.value = AccountInfo(
                        authEnabled = status.authEnabled,
                        authenticated = false,
                    )
                }
            } else {
                // 拉取失败（离线/服务不可达）——不落死态，按 SessionManager 现状兜底显示
                val session = sessionManager.state.value
                _account.value = AccountInfo(
                    authEnabled = session != SessionManager.SessionState.OPEN,
                    authenticated = session == SessionManager.SessionState.LOGGED_IN,
                    username = sessionManager.username.value,
                )
            }
        }
    }

    // ── §14 设置项写口 ─────────────────────────────────────────

    fun setAudioQuality(br: Int) {
        viewModelScope.launch { runCatching { settings.setAudioQuality(br) } }
    }

    fun setWifiOnly(enabled: Boolean) {
        viewModelScope.launch { runCatching { settings.setWifiOnly(enabled) } }
    }

    fun setThemeMode(mode: String) {
        viewModelScope.launch { runCatching { settings.setThemeMode(mode) } }
    }

    fun setPixelScanlines(enabled: Boolean) {
        viewModelScope.launch { runCatching { settings.setPixelScanlines(enabled) } }
    }

    fun setPixelDither(enabled: Boolean) {
        viewModelScope.launch { runCatching { settings.setPixelDither(enabled) } }
    }

    /**
     * §9.1 循环模式偏好写口：`LoopMode.name` 串（NONE/ALL/ONE，repo 白名单收口）。
     * 只写真源 SettingsRepository——QueueManager 端持续收流镜像自行跟进，
     * VM 不引 playback 枚举/不持 QueueManager（F1 单向数据流）。
     */
    fun setLoopMode(mode: String) {
        viewModelScope.launch { runCatching { settings.setLoopMode(mode) } }
    }

    /** §4.9 下载令牌：blank 视为清除；双写 DownloadTokenStore（拦截器同步读） */
    fun setDownloadToken(token: String?) {
        viewModelScope.launch { runCatching { settings.setDownloadToken(token) } }
    }

    // ── §14 服务器行：测试连接 + 更换（跳 onboarding） ──────────

    /** 「测试连接」防连点：CAS 认领后才发 ping（update 间隙也可能被二次点入）。
     * kotlin.concurrent.atomics —— java AtomicBoolean 的公共对等型（CAS 同源）。 */
    private val pingInFlight = AtomicBoolean(false)

    /** 「测试连接」：ping 当前已配 base URL（根级 /ping，§4.3）；在飞时忽略重复点击 */
    fun testConnection() {
        if (!pingInFlight.compareAndSet(false, true)) return
        _ephemeral.update { it.copy(pingResult = "检测中…", pingInFlight = true) }
        viewModelScope.launch {
            // S2：旗标双写（原子 + uiState 镜像）必须在 finally 归还——launch 体内
            // 任何非取消异常（serverUrl.first() 的 DataStore 读、ping 的实现异常等）
            // 否则会让「测试连接」永久禁用
            try {
                val url = settings.serverUrl.first()
                val result = if (url.isBlank()) {
                    null
                } else {
                    try {
                        pingRepository.ping(url)
                    } catch (e: CancellationException) {
                        throw e    // 协程取消不吞——全仓惯例
                    } catch (e: Exception) {
                        PingResult.Fail.Unreachable
                    }
                }
                _ephemeral.update {
                    it.copy(
                        pingedUrl = url,
                        pingResult = when (result) {
                            null -> "未配置服务器地址"
                            PingResult.Ok -> "连接正常"
                            is PingResult.Fail -> pingErrorMessage(result)
                        },
                    )
                }
            } finally {
                pingInFlight.store(false)
                _ephemeral.update { it.copy(pingInFlight = false) }
            }
        }
    }

    /** 「更换」：跳 onboarding 重新配置（保存时若地址变更会清会话，见 OnboardingViewModel） */
    fun changeServer() {
        viewModelScope.launch { _navEvents.send(NavTarget("onboarding")) }
    }

    /** 关于面板 ping（与测试连接同通道，结果文案复用） */
    fun refreshPing() = testConnection()

    // ── §14 退出登录：/auth/logout + CookieJar.clear → 回 login ──

    fun logout() {
        viewModelScope.launch {
            // 先导航再善后——用户不被 /auth/logout 网络调用卡住；
            // 清会话（api.authLogout + CookieJar.clear + LOGGED_OUT）挂 applicationScope
            // fire-and-forget，VM 随 settings 离屏销毁也不中断
            _navEvents.send(NavTarget("login", clearBackStack = true))
            appScope.launch { runCatching { sessionManager.logout(api) } }
        }
    }

    // ── §14 清除缓存：Coil memory+disk + 应用 cacheDir（不下歌、不登出） ──

    fun clearCaches(context: PlatformContext) {
        viewModelScope.launch {
            val ok = runCatching {
                SingletonImageLoader.get(context).memoryCache?.clear()
                // 阻塞磁盘段走平台 IO 调度器（android=Dispatchers.IO 逐字；
                // iOS 无 IO dispatcher→Default，coroutines 原生同型回落）
                withContext(platformIoDispatcher) {
                    SingletonImageLoader.get(context).diskCache?.clear()
                    // 应用 cacheDir 清空走平台缝（android=原 cacheDir 遍历逐字；
                    // iOS=NSCachesDirectory 同口径）
                    platformClearAppCacheDir(context)
                }
            }.isSuccess
            _ephemeral.update {
                it.copy(notice = if (ok) "缓存已清理" else "缓存清理失败")
            }
        }
    }

    fun consumeNotice() {
        _ephemeral.update { it.copy(notice = null) }
    }
}
