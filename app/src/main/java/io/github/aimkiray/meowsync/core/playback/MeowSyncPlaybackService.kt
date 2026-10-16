package io.github.aimkiray.meowsync.core.playback

import android.app.PendingIntent
import android.content.Intent
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import io.github.aimkiray.meowsync.R
import io.github.aimkiray.meowsync.core.data.SettingsRepository
import io.github.aimkiray.meowsync.core.download.DownloadNotifier
import io.github.aimkiray.meowsync.ui.nav.NavTrampolineActivity
import io.github.aimkiray.meowsync.ui.nav.PendingNavigation
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.koin.android.ext.android.inject

/**
 * §8.1–8.4 播放前台服务：`MediaSessionService` + ExoPlayer。
 * - `ExoPlayer` 在 `onCreate` 由注入工厂创建、`onDestroy` 释放；`QueueManager`
 *   是应用级 `@Singleton`，Service 只是其生命周期宿主（§3.7）。
 * - 媒体通知由 `DefaultMediaNotificationProvider` 自动托管（channel `meowsync_playback`）。
 * - `onTaskRemoved`：未播放划卡收服务；播放中保留（FGS `mediaPlayback` 系统托管）。
 * - 冷启：`attachPlayer` → `restoreSnapshot`（恢复后不自动播，§9.6）+ 持久化倍速恢复（§8.2）。
 */
class MeowSyncPlaybackService : MediaSessionService() {

    // `by inject()` 惰性解析——首访问即 onCreate（Koin 图已由 MeowSyncApp 建好）；
    // exoPlayer 是 factory 定义，每次注入新建实例，同原 unscoped 口径
    private val exoPlayer: ExoPlayer by inject()
    private val queueManager: QueueManager by inject()
    private val playbackErrorHandler: PlaybackErrorHandler by inject()
    private val mediaItemMapper: MediaItemMapper by inject()
    private val settings: SettingsRepository by inject()

    private var mediaSession: MediaSession? = null

    /** service 级主线程 scope——restore/倍速恢复须碰 player（应用 looper 约束） */
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    @OptIn(UnstableApi::class)    // DefaultMediaNotificationProvider/setSmallIcon 为 unstable
    override fun onCreate() {
        super.onCreate()
        setMediaNotificationProvider(
            androidx.media3.session.DefaultMediaNotificationProvider.Builder(this)
                .setChannelId(NOTIFICATION_CHANNEL_ID)
                .setChannelName(R.string.app_name)
                .build()
                .apply { setSmallIcon(R.drawable.ic_launcher_foreground) },
        )
        val session = MediaSession.Builder(this, exoPlayer)
            .setId(SESSION_ID)
            // 通知体点击 → NavTrampolineActivity 收口 → MainActivity(player 起步路由)，
            // 与 §11.2 下载通知同约定（D-10 round-3：media3 强制 activity 型 PI——
            // Api31.isActivity checkArgument，broadcast PI 在 Builder 直接崩溃；
            // HyperOS 存活态直达 MainActivity 的 PI 又被 delivered-to-top 吞掉，
            // 透明 Activity 跳板是唯一合规可达路径）
            .setSessionActivity(
                PendingIntent.getActivity(
                    this,
                    REQUEST_CODE_SESSION_ACTIVITY,
                    Intent(this, NavTrampolineActivity::class.java)
                        .setAction(DownloadNotifier.ACTION_NAVIGATE)
                        .putExtra(DownloadNotifier.EXTRA_NAVIGATE_TO, PendingNavigation.ROUTE_PLAYER)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                ),
            )
            .build()
        mediaSession = session
        exoPlayer.addListener(playbackErrorHandler)
        queueManager.attachPlayer(ExoQueuePlayer(exoPlayer, mediaItemMapper))
        serviceScope.launch {
            // 快照恢复在 attachPlayer 之后；不自动播（§9.6）
            runCatching { queueManager.restoreSnapshot() }
            // §8.2 playbackParameters.speed 持久化恢复
            runCatching { exoPlayer.setPlaybackSpeed(settings.playbackSpeed.first()) }
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? =
        mediaSession

    override fun onTaskRemoved(rootIntent: Intent?) {
        serviceScope.launch { queueManager.persistSnapshot() }
        if (exoPlayer.playWhenReady) {
            // 播放中（含缓冲意图）：FGS 由系统托管，保活。基类以 isPlaying 判定——
            // 缓冲中 isPlaying=false 会误停，故保活条件用 playWhenReady。
            return
        }
        // 交回基类默认：pauseAllPlayersAndStopSelf（清 playWhenReady + stopSelf + 通知账管）
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        queueManager.detachPlayer()
        mediaSession?.release()
        mediaSession = null
        exoPlayer.removeListener(playbackErrorHandler)
        exoPlayer.release()
        serviceScope.cancel()
        super.onDestroy()
    }

    companion object {
        const val SESSION_ID = "meowsync-main"
        const val NOTIFICATION_CHANNEL_ID = "meowsync_playback"

        // 通知体落地路由值 `navigate_to=player` 单源已上 commonMain
        // `PendingNavigation.ROUTE_PLAYER`（spec §5.3 常量解耦），此处直引。

        // 须与 DownloadNotifier 的 0 不同：PendingIntent 等价判定不含 extras，
        // 同 requestCode + FLAG_UPDATE_CURRENT 会覆写下载通知的 intent extras
        private const val REQUEST_CODE_SESSION_ACTIVITY = 1
    }
}
