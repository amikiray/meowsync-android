package app.meowsync.core.download

import app.meowsync.core.data.ConnectivityObserver
import app.meowsync.core.data.DownloadDao
import app.meowsync.core.data.SettingsRepository
import app.meowsync.core.model.Track
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.StandardTestDispatcher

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
    override suspend fun audioUrl(trackId: String, track: Track?): String =
        "http://stub/$trackId"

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
 */
fun testTrackDownloadManager(
    dao: DownloadDao,
    layout: DownloadLayout,
    settings: SettingsRepository,
    connectivity: ConnectivityObserver,
    scope: CoroutineScope,
    workerDispatcher: CoroutineDispatcher = StandardTestDispatcher(),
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
)
