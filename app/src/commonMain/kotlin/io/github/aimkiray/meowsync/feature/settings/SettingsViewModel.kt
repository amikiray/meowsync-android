package io.github.aimkiray.meowsync.feature.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.aimkiray.meowsync.core.data.SettingsRepository
import io.github.aimkiray.meowsync.core.network.MeowSyncApi
import io.github.aimkiray.meowsync.core.network.PingRepository
import io.github.aimkiray.meowsync.core.network.PingResult
import io.github.aimkiray.meowsync.core.network.SessionManager
import io.github.aimkiray.meowsync.core.network.apiCall
import io.github.aimkiray.meowsync.core.themepack.ThemePackError
import io.github.aimkiray.meowsync.core.themepack.ThemePackImportResult
import io.github.aimkiray.meowsync.core.themepack.ThemePackManifest
import io.github.aimkiray.meowsync.core.themepack.ThemePackStore
import io.github.aimkiray.meowsync.core.util.platformClearAppCacheDir
import io.github.aimkiray.meowsync.core.util.platformIoDispatcher
import io.github.aimkiray.meowsync.core.util.runSuspendCatching
import io.github.aimkiray.meowsync.feature.onboarding.NavTarget
import io.github.aimkiray.meowsync.feature.onboarding.pingErrorMessage
import coil3.PlatformContext
import coil3.SingletonImageLoader
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import okio.FileSystem
import okio.Path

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
 *
 * `themePackStore` 可空（themepack-A §8.2）：双端 DI 均已注册真 store；
 * 可空兜底留给无 DI 装配的宿主（预览/测试），包相关口退化为空态 no-op。
 */
@OptIn(ExperimentalAtomicApi::class)
class SettingsViewModel(
    private val settings: SettingsRepository,
    private val api: MeowSyncApi,
    private val sessionManager: SessionManager,
    private val pingRepository: PingRepository,
    private val json: Json,
    private val appScope: CoroutineScope,
    private val themePackStore: ThemePackStore? = null,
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
        /** themepack-A §5.3 `theme_id`：`pixel`（内置）| `pack:<packId>`（脏值读口已自愈回落） */
        val themeId: String = SettingsRepository.DEFAULT_THEME_ID,
        val uiChrome: String = SettingsRepository.DEFAULT_UI_CHROME,
        val deviceColor: String = SettingsRepository.DEFAULT_DEVICE_COLOR,
        val ipodFullscreen: Boolean = SettingsRepository.DEFAULT_IPOD_FULLSCREEN,
        /** 主题包导入在飞态——Sheet「导入主题包」钮据此禁用（AtomicBoolean 不入重组，镜像入 UiState） */
        val themePackImporting: Boolean = false,
    )

    private data class Prefs(
        val serverUrl: String,
        val audioQuality: Int,
        val wifiOnly: Boolean,
        val themeMode: String,
        val downloadToken: String?,
    )

    /** 像素特效两开关（LocalPixelEffects 的数据侧）+ 循环模式偏好 + theme_id；独立于 Prefs——combine 类型化上限 5 流 */
    private data class MiscPrefs(
        val scanlines: Boolean,
        val dither: Boolean,
        val loopMode: String,
        val themeId: String,
        val uiChrome: String,
        val deviceColor: String,
        val ipodFullscreen: Boolean,
    )

    private data class ChromePrefs(
        val uiChrome: String,
        val deviceColor: String,
        val ipodFullscreen: Boolean,
    )

    private data class Ephemeral(
        val pingResult: String? = null,
        /** pingResult 归属的服务器地址——换址后旧结果即陈旧，uiState 出口按此过滤（S3） */
        val pingedUrl: String? = null,
        val notice: String? = null,
        val pingInFlight: Boolean = false,
        val themePackImporting: Boolean = false,
    )

    private val _account = MutableStateFlow<AccountInfo?>(null)
    private val _ephemeral = MutableStateFlow(Ephemeral())

    /** Channel+receiveAsFlow：无订阅者时事件缓冲不丢（SharedFlow replay=0 有空窗） */
    private val _navEvents = Channel<NavTarget>(Channel.BUFFERED)
    val navEvents: Flow<NavTarget> = _navEvents.receiveAsFlow()

    /** 一次性提示通道：避免 StateFlow 合并重复提示或切换 chrome 时重放旧 snackbar */
    private val _notices = Channel<String>(Channel.BUFFERED)
    val notices: Flow<String> = _notices.receiveAsFlow()

    private fun emitNotice(message: String) {
        _notices.trySend(message)
    }

    private val prefsFlow = combine(
        settings.serverUrl,
        settings.audioQuality,
        settings.wifiOnly,
        settings.themeMode,
        settings.downloadToken,
    ) { url, quality, wifi, theme, token -> Prefs(url, quality, wifi, theme, token) }

    private val chromePrefsFlow = combine(
        settings.uiChrome,
        settings.deviceColor,
        settings.ipodFullscreen,
        ::ChromePrefs,
    )

    private val miscPrefsFlow = combine(
        settings.pixelScanlines,
        settings.pixelDither,
        settings.loopMode,
        settings.themeId,
        chromePrefsFlow,
    ) { scan, dither, loop, themeId, chrome ->
        MiscPrefs(
            scan,
            dither,
            loop,
            themeId,
            chrome.uiChrome,
            chrome.deviceColor,
            chrome.ipodFullscreen,
        )
    }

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
            themeId = misc.themeId,
            uiChrome = misc.uiChrome,
            deviceColor = misc.deviceColor,
            ipodFullscreen = misc.ipodFullscreen,
            themePackImporting = ep.themePackImporting,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), UiState())

    /**
     * 已导主题包清单（§5.5）——独立流不入 UiState（包列表只有管理面板消费，
     * 不与其余设置项同 churn）；store 缺位（无 DI 装配宿主）恒空。导入/删除后 [refreshThemePacks]。
     */
    private val _themePacks = MutableStateFlow<List<ThemePackManifest>>(emptyList())
    val themePacks: StateFlow<List<ThemePackManifest>> = _themePacks.asStateFlow()

    private var refreshAccountJob: Job? = null
    private var refreshThemePacksJob: Job? = null
    private val logoutInFlight = AtomicBoolean(false)

    init {
        refreshAccount()
        refreshThemePacks()
        // 换服或地址归一化更新后作废旧 _account 快照，非空地址自动重探防卡「加载中…」
        viewModelScope.launch {
            settings.serverUrl.distinctUntilChanged().drop(1).collect { url ->
                refreshAccountJob?.cancel()
                refreshAccountJob = null
                _account.value = null
                if (url.isNotBlank()) refreshAccount()
            }
        }
        viewModelScope.launch {
            sessionManager.state.collect { state ->
                if (state != SessionManager.SessionState.LOGGED_IN) {
                    _account.update { prev ->
                        if (prev?.authenticated == true) prev.copy(authenticated = false, username = null, role = null)
                        else prev
                    }
                }
            }
        }
    }

    private fun refreshThemePacks() {
        val store = themePackStore ?: return
        refreshThemePacksJob?.cancel()
        refreshThemePacksJob = viewModelScope.launch {
            _themePacks.value = runSuspendCatching { store.list() }.getOrDefault(emptyList())
        }
    }

    /** §14 账号信息：authStatus 定部署态；已登录时补 /auth/me 的 role */
    fun refreshAccount() {
        if (logoutInFlight.load()) return
        refreshAccountJob?.cancel()
        refreshAccountJob = viewModelScope.launch {
            val status = runSuspendCatching { apiCall(json) { api.authStatus() } }.getOrNull()?.data
            if (logoutInFlight.load()) return@launch
            if (status != null) {
                sessionManager.applyStatus(status)
                if (status.authEnabled && status.authenticated) {
                    val me = runSuspendCatching { apiCall(json) { api.authMe() } }.getOrNull()?.data
                    if (logoutInFlight.load()) return@launch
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
        viewModelScope.launch { runSuspendCatching { settings.setAudioQuality(br) } }
    }

    fun setWifiOnly(enabled: Boolean) {
        viewModelScope.launch { runSuspendCatching { settings.setWifiOnly(enabled) } }
    }

    fun setThemeMode(mode: String) {
        viewModelScope.launch { runSuspendCatching { settings.setThemeMode(mode) } }
    }

    fun setPixelScanlines(enabled: Boolean) {
        viewModelScope.launch { runSuspendCatching { settings.setPixelScanlines(enabled) } }
    }

    fun setPixelDither(enabled: Boolean) {
        viewModelScope.launch { runSuspendCatching { settings.setPixelDither(enabled) } }
    }

    /**
     * §9.1 循环模式偏好写口：`LoopMode.name` 串（NONE/ALL/ONE，repo 白名单收口）。
     * 只写真源 SettingsRepository——QueueManager 端持续收流镜像自行跟进，
     * VM 不引 playback 枚举/不持 QueueManager（F1 单向数据流）。
     */
    fun setLoopMode(mode: String) {
        viewModelScope.launch { runSuspendCatching { settings.setLoopMode(mode) } }
    }

    /** §4.9 下载令牌：blank 视为清除。 */
    fun setDownloadToken(token: String?) {
        viewModelScope.launch {
            try {
                settings.setDownloadToken(token)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                emitNotice("保存下载令牌失败，请重试")
            }
        }
    }

    // ── 主题包（themepack-A §5.5）：导入/删除/切换 ──────────────

    /**
     * 写 `theme_id`：`pixel` 回内置色板 / `pack:<packId>` 激活包
     * （格式白名单在 repo require——脏值 runCatching 吞错不崩，同其余写口）。
     */
    fun setThemeId(id: String) {
        viewModelScope.launch { runSuspendCatching { settings.setThemeId(id) } }
    }

    fun setUiChrome(value: String) {
        viewModelScope.launch { runSuspendCatching { settings.setUiChrome(value) } }
    }

    fun setDeviceColor(value: String) {
        viewModelScope.launch { runSuspendCatching { settings.setDeviceColor(value) } }
    }

    fun setIpodFullscreen(enabled: Boolean) {
        viewModelScope.launch { runSuspendCatching { settings.setIpodFullscreen(enabled) } }
    }

    /**
     * 「导入主题包」防并发（评审 M1）：并发 import 互踩 store `.wip-*` 清扫
     * （B 的 sweepWip 删 A 在飞目录→伪「读写错误」）且 PACK_LIMIT 读-改两拍
     * 可双过——CAS 认领单飞；形制同 [pingInFlight]。
     */
    private val importInFlight = AtomicBoolean(false)
    private val clearCacheInFlight = AtomicBoolean(false)

    /**
     * SAF 暂存件 → `store.import`（暂存→原子落盘在 store 内）→ 结果文案出口。
     * 暂存件用后即焚（finally 回收）——store 只消费其字节，失败路径同样
     * 不留半落盘；`themePacksScratch` 在 cacheDir 下另有系统回收兜底（§8.7）。
     * 早退路径（store 缺位 / CAS 拒入）同样先回收暂存件——picker 回调前
     * pick-*.zip 已落盘，不还原则残留（评审 L2）。
     */
    @OptIn(DelicateCoroutinesApi::class)
    fun importThemePack(path: Path, fileNameHint: String?) {
        val store = themePackStore
        if (store == null || !viewModelScope.isActive) {
            appScope.launch(platformIoDispatcher) { runCatching { FileSystem.SYSTEM.delete(path) } }
            return
        }
        if (!importInFlight.compareAndSet(false, true)) {
            appScope.launch(platformIoDispatcher) { runCatching { FileSystem.SYSTEM.delete(path) } }
            return
        }
        _ephemeral.update { it.copy(themePackImporting = true) }
        // CoroutineStart.ATOMIC guarantees the try/finally block enters even if
        // viewModelScope cancels before dispatch, so the staged file is never leaked.
        viewModelScope.launch(start = CoroutineStart.ATOMIC) {
            // 旗标双写（原子 + uiState 镜像）必须 finally 归还——否则 launch 体内
            // 任何非取消异常都会让「导入主题包」永久禁用（同 testConnection S2 注释）
            try {
                ensureActive()
                val r = runSuspendCatching { store.import(path, fileNameHint) }.getOrElse {
                    ThemePackImportResult.Err(ThemePackError.IO, it.message ?: "import throw")
                }
                when (r) {
                    is ThemePackImportResult.Ok -> {
                        refreshThemePacks()
                        emitNotice("已导入「${r.manifest.displayName}」")
                    }
                    is ThemePackImportResult.Err -> emitNotice(themePackErrorMessage(r.error))
                }
            } finally {
                withContext(NonCancellable + platformIoDispatcher) {
                    runCatching { FileSystem.SYSTEM.delete(path) }
                }
                importInFlight.store(false)
                _ephemeral.update { it.copy(themePackImporting = false) }
            }
        }
    }

    /**
     * 删包（§5.3 写侧卫生）：激活包先 `setThemeId(pixel)` 再 `delete`——
     * 先切走再删，渲染帧不读半删态；读侧 `load()==null→pixel` 自愈为双保险。
     * 删除非激活包直接删，`theme_id` 不动。
     */
    fun deleteThemePack(packId: String) {
        val store = themePackStore ?: return
        viewModelScope.launch {
            // 激活态读不出即中止——不探明就不删（避免激活包删后 theme_id 脏挂
            // 「pack:已删包」；读侧虽有 load()==null→pixel 自愈，写侧卫生不破窗）
            val activeThemeId = runSuspendCatching { settings.themeId.first() }.getOrElse {
                emitNotice("删除主题包失败")
                return@launch
            }
            if (activeThemeId == SettingsRepository.THEME_ID_PACK_PREFIX + packId) {
                val switched = runSuspendCatching {
                    settings.setThemeId(SettingsRepository.THEME_ID_PIXEL)
                }.isSuccess
                if (!switched) {
                    emitNotice("删除主题包失败")
                    return@launch
                }
            }
            val ok = runSuspendCatching { store.delete(packId) }.getOrDefault(false)
            refreshThemePacks()
            if (!ok) emitNotice("删除主题包失败")
        }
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
            // 任何非取消异常（serverUrl.first() 的 KV 读、ping 的实现异常等）
            // 否则会让「测试连接」永久禁用
            //
            // S1（评审）：全仓根 scope 无 CoroutineExceptionHandler——异常一旦逃逸
            // viewModelScope 即进程崩溃且结果文案永不落位。整段以 catch(Exception)
            // 收口；CancellationException 必须原样重抛（协程取消不吞，全仓惯例）。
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
                        pingResult = formatPingTestResult(result),
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // KV 读失败无既有归因文案：复用最接近的「不可达」一条，
                // 并把结果挂到当前展示地址，避免 S3 陈旧过滤吞掉失败提示
                _ephemeral.update {
                    it.copy(
                        pingedUrl = uiState.value.serverUrl,
                        pingResult = pingErrorMessage(PingResult.Fail.Unreachable),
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
        if (!logoutInFlight.compareAndSet(false, true)) return
        // Cancel any in-flight refreshAccount() before logout starts so its /auth/status
        // response cannot bump SessionManager.sessionGen and abort local cookie clearing.
        refreshAccountJob?.cancel()
        refreshAccountJob = null
        viewModelScope.launch {
            try {
                // Run bounded server-side /auth/logout BEFORE clearing cookies & navigating to login
                // so the existing session cookie is actually sent for revocation and cannot race with re-login.
                withContext(NonCancellable) { sessionManager.logout(api, timeoutMs = 1_500L) }
                _account.value = null
                _navEvents.send(NavTarget("login", clearBackStack = true))
            } finally {
                logoutInFlight.store(false)
            }
        }
    }

    // ── §14 清除缓存：Coil memory+disk + 应用 cacheDir（不下歌、不登出） ──

    fun clearCaches(context: PlatformContext) {
        if (importInFlight.load()) {
            emitNotice("正在导入主题包，请稍后再试")
            return
        }
        if (!clearCacheInFlight.compareAndSet(false, true)) return
        viewModelScope.launch {
            try {
                val ok = runSuspendCatching {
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
                emitNotice(if (ok) "缓存已清理" else "缓存清理失败")
            } finally {
                clearCacheInFlight.store(false)
            }
        }
    }

    fun consumeNotice() {
        _ephemeral.update { it.copy(notice = null) }
    }
}

/**
 * Maps a `/ping` result to Settings UI copy.
 * Uses identity check `=== PingResult.Ok` before `is PingResult.Fail` to avoid
 * Kotlin/Native's nested sealed-interface `when` / `is` bug (mirroring OnboardingViewModel).
 */
internal fun formatPingTestResult(result: PingResult?): String = when {
    result == null -> "未配置服务器地址"
    result === PingResult.Ok -> "连接正常"
    result is PingResult.Fail -> pingErrorMessage(result)
    else -> "连接失败——请确认该地址是 MeowSync 服务"
}

/** §5.5/§6.8 导入失败 → 用户可读中文提示（snackbar 出口）；detail 不渲染（排查走 logcat/归档件） */
private fun themePackErrorMessage(error: ThemePackError): String = when (error) {
    ThemePackError.NOT_ZIP -> "不是皮肤包"
    ThemePackError.MISSING_INNER_SKIN -> "不是皮肤包（缺少 skin.zip）"
    ThemePackError.MISSING_CONFIG -> "皮肤包缺少 config_rule.txt"
    ThemePackError.CONFIG_UNREADABLE -> "皮肤配置读不出有效行"
    ThemePackError.NO_MAPPABLE_KEYS -> "皮肤配置没有可映射的颜色"
    ThemePackError.OVERSIZE -> "主题包过大（超出容量上限）"
    ThemePackError.ENTRY_OVERFLOW -> "主题包文件数超限"
    ThemePackError.UNSAFE_ENTRY_PATH -> "主题包含不安全路径"
    ThemePackError.PACK_LIMIT -> "主题包最多保留 ${ThemePackStore.MAX_PACKS} 个，请先删除旧包"
    ThemePackError.IO -> "导入失败（读写错误）"
}
