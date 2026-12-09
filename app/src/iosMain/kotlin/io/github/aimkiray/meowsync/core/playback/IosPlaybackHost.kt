package io.github.aimkiray.meowsync.core.playback

import io.github.aimkiray.meowsync.core.data.SettingsRepository
import io.github.aimkiray.meowsync.core.download.DownloadedCoverIndex
import io.github.aimkiray.meowsync.core.network.ServerUrlProvider
import io.github.aimkiray.meowsync.core.util.platformLogWarn
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsBytes
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import okio.FileSystem
import okio.Path.Companion.toPath
import platform.Foundation.NSURL

/**
 * §7.3/P4 `IosPlaybackHost`——`MeowSyncPlaybackService` 的 iOS 生命周期等价物。
 * iOS 无 FGS/服务进程概念：KMP 对象图常驻 App 进程，`UIBackgroundModes=audio`
 * （iosApp/Info.plist 声明，本单元不改）+ active `AVAudioSession` 即后台保活。
 *
 * 职责对照 service `onCreate`/`onDestroy`：
 * - `attachPlayer`：`QueueManager.attachPlayer` 挂接 → 锁屏桥接管 →
 *   AVAudioSession **延迟激活**（首个播放意图边沿——等价 android ExoPlayer
 *   `handleAudioFocus` 仅 `playWhenReady` 时才请求音频焦点：冷启 attach 即
 *   `setActive(true)` 会打断其他 app 在播音频）→ 异步 `restoreSnapshot`
 *   （**不自动播**，§9.6）+ 持久化倍速恢复（§8.2）。
 * - `detachPlayer`：桥释放 → 意图观察停 → 会话停用 → `QueueManager.detachPlayer`
 *   （其内部采样末位置并立即落盘，对齐 service onTaskRemoved/onDestroy 语义）
 *   → `IosQueuePlayer.release`（摘 status 轮询/周期观测/通知观测）。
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
 * @param localCovers F3：已下载曲 `.cover` 工件索引——锁屏候选链本地 `file://`
 *   居首（对齐 android `MediaItemMapper`）；传 null → 仅远端 URL 候选。
 */
class IosPlaybackHost(
    private val queueManager: QueueManager,
    private val settings: SettingsRepository,
    private val scope: CoroutineScope,
    serverUrlProvider: ServerUrlProvider? = null,
    artworkLoader: (suspend (url: String) -> ByteArray?)? = null,
    localCovers: DownloadedCoverIndex? = null,
    private val onDetach: () -> Unit = {},
) {
    private val audioSessionCenter = IosAudioSessionCenter(queueManager)
    private val lockScreenBridge = IosLockScreenBridge(
        queueManager = queueManager,
        serverUrlProvider = serverUrlProvider,
        artworkLoader = artworkLoader ?: { null },
        localCovers = localCovers,
        scope = scope,
    )

    /** 当前挂接的播放器（detach 后为 null） */
    var player: QueuePlayer? = null
        private set

    /** 播放意图→会话激活的观察任务（attach 期存活，detach 取消） */
    private var sessionActivationJob: Job? = null

    /** 有效音量持续同步任务（attach 期存活，detach 取消——覆盖未写键 chrome 切换） */
    private var volumeSyncJob: Job? = null

    /** 快照与倍速恢复任务（attach 期存活，detach 取消） */
    private var restoreJob: Job? = null

    /**
     * `service.onCreate` 等价。幂等面：重复 attach 时 `QueueManager.attachPlayer`
     * 按现有 state 续播/保持暂停，`restoreSnapshot` 活队列优先短路（QM.kt:780）
     * ——宿主重建播放器后直调即可。
     *
     * `this.player` 登记放在挂接链**末尾**：中途任一步失败时 `player` 保持
     * null，`PlaybackController.ensurePlayerAttached`（`host.player !== player`
     * 守卫）下条命令自然重试——若先登记再失败，守卫短路会让锁屏桥/会话
     * 观察永久缺席（原缺陷）。
     */
    fun attachPlayer(player: QueuePlayer) {
        // detach→release 过的 IosQueuePlayer 观测链（status 轮询/periodic
        // observer）已停——attach 回放队列前先复活（幂等，未 release 零成本）
        (player as? IosQueuePlayer)?.reviveAfterRelease()
        queueManager.attachPlayer(player)
        lockScreenBridge.attach(player)
        // AVAudioSession 不在 attach 即激活——冷启 setActive(true) 会抢占其他
        // app 音频。等价 android ExoPlayer `handleAudioFocus` 口径（仅
        // playWhenReady 时请求焦点）：观察 `playback.playWhenReady` 播放意图
        // 流，首个 true 边沿激活（activate 幂等——active 早退；其失败路径不置
        // active，后续 true 值自然重试）。锁屏命令注册与会话激活解耦无害
        //（MPRemoteCommandCenter 本就可先注册）。
        sessionActivationJob?.cancel()
        sessionActivationJob = scope.launch(Dispatchers.Main) {
            queueManager.playback.collect { p ->
                if (p.playWhenReady) audioSessionCenter.activate()
            }
        }
        volumeSyncJob?.cancel()
        volumeSyncJob = scope.launch(Dispatchers.Main) {
            queueManager.observeSettingsVolume { error ->
                platformLogWarn(TAG, "音量同步失败", error)
            }
        }
        restoreJob?.cancel()
        restoreJob = scope.launch(Dispatchers.Main) {
            // 快照恢复在 attachPlayer 之后；恢复后不自动播（§9.6，Finamp 语义）
            runCatching { queueManager.restoreSnapshot() }
                .onFailure { platformLogWarn(TAG, "队列快照恢复失败", it) }
            // §8.2 倍速持久化恢复（仅倍速仍为默认 1.0f 时补齐，不覆写用户已调倍速）
            runCatching {
                if (queueManager.playback.value.speed == 1.0f) {
                    queueManager.setSpeed(settings.playbackSpeed.first())
                }
            }.onFailure { platformLogWarn(TAG, "倍速恢复失败", it) }
        }
        // 登记收尾：全链挂接落定才可见——上方任一步抛错则保持 null 待重试
        this.player = player
    }

    /** `service.onDestroy` 等价：桥/会话先撤，`detachPlayer` 内 QM 落末位置快照。 */
    fun detachPlayer() {
        restoreJob?.cancel()
        restoreJob = null
        onDetach()
        lockScreenBridge.release()
        volumeSyncJob?.cancel()
        volumeSyncJob = null
        sessionActivationJob?.cancel()
        sessionActivationJob = null
        audioSessionCenter.deactivate()
        queueManager.detachPlayer()
        // `QueuePlayer` 接口面无 release 口——`IosQueuePlayer.release` 摘
        // AVPlayer status 轮询 + periodic observer + item 通知观测；
        // 非 IosQueuePlayer 实现视为无资源面可摘，跳过（登记：接口无 release）。
        // release 非不可逆：再 attach 同实例时由 `reviveAfterRelease` 复活观测链。
        (player as? IosQueuePlayer)?.release()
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
         * F3：`file:` URI（本地 `.cover` 工件）分流 [localFileBytes] 直读——
         * Ktor client 无 file: 协议面，硬塞只会落空。
         */
        fun ktorArtworkLoader(client: HttpClient): suspend (String) -> ByteArray? =
            { url ->
                if (url.startsWith("file:")) {
                    localFileBytes(url)
                } else {
                    runCatching { client.get(url).bodyAsBytes() }.getOrNull()
                }
            }

        /**
         * `file://` URI → 全量字节（本地 `.cover` 工件直读链，F3）：
         * NSURL 解 `%XX`/fileURL 门后走 okio `FileSystem`——与 PlatformFile
         * iOS 工件读取同栈（K/N NSData 工厂面无 `dataWithContentsOfURL`）。
         */
        @OptIn(ExperimentalForeignApi::class)
        private fun localFileBytes(uri: String): ByteArray? = runCatching {
            val nsUrl = NSURL.URLWithString(uri) ?: return null
            if (!nsUrl.fileURL) return null   // 非 file: 不当路径读（防御）
            val path = nsUrl.path ?: return null
            FileSystem.SYSTEM.read(path.toPath()) { readByteArray() }
        }.getOrNull()
    }
}
