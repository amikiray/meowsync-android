package io.github.aimkiray.meowsync.core.playback

import io.github.aimkiray.meowsync.core.data.ConnectivityObserver
import io.github.aimkiray.meowsync.core.download.DownloadedCoverIndex
import io.github.aimkiray.meowsync.core.model.Track
import io.github.aimkiray.meowsync.core.network.MusicRepository
import io.github.aimkiray.meowsync.core.util.NETEASE_ID_RE
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/**
 * §12.9 在播曲封面元数据水合（iOS 在播曲封面丢失实报根因修复，2026-04）。
 *
 * 缺陷链：`QueueSource.history`/队列快照条目按 Web `slimTrack` 语义可缺
 * `al`/`picUrl`；本端源（下载列表 `trackRegistry` 冷启动未命中 →
 * `stubTrack()`）只保 id/name/ar/dt——两端进队后 `coverUrls` 恒空 →
 * Player 大封面/MiniPlayer 40dp/锁屏 artwork 全占位，且 `PlayHistoryWriter`
 * 会把裸条目回写 `doc:meowsync-play-history` 再污染回环（回播仍裸）。
 *
 * 本服务在在播曲层兜底：`queueState.current` 曲缺封面元数据且 `NETEASE_ID_RE`
 * 可寻址 → `song_detail` 拉全量 → 仅封面字段（al/album/picUrl）就地合并回
 * 队列项（`QueueManager.updateTrack`——fill-missing 纯元数据修订：按当前存储
 * 实例补缺不回退；player 槽位按 track.id 经 registry 重查，凭据读取即时吃新值，
 * 不下发 `setQueue` 不打断播放）。
 * 曲名/专辑文案随之自愈，历史 doc 由 `PlayHistoryWriter` 封面补记闸原位重写。
 * 锁屏/通知口径：iOS `IosLockScreenBridge` 按 (id, artworkUrl) 键控——封面
 * 到案在本曲播放期内自愈重载；Android `MediaItemMapper` 把封面烘焙进
 * MediaItem metadata（`replaceMediaItem` 有槽位重置风险不换发），通知图限
 * 下次播放/槽位重建自愈。
 *
 * 有界与幂等：
 * - 只水合 current（`tried` 语义 = in-flight 守卫 + 「服务端确证无封面」钉账：
 *   调用失败摘除——下一发射沿重试（`distinctUntilChanged` 键=(current.track,
 *   online)：换曲/当前曲实例更替/连网沿才重发，不动 current 的队列操作不重发，
 *   发射沿天然节流）；愈合摘除——同 id 曲再裸入队（历史 slim 回播/快照复水——
 *   实测序列：冷启快照先愈、历史回播再裸）仍可重试；仅「detail 空列/无本 id
 *   匹配/无封面增量」保留钉账——服务端稳态答案不烧重试）；
 * - `combine(isOnline)` 在线才发起——离线不烧尝试额，回网重发射自然重试；
 * - file_/yt_/qq_/bv_ 等非网易 id 与已带封面轨前置挡（`needsHydration`）。
 *
 * 挂接：Android `MeowSyncApp.onCreate` / iOS `startIosKoin` 各调一次 `start()`
 *（`PlayHistoryWriter.start` 同模式）。
 */
@OptIn(ExperimentalAtomicApi::class)
class PlayingTrackCoverHydrator(
    private val queueManager: QueueManager,
    private val music: MusicRepository,
    private val connectivity: ConnectivityObserver,
    private val appScope: CoroutineScope,
    private val localCovers: DownloadedCoverIndex,
) {
    // kotlin.concurrent.atomics —— java.util.concurrent.AtomicBoolean 公共对等型
    private val started = AtomicBoolean(false)

    /** in-flight + 「服务端确证无封面」钉账——失败/愈合摘除（口径见 KDoc） */
    private val tried = mutableSetOf<String>()

    /** 测试/排障钩子：留痕收集（生产空实现——Log 不进 core 层） */
    internal var log: (String) -> Unit = {}

    fun start() {
        if (!started.compareAndSet(false, true)) return
        appScope.launch {
            combine(
                queueManager.queueState,
                connectivity.isOnline,
            ) { q, online -> (q.current?.track to online) }
                .distinctUntilChanged()
                .collectLatest { (track, online) ->
                    // 离线不标 tried——回网重发射自然重试
                    if (track == null || !online || !needsHydration(track)) return@collectLatest
                    // S8：本地 .cover 工件在案（已下载曲）——渲染链走 file://，
                    // 不必烧远端 song_detail 水合；不计 tried，索引摘除/行离
                    // COMPLETED 后裸曲仍可补水
                    if (localCovers.coverUri(track.id) != null) return@collectLatest
                    if (!tried.add(track.id)) return@collectLatest
                    hydrate(track)
                }
        }
    }

    private suspend fun hydrate(track: Track) {
        val detail = try {
            music.songDetail(listOf(track.id)).firstOrNull { it.id == track.id }
        } catch (e: kotlinx.coroutines.CancellationException) {
            tried.remove(track.id)
            throw e
        } catch (e: Throwable) {
            log("hydrate ${track.id} failed: ${e.message}")
            tried.remove(track.id)
            return
        }
        if (detail == null) {
            // detail 空列/无本 id 匹配 = 服务端查无此曲（非传输失败）——与
            // 「确证无封面」同口径保留钉账，稳态答案不重试
            log("hydrate ${track.id} detail miss")
            return
        }
        val healed = mergeCover(track, detail)
        if (healed == null) {
            // detail 无封面增量 = 服务端确证无封面——保留钉账（稳态答案不重试）
            log("hydrate ${track.id} no cover delta")
            return
        }
        // 愈合摘除——同 id 曲再裸入队（历史 slim 回播/快照复水）仍可重试
        tried.remove(track.id)
        // 旁路修订异常不弄停 collect（钉账已摘——失败留给下一发射沿重试）
        try {
            queueManager.updateTrack(healed)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Throwable) {
            log("updateTrack ${track.id} failed: ${e.message}")
        }
    }

    internal companion object {

        /**
         * 需水合判据：网易可寻址 id + 远端封面两路皆缺（`picUrl`/`albumOrNull.picUrl`
         * ——与 `CoverThumbs.coverUrl` 消费口径同形）+ 无本地侧链封面
         *（`file.hasCover` 的曲目已走 `/downloads/...&kind=cover` 工件链）。
         */
        fun needsHydration(track: Track): Boolean =
            NETEASE_ID_RE.matches(track.id) &&
                track.picUrl == null &&
                track.albumOrNull?.picUrl == null &&
                track.file?.hasCover != true

        /**
         * 仅封面字段就地合并——detail 值只补缺不覆盖（调用方 Track 已带字段恒保）；
         * 合并后无增量（detail 也裸）→ null（免无意义 revision 扰动）。
         */
        fun mergeCover(track: Track, detail: Track): Track? {
            val healed = track.copy(
                al = track.al ?: detail.al,
                album = track.album ?: detail.album,
                picUrl = track.picUrl ?: detail.picUrl
                    ?: detail.albumOrNull?.picUrl,
            )
            return healed.takeIf { it != track }
        }
    }
}
