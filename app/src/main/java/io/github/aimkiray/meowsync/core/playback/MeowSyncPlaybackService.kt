package io.github.aimkiray.meowsync.core.playback

import android.app.PendingIntent
import android.content.Intent
import android.os.Bundle
import androidx.annotation.OptIn
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.CommandButton
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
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
// DefaultMediaNotificationProvider/CommandButton/AcceptedResultBuilder 等
// 多处 unstable 面散见于 callback/listener/方法体——类级一次 OptIn
@OptIn(UnstableApi::class)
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

    /**
     * B3 通知循环钮：`CommandButton(sessionCommand)` 进
     * `mediaButtonPreferences`，按压经 `onCustomCommand` 路由
     * `queueManager.toggleLoopMode()`——真源口径与 UI 循环钮一致（镜像更新、
     * 偏好写穿、`player.repeatMode` 重断言全走 QM 既有链路，零镜像漂移）。
     * 不用 `setPlayerCommand(COMMAND_SET_REPEAT_MODE)`：media3 1.8 的
     * `DefaultActionFactory.toKeyCode` 无 repeat 键码映射，该裸命令在
     * app 侧通知按下是哑钮（session 命令则无此坑）。
     * API33+ SystemUI 另有平台 `ACTION_SET_REPEAT_MODE` 自动渲染的系统循环钮
     *（media3 以 `COMMAND_SET_REPEAT_MODE` 可用性自动映射，零代码），其直写
     * `player.setRepeatMode` 经 `ExoQueuePlayer.onRepeatModeChanged` →
     * `QueuePlayerListener.onRepeatModeChanged` 回写 QM 镜像——两路同源收口。
     */
    private val sessionCallback = object : MediaSession.Callback {
        override fun onConnect(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
        ): MediaSession.ConnectionResult =
            MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                .setAvailableSessionCommands(
                    MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS.buildUpon()
                        .add(SESSION_COMMAND_LOOP_TOGGLE)
                        .build(),
                )
                .build()

        override fun onPostConnect(session: MediaSession, controller: MediaSession.ControllerInfo) {
            // 按 DefaultMediaNotificationProvider 文档补发——晚于
            // setMediaButtonPreferences 连接的控制器（SystemUI/通知内部
            // controller）也需可用命令注册，否则钮被渲染成 disabled
            session.setAvailableCommands(
                controller,
                MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS.buildUpon()
                    .add(SESSION_COMMAND_LOOP_TOGGLE)
                    .build(),
                MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS,
            )
        }

        override fun onCustomCommand(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            customCommand: SessionCommand,
            args: Bundle,
        ): ListenableFuture<SessionResult> {
            if (customCommand.customAction == ACTION_TOGGLE_LOOP_MODE) {
                // QM 公开 API 须主线程进入——serviceScope 即 Main
                serviceScope.launch { queueManager.toggleLoopMode() }
                return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
            }
            return super.onCustomCommand(session, controller, customCommand, args)
        }
    }

    /** 通知循环钮图标跟随 repeatMode 现状（OFF/ALL/ONE 三态） */
    private val repeatIconSyncListener = object : Player.Listener {
        override fun onRepeatModeChanged(repeatMode: Int) = updateMediaButtonPreferences()
    }

    private fun updateMediaButtonPreferences() {
        mediaSession?.setMediaButtonPreferences(
            listOf(
                CommandButton.Builder(iconForRepeatMode(exoPlayer.repeatMode))
                    .setSessionCommand(SESSION_COMMAND_LOOP_TOGGLE)
                    .setDisplayName(getString(R.string.loop_mode_toggle))
                    .setSlots(CommandButton.SLOT_FORWARD_SECONDARY)
                    .build(),
            ),
        )
    }

    private fun iconForRepeatMode(mode: Int): Int = when (mode) {
        Player.REPEAT_MODE_ALL -> CommandButton.ICON_REPEAT_ALL
        Player.REPEAT_MODE_ONE -> CommandButton.ICON_REPEAT_ONE
        else -> CommandButton.ICON_REPEAT_OFF
    }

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
            .setCallback(sessionCallback)
            .build()
        mediaSession = session
        updateMediaButtonPreferences()
        // repeatMode 边沿 → 通知循环钮图标换档（PlayerInfo 变更联动通知重建重读 prefs）
        exoPlayer.addListener(repeatIconSyncListener)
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
        exoPlayer.removeListener(repeatIconSyncListener)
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

        // B3 通知循环钮的 session 命令动作——CommandButton.sessionCommand 与
        // onCustomCommand 判据共用此串
        private const val ACTION_TOGGLE_LOOP_MODE =
            "io.github.aimkiray.meowsync.action.TOGGLE_LOOP_MODE"
        private val SESSION_COMMAND_LOOP_TOGGLE =
            SessionCommand(ACTION_TOGGLE_LOOP_MODE, Bundle.EMPTY)
    }
}
