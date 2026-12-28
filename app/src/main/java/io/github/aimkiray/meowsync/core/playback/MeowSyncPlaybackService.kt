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
import io.github.aimkiray.meowsync.core.util.AppForegroundState
import io.github.aimkiray.meowsync.ui.nav.NavTrampolineActivity
import io.github.aimkiray.meowsync.ui.nav.PendingNavigation
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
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
    private val playbackController: PlaybackController by inject()
    private val playbackErrorHandler: PlaybackErrorHandler by inject()
    private val mediaItemMapper: MediaItemMapper by inject()
    private val settings: SettingsRepository by inject()
    private val foregroundState: AppForegroundState by inject()

    private var mediaSession: MediaSession? = null
    private var volumeSyncJob: Job? = null
    private var idleStopJob: Job? = null

    /** service 级主线程 scope——restore/倍速恢复须碰 player（应用 looper 约束） */
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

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

        /**
         * ENDED 回队首的 session 命令收口（路由判定见 `shouldRouteEndedPlay`）。
         * 媒体键/蓝牙/通知播放钮/外部 `MediaController` 的播放类命令不经 app
         * 命令路径（`QueuePlayer.play()`），由 session 直接派发到 `exoPlayer`——
         * media3 默认 `Util.handlePlayButtonAction` 在 ENDED 下
         * `seekToDefaultPosition()`+`play()` = 尾曲原地重播，与 app 内 B1
         * 「回队首」语义（`QueueManager.playOrRestartEnded`）分叉。命中时改路由
         * `queueManager.togglePlayPause()`（QM 真源全链：ENDED→`seekToIndex(0,0)`
         * →play，意图记账/镜像/防抖快照同源），并回非零 `SessionResult` 码抑制
         * 默认派发——media3 约定仅 `RESULT_SUCCESS`(0) 放行到 player；
         * `RESULT_INFO_SKIPPED` 是「已收跳过」的正向 info 码（非错误），
         * 控制器拿到的 `SessionResult` 即此码。非命中一律 `super` 默认派发
         *（PAUSED 续播、seek、stop 等不受影响）。
         *
         * 同形态收口通知/锁屏/蓝牙 AVRCP 跳曲：`COMMAND_SEEK_TO_NEXT`/
         * `COMMAND_SEEK_TO_PREVIOUS` 原生派发到 `exoPlayer.seekToNext()`/
         * `seekToPrevious()` 直走播放器——绕过 QueueManager，暂停态按下
         * 只换项不起播（原生不置播放意图），且 REPEAT_ALL 队尾回卷、
         * REPEAT_OFF 队尾/队首夹取等边界与 `QueueOps.skipTarget` 漂移。
         * 命中改路由 `queueManager.skipToNext()/skipToPrevious()`（suspend——
         * serviceScope 主线程派发，同 togglePlayPause 先例），B4 换项后
         * 恢复播放，边界由 `QueueOps.skipTarget` 统一裁决。严格相邻的
         * `*_MEDIA_ITEM` 变体与索引/定位 seek 命令不拦（判定见
         * `shouldRouteSkip`）；通知钮可用性（availableCommands）不变，
         * 仅改派发路由。
         */
        override fun onPlayerCommandRequest(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            playerCommand: Int,
        ): Int {
            if (shouldRouteEndedPlay(exoPlayer.playbackState, playerCommand)) {
                // 使用幂等的 play() 而非 togglePlayPause()，避免快速双击播放键二次触发立刻暂停
                serviceScope.launch { queueManager.play() }
                return SessionResult.RESULT_INFO_SKIPPED
            }
            if (shouldRouteSkip(playerCommand)) {
                serviceScope.launch {
                    when (playerCommand) {
                        Player.COMMAND_SEEK_TO_NEXT -> queueManager.skipToNext()
                        // 谓词保证仅 NEXT/PREVIOUS 至此
                        else -> queueManager.skipToPrevious()
                    }
                }
                return SessionResult.RESULT_INFO_SKIPPED
            }
            return super.onPlayerCommandRequest(session, controller, playerCommand)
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
            val savedSpeed = runCatching { settings.playbackSpeed.first() }.getOrNull()
            // 快照恢复在 attachPlayer 之后；不自动播（§9.6）
            runCatching { queueManager.restoreSnapshot() }
            // §8.2 playbackParameters.speed 持久化恢复（经 QueueManager 同步 UI 投影）
            if (savedSpeed != null && queueManager.playback.value.speed == 1.0f) {
                runCatching { queueManager.setSpeed(savedSpeed) }
            }
        }
        // player-media volume 持续同步——未写键时切换 Pixel↔iPod 立即更新活播放器与投影，
        // 且仅写 QueueManager/player 不反向持久化默认音量
        volumeSyncJob?.cancel()
        volumeSyncJob = serviceScope.launch {
            queueManager.observeSettingsVolume()
        }
        // 后台长时间暂停/结束自动收尾释放 ExoPlayer 与 MediaSession，避免空闲服务无限驻留
        idleStopJob?.cancel()
        idleStopJob = serviceScope.launch {
            combine(
                foregroundState.isForeground,
                queueManager.playback,
            ) { fg, p ->
                !fg && !p.playingIntent && !p.isPlaying
            }.distinctUntilChanged().collectLatest { idleInBackground ->
                if (!idleInBackground) return@collectLatest
                delay(IDLE_STOP_DELAY_MS)
                val state = exoPlayer.playbackState
                val stillPlaying = exoPlayer.playWhenReady &&
                    (state == Player.STATE_READY || state == Player.STATE_BUFFERING)
                if (!foregroundState.isForeground.value && !stillPlaying) {
                    runCatching { queueManager.persistSnapshot() }
                    playbackController.releaseForServiceStop()
                    pauseAllPlayersAndStopSelf()
                }
            }
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? =
        mediaSession

    override fun onTaskRemoved(rootIntent: Intent?) {
        serviceScope.launch { queueManager.persistSnapshot() }
        val state = exoPlayer.playbackState
        if (exoPlayer.playWhenReady && (state == Player.STATE_READY || state == Player.STATE_BUFFERING)) {
            // 仅真正播放中/缓冲中保活；STATE_ENDED/STATE_IDLE 下 playWhenReady 仍可能为 true，不得滞留僵尸服务
            return
        }
        // 先解除同进程 MediaController 绑定，否则 stopSelf() 无法进入 onDestroy()
        playbackController.releaseForServiceStop()
        // 交回基类默认：pauseAllPlayersAndStopSelf（清 playWhenReady + stopSelf + 通知账管）
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        idleStopJob?.cancel()
        idleStopJob = null
        volumeSyncJob?.cancel()
        volumeSyncJob = null
        playbackErrorHandler.reset()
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
        private const val IDLE_STOP_DELAY_MS = 10L * 60_000L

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

/**
 * B1 产品语义（非 media3 默认）——ENDED 态播放入口路由表：队尾播完后按任意
 * 播放入口 = 回队首重播整队（`QueueManager.togglePlayPause()` →
 * `playOrRestartEnded` → `seekToIndex(0,0)`），拦截 session 默认的
 * `seekToDefaultPosition` 尾曲重播。ENDED 仅队尾 REPEAT_OFF 可达，
 * REPEAT_ALL/ONE 下该态不出现，判定天然不误伤循环态。
 *
 * media3 1.8 `Player` 命令域**无独立 COMMAND_PLAY**——`play()`/`pause()`/
 * play-pause toggle（通知钮、媒体键 PLAY/PAUSE/PLAY_PAUSE、蓝牙 AVRCP、
 * 外部 `MediaController`）统一以 `COMMAND_PLAY_PAUSE` 入分发，回调粒度
 * 无法细分三者：ENDED 态按「重新开听」全收（该态下若来离散 pause 亦被按
 * 播放收——已知且接受的边角，占比可忽略）。
 *
 * 判序先 `STATE_ENDED` 再命令集——非 ENDED（含 PAUSED 正常续播）一律不拦。
 * 顶层纯函数化供 JVM 单测钉路由表：放 service companion 会连带类加载——
 * 其 `<clinit>` 触 `Bundle.EMPTY`，纯 JUnit（无 Robolectric mock）下即炸。
 */
internal fun shouldRouteEndedPlay(playbackState: Int, playerCommand: Int): Boolean =
    playbackState == Player.STATE_ENDED && playerCommand == Player.COMMAND_PLAY_PAUSE

/**
 * 通知/锁屏/蓝牙 AVRCP 跳曲命令的 QM 路由判定（B4/§9.4）——media3 原生
 * `COMMAND_SEEK_TO_NEXT`→`seekToNext()`、`COMMAND_SEEK_TO_PREVIOUS`→
 * `seekToPrevious()` 经 session 直派播放器，绕过 `QueueManager`：暂停态
 * 按下只换项不起播（原生不置播放意图），边界语义亦与
 * `QueueOps.skipTarget` 分叉。命中改路由 `queueManager.skipToNext()`/
 * `skipToPrevious()`（B4 用户显式跳曲：换项后恢复播放）——**状态无关**
 * 全拦截归 QM：播放/暂停/ENDED 及空队、REPEAT_OFF 队尾等边界均由
 * `skipTarget` 裁决，语义归一（iOS `IosLockScreenBridge` 同口径先例）。
 *
 * media3 1.8 `Player` seek 命令族核对（括号内为常量值）：
 * - `COMMAND_SEEK_TO_NEXT`(9)/`COMMAND_SEEK_TO_PREVIOUS`(7)：通知钮、
 *   AVRCP next/prev、`MediaController.seekToNext/Previous()` 的派发
 *   命令——语义对应 QM 逐位跳曲（wrap/边界归 `skipTarget`）→ 拦截；
 * - `COMMAND_SEEK_TO_NEXT_MEDIA_ITEM`(8)/`COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM`(6)
 *  （弃用别名 `*_WINDOW` 同值）：严格相邻项、不 wrap——与 `skipTarget`
 *   的 loop 回卷语义不等价 → 不拦；
 * - `COMMAND_SEEK_TO_MEDIA_ITEM`(10)/`COMMAND_SEEK_TO_DEFAULT_POSITION`(4)/
 *   `COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM`(5)/`COMMAND_SEEK_BACK`(11)/
 *   `COMMAND_SEEK_FORWARD`(12)：索引跳转/定位 seek，非逐位跳曲 → 不拦。
 *
 * 与 `shouldRouteEndedPlay` 命令集互斥（`COMMAND_PLAY_PAUSE` 不在本谓词
 * 命中集），回调内两判序任意。顶层纯函数化原因同上（JVM 单测钉路由表）。
 */
internal fun shouldRouteSkip(playerCommand: Int): Boolean =
    playerCommand == Player.COMMAND_SEEK_TO_NEXT ||
        playerCommand == Player.COMMAND_SEEK_TO_PREVIOUS
