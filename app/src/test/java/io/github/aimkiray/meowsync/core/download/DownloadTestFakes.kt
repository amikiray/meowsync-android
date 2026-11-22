package io.github.aimkiray.meowsync.core.download

import io.github.aimkiray.meowsync.core.data.ConnectivityObserver
import io.github.aimkiray.meowsync.core.data.DownloadDao
import io.github.aimkiray.meowsync.core.data.SettingsRepository
import io.github.aimkiray.meowsync.core.model.Track
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler

/**
 * 下载域共享测试 fakes（`ServerSwitchJanitorTest`/`OnboardingViewModelTest`
 * 等跨域测试复用——与 DownloadStateMachineTest 内私有 fake 同名隔离）。
 * 只满足「构造 + 非 worker 路径」：worker 真正开跑属状态机测试域。
 */

/** 不碰网络的执行体——测试面不真跑 worker，被触达即断言信号 */
class StubTransport : DownloadTransport {
    override suspend fun download(
        url: String,
        partFile: PlatformFile,
        onStart: suspend (Long?) -> Unit,
        onProgress: suspend (Long, Long?) -> Unit,
    ): DownloadResult = error("unused")
}

/**
 * `ConnectivityObserver`（滞留 androidMain/T3 域）→ common 口
 * `DownloadNetworkPort` 薄包——接口面逐方法同名委托，测试装配用。
 */
class ConnectivityPortAdapter(
    private val observer: ConnectivityObserver,
) : DownloadNetworkPort {
    override val isOnline: Flow<Boolean> = observer.isOnline
    override fun isOnlineNow(): Boolean = observer.isOnlineNow()
    override fun isUnmeteredNow(): Boolean = observer.isUnmeteredNow()
}

class StubPlanResolver : DownloadPlanResolver {
    override suspend fun audioUrl(trackId: String, track: Track?): AudioPlan =
        AudioPlan("http://stub/$trackId", AudioPlan.TAG_NET)

    override suspend fun coverArtifact(track: Track?): RemoteArtifact? = null

    override suspend fun lyricsArtifact(trackId: String, track: Track?): RemoteArtifact? = null
}

class StubServiceController : DownloadServiceController {
    override fun ensureForeground() {}
    override fun requestStop() {}
}

class StubNetworkSignal : NetworkChangeSignal {
    override val changes: Flow<Unit> = emptyFlow()
}

/**
 * `TrackDownloadManager` 真身 + 全 fake 依赖的装配（internal 构造可注入
 * dispatcher/时钟）。`scope`/`workerDispatcher` 由调用方给——
 * 传未驱动的 TestScope 可让 bootstrap/pump 静默不跑。
 *
 * `workerDispatcher` 默认独占一台永不驱动的 scheduler——不能写
 * `StandardTestDispatcher()` 无参形态：它会继承 `Dispatchers.Main`
 * 的 TestCoroutineScheduler（TestMainDispatcher.currentTestScheduler），
 * 一旦 Main 与 runTest 共享 scheduler，LAZY worker 会被 advanceUntilIdle
 * 真跑起来；FakeDownloadDao 的 worker CAS 族是 error("unused")，
 * worker 抛错→completion→wake→pump→startWorker 形成无限 ping-pong，
 * advanceUntilIdle 永不返回（runTest 超时也救不了——自调度 job 挂在
 * 独立 scope 上）。隔离 scheduler 下 worker 提交即沉默：行停 QUEUED，
 * playlistId 等入队断言照常可读。
 */
fun testTrackDownloadManager(
    dao: DownloadDao,
    layout: DownloadLayout,
    settings: SettingsRepository,
    connectivity: ConnectivityObserver,
    scope: CoroutineScope,
    workerDispatcher: CoroutineDispatcher = StandardTestDispatcher(TestCoroutineScheduler()),
): TrackDownloadManager = TrackDownloadManager(
    dao = dao,
    transport = StubTransport(),
    planResolver = StubPlanResolver(),
    layout = layout,
    settings = settings,
    connectivity = ConnectivityPortAdapter(connectivity),
    serviceController = StubServiceController(),
    networkSignal = StubNetworkSignal(),
    scope = scope,
    workerDispatcher = workerDispatcher,
    clock = { 0L },
    readyCredentialGeneration = MutableStateFlow(0L),
)
