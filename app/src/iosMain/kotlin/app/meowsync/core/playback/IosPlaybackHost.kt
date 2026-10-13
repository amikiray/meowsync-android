package app.meowsync.core.playback

import app.meowsync.core.data.SettingsRepository
import app.meowsync.core.network.ServerUrlProvider
import app.meowsync.core.util.platformLogWarn
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsBytes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * §7.3/P4 `IosPlaybackHost`——`MeowSyncPlaybackService` 的 iOS 生命周期等价物。
 * iOS 无 FGS/服务进程概念：KMP 对象图常驻 App 进程，`UIBackgroundModes=audio`
 * （iosApp/Info.plist 声明，本单元不改）+ active `AVAudioSession` 即后台保活。
 *
 * 职责对照 service `onCreate`/`onDestroy`：
 * - `attachPlayer`：`QueueManager.attachPlayer` 挂接 → AVAudioSession 激活 →
 *   锁屏桥接管 → 异步 `restoreSnapshot`（**不自动播**，§9.6）+ 持久化倍速恢复（§8.2）。
 * - `detachPlayer`：桥释放 → 会话停用 → `QueueManager.detachPlayer`
 *   （其内部采样末位置并立即落盘，对齐 service onTaskRemoved/onDestroy 语义）。
 *
 * 宿主接入点（iosApp/ SwiftUI 或 framework 消费方，本单元不接）：
 * ```
 * val host = IosPlaybackHost(queueManager, settings, appScope, serverUrlStore,
 *     IosPlaybackHost.ktorArtworkLoader(appHttpClient))
 * host.attachPlayer(iosQueuePlayer)   // 播放引擎（P1 IosQueuePlayer）就位后
 * host.detachPlayer()                 // app 终止前（可省——进程亡则对象图亡）
 * ```
 *
 * @param scope app 级 scope，须主线程亲和（`SupervisorJob() + Dispatchers.Main`）——
 *   QueueManager 非挂起 API 与 QueuePlayer 调用均要求主线程（QueuePlayer.kt:13）。
 * @param serverUrlProvider 服务端 base 读口（file_ 曲封面拼服务端路径必须；
 *   无 base 时 file_ 封面落空，远程 CDN 封面照常——common `coverUrl` 语义）。
 * @param artworkLoader 封面字节加载器；门控封面（`/img-proxy`、`file_` `kind=cover`）
 *   须带凭据（Cookie/`x-download-token`）——装配时传 `ktorArtworkLoader(凭据client)`；
 *   传 null → 锁屏不出封面，其余功能无损。
 */
class IosPlaybackHost(
    private val queueManager: QueueManager,
    private val settings: SettingsRepository,
    private val scope: CoroutineScope,
    serverUrlProvider: ServerUrlProvider? = null,
    artworkLoader: (suspend (url: String) -> ByteArray?)? = null,
) {
    private val audioSessionCenter = IosAudioSessionCenter(queueManager)
    private val lockScreenBridge = IosLockScreenBridge(
        queueManager = queueManager,
        serverUrlProvider = serverUrlProvider,
        artworkLoader = artworkLoader ?: { null },
        scope = scope,
    )

    /** 当前挂接的播放器（detach 后为 null） */
    var player: QueuePlayer? = null
        private set

    /**
     * `service.onCreate` 等价。幂等面：重复 attach 时 `QueueManager.attachPlayer`
     * 按现有 state 续播/保持暂停，`restoreSnapshot` 活队列优先短路（QM.kt:461）
     * ——宿主重建播放器后直调即可。
     */
    fun attachPlayer(player: QueuePlayer) {
        this.player = player
        queueManager.attachPlayer(player)
        audioSessionCenter.activate()
        lockScreenBridge.attach(player)
        scope.launch(Dispatchers.Main) {
            // 快照恢复在 attachPlayer 之后；恢复后不自动播（§9.6，Finamp 语义）
            runCatching { queueManager.restoreSnapshot() }
                .onFailure { platformLogWarn(TAG, "队列快照恢复失败", it) }
            // §8.2 倍速持久化恢复（service 侧 exoPlayer.setPlaybackSpeed 同位）
            runCatching { queueManager.setSpeed(settings.playbackSpeed.first()) }
                .onFailure { platformLogWarn(TAG, "倍速恢复失败", it) }
        }
    }

    /** `service.onDestroy` 等价：桥/会话先撤，`detachPlayer` 内 QM 落末位置快照。 */
    fun detachPlayer() {
        lockScreenBridge.release()
        audioSessionCenter.deactivate()
        queueManager.detachPlayer()
        player = null
    }

    companion object {
        private const val TAG = "IosPlaybackHost"

        /**
         * 装配便利件：凭据 `HttpClient` → 锁屏封面加载器。
         * 取数口径 = 一次性 GET 全量字节（封面体量小，与 Coil 链同路径）。
         * 兜底链：网络/超时等异常由 `runCatching`→`getOrNull` 落空；非 2xx 态 ktor
         * 默认不抛（`expectSuccess=false`）——错误页字节流到桥内
         * `UIImage.imageWithData` 解码失败落空（均无封面，不致命）。
         */
        fun ktorArtworkLoader(client: HttpClient): suspend (String) -> ByteArray? =
            { url -> runCatching { client.get(url).bodyAsBytes() }.getOrNull() }
    }
}
