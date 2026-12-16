package io.github.aimkiray.meowsync.core.data

import io.github.aimkiray.meowsync.core.download.TrackDownloadManager
import io.github.aimkiray.meowsync.core.util.platformLogWarn
import io.github.aimkiray.meowsync.core.lyrics.LyricsRepository
import io.github.aimkiray.meowsync.core.network.SessionManager
import io.github.aimkiray.meowsync.core.playback.QueueManager
import kotlin.coroutines.cancellation.CancellationException

/** Clears the existing server-scoped data. Playback cleanup requires the main dispatcher. */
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

    internal suspend fun setSyncReady(ready: Boolean) =
        syncRepository.withSyncLock(cancelBackground = !ready) {
            syncRepository.setServerReadyLocked(ready)
        }

    suspend fun migrate(
        mark: suspend () -> Unit = {},
        complete: suspend () -> Unit = {},
        flip: suspend () -> Unit,
    ) = syncRepository.withSyncLock(cancelBackground = true) {
        downloadManager.withServerSwitchBarrier { purge ->
            syncRepository.setServerReadyLocked(false)
            mark()
            step("downloadToken") { settings.clearDownloadTokenForServerSwitch() }
            // Download workers are not protected by syncMutex and must stop on the old base.
            purge()
            flip()
            step("qqLoggedIn") { settings.setQqLoggedIn(false) }
            step("synced_playlist") { syncedPlaylistDao.clear() }
            step("synced_kv") { syncedKvDao.clear() }
            step("playlist_tombstone") { playlistTombstoneDao.clear() }
            step("sync_meta") { syncMetaDao.clear() }
            step("queue_snapshot") { queueSnapshotDao.clear() }
            step("queue.clearAll") { queueManager.clearAll() }
            step("lyrics.caches") { lyricsRepository.clearSessionCaches() }
            step("session.reset") { sessionManager.resetToUnknown() }
            complete()
            syncRepository.setServerReadyLocked(true)
        }
    }

    private suspend fun step(name: String, block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e    // 协程取消不吞——与全仓 runCatching 约定一致
        } catch (e: Exception) {
            warnLog("server-switch migrate step failed: $name", e)
            throw e
        }
    }

    private companion object { const val TAG = "ServerSwitchJanitor" }
}
