package io.github.aimkiray.meowsync.core.data

import io.github.aimkiray.meowsync.core.download.TrackDownloadManager
import io.github.aimkiray.meowsync.core.util.platformLogWarn
import io.github.aimkiray.meowsync.core.lyrics.LyricsRepository
import io.github.aimkiray.meowsync.core.network.SessionManager
import io.github.aimkiray.meowsync.core.playback.QueueManager
import kotlin.coroutines.cancellation.CancellationException

/**
 * 换服迁移收口（INIT-FLOW-HARDENING 单元 A，S1/S2/S3 面）——
 * `OnboardingViewModel` 改地址分支调用：换址 `flip`（写 server_url +
 * `cookieJar.clear()`）与下述逐域清零在同一 `SyncRepository.syncMutex`
 * 临界区内执行，防旧服数据跨服裸奔（写污染新服 / 错接新服歌单 /
 * 复用过期凭据）。
 *
 * 线程约定：`migrate` 须在主线程上下文调用——`queueManager.clearAll()`
 * 内含 `QueuePlayer` 主线程（应用 looper）约定的 player stop/clear。
 *
 * 清除面（按序）：
 * 1. `download_token` 置空——S1-1 部署写密钥属旧部署，不得发往新服
 * 2. `qq_logged_in` 落 false——服务端凭据态缓存
 * 3. 同步域四表全清（含 dirty 行与未推墓碑——区别于 reset 自愈的
 *    `clearPristine` 保脏口径）——S1-2 旧水位/墓碑/`lib:index` 留存会
 *    在换址后首趟 push 写污染新服
 * 4. `queue_snapshot` 表 + `QueueManager.clearAll()`——S3-2/S3-5
 *    （clearAll 的防抖落盘会补写一份空队列快照，恢复语义不变；
 *    TrackRegistry 随队列清空）
 * 5. `TrackDownloadManager.purgeForServerSwitch()`——S2-3
 * 6. `LyricsRepository.clearSessionCaches()`——S3-4
 * 7. `SessionManager.resetToUnknown()`——S3-3
 *
 * 容错取舍：**逐项 best-effort**——单项失败记 Log.w 后继续推进。
 * 换址导航必然发生，一项迁移卡住不应把用户钉死在旧域；残留项由各域
 * 自愈路径（sync reset、下载 reap、session 探针）兜底。
 * `CancellationException` 不吞——协程取消语义不可破坏。
 */
class ServerSwitchJanitor(
    private val settings: SettingsRepository,
    private val syncRepository: SyncRepository,
    private val syncedPlaylistDao: SyncedPlaylistDao,
    private val syncedKvDao: SyncedKvDao,
    private val playlistTombstoneDao: PlaylistTombstoneDao,
    private val syncMetaDao: SyncMetaDao,
    private val queueSnapshotDao: QueueSnapshotDao,
    private val queueManager: QueueManager,
    private val downloadManager: TrackDownloadManager,
    private val lyricsRepository: LyricsRepository,
    private val sessionManager: SessionManager,
) {

    /** 测试钩子：失败项日志（prod 落 logcat/平台日志口；单测替换收集断言） */
    internal var warnLog: (String, Throwable) -> Unit = { msg, e ->
        runCatching { platformLogWarn(TAG, msg, e) }
    }

    /**
     * 全量迁移——`SyncRepository.syncMutex` 临界区内顺序执行（与在途
     * pull/push 互斥，否则换址瞬间的 sync push 仍会把旧墓碑打上 B 服）。
     *
     * 顺序不变量：**获锁 → 翻址 → 清域 → 释锁**。`flip`（写 server_url SP +
     * 清会话凭据）在锁内最先执行，且不做 best-effort 包裹——翻址异常直接
     * 上抛，由调用方错误分支收口（不进入清域步、不导航）。两个方向都不可
     * 换位：
     * - migrate-then-flip：清域后释锁再翻址，[释锁→翻址] 窗口会放进一趟
     *   指向旧服的 pull，把旧行灌回刚清干净的表；
     * - flip-then-lock（锁外先翻址）：`setServerUrl` 的 SP 提交即刻对拦截器
     *   可见，[翻址→获锁] 窗口内在途 sync 的下一发 push 会带旧墓碑/
     *   dirty lib:index/旧 token 打向新服。
     *
     * DB 操作多为顺序执行——换址是低频操作，并发收益不值得引入复杂度。
     */
    suspend fun migrate(flip: suspend () -> Unit) = syncRepository.withSyncLock {
        flip()
        step("downloadToken") { settings.setDownloadToken(null) }
        step("qqLoggedIn") { settings.setQqLoggedIn(false) }
        step("synced_playlist") { syncedPlaylistDao.clear() }
        step("synced_kv") { syncedKvDao.clear() }
        step("playlist_tombstone") { playlistTombstoneDao.clear() }
        step("sync_meta") { syncMetaDao.clear() }
        step("queue_snapshot") { queueSnapshotDao.clear() }
        step("queue.clearAll") { queueManager.clearAll() }
        step("downloads.purge") { downloadManager.purgeForServerSwitch() }
        step("lyrics.caches") { lyricsRepository.clearSessionCaches() }
        step("session.reset") { sessionManager.resetToUnknown() }
    }

    private suspend fun step(name: String, block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e    // 协程取消不吞——与全仓 runCatching 约定一致
        } catch (e: Throwable) {
            warnLog("server-switch migrate step failed: $name", e)
        }
    }

    private companion object { const val TAG = "ServerSwitchJanitor" }
}
