package io.github.aimkiray.meowsync.core.playback

import androidx.media3.common.Player
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `shouldRouteEndedPlay`/`shouldRouteSkip`（MeowSyncPlaybackService.kt 顶层
 * 函数）路由表钉死——session 命令路径的 ENDED→队首语义（B1）：媒体键/蓝牙/
 * 通知播放钮等外部播放入口在 ENDED 态改路由 `QueueManager.togglePlayPause()`
 * 回队首重播；通知/锁屏/蓝牙 AVRCP 的 `COMMAND_SEEK_TO_NEXT`/
 * `COMMAND_SEEK_TO_PREVIOUS` 改路由 `QueueManager.skipToNext()/skipToPrevious()`
 *（B4 换项后恢复播放，边界归 `QueueOps.skipTarget`），其余态/命令交
 * media3 默认派发。
 *
 * 纯 JUnit 可跑：`Player` 常量为编译期 int（内联），不触 android 运行时。
 * 若该判定将来挪回 `MeowSyncPlaybackService` companion，本测试须改上
 * Robolectric——service `<clinit>` 的 `SESSION_COMMAND_LOOP_TOGGLE` 触
 * `Bundle.EMPTY`，纯 JUnit 下未 mock 即炸。
 */
class EndedPlayRoutingTest {

    @Test
    fun `ENDED + COMMAND_PLAY_PAUSE 命中改路由`() {
        // media3 1.8 无独立 COMMAND_PLAY——play/pause/toggle 同为此命令
        assertTrue(shouldRouteEndedPlay(Player.STATE_ENDED, Player.COMMAND_PLAY_PAUSE))
    }

    @Test
    fun `非 ENDED 态播放命令不拦`() {
        // PAUSED 续播/播放中暂停/缓冲/空 idle 的正常命令仍走默认派发
        for (state in listOf(
            Player.STATE_IDLE,
            Player.STATE_BUFFERING,
            Player.STATE_READY,
        )) {
            assertFalse(
                "state=$state 下 COMMAND_PLAY_PAUSE 不应命中",
                shouldRouteEndedPlay(state, Player.COMMAND_PLAY_PAUSE),
            )
        }
    }

    @Test
    fun `ENDED 态非播放命令不拦`() {
        // STOP/seek/prepare/repeat 等其余命令在 ENDED 下仍走默认派发
        //（SEEK_TO_NEXT/PREVIOUS 另由 shouldRouteSkip 收口——两谓词命令集互斥，
        // 此处钉 ended 谓词不误吞跳曲命令）
        for (command in listOf(
            Player.COMMAND_STOP,
            Player.COMMAND_PREPARE,
            Player.COMMAND_SEEK_TO_NEXT,
            Player.COMMAND_SEEK_TO_PREVIOUS,
            Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
            Player.COMMAND_SET_REPEAT_MODE,
        )) {
            assertFalse(
                "ENDED 下 command=$command 不应命中",
                shouldRouteEndedPlay(Player.STATE_ENDED, command),
            )
        }
    }

    // ── shouldRouteSkip：通知/锁屏/AVRCP 跳曲 → QM 收口 ──

    @Test
    fun `COMMAND_SEEK_TO_NEXT 命中改路由 skipToNext`() {
        // 通知钮/锁屏/蓝牙 AVRCP next、MediaController.seekToNext() 的派发命令
        assertTrue(shouldRouteSkip(Player.COMMAND_SEEK_TO_NEXT))
    }

    @Test
    fun `COMMAND_SEEK_TO_PREVIOUS 命中改路由 skipToPrevious`() {
        assertTrue(shouldRouteSkip(Player.COMMAND_SEEK_TO_PREVIOUS))
    }

    @Test
    fun `seek 命令族非逐位跳曲变体不拦`() {
        for (command in listOf(
            // 严格相邻项不 wrap——与 skipTarget 的 loop 回卷语义不等价
            Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
            Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
            // 索引跳转（seekTo(index)）非逐位跳曲
            Player.COMMAND_SEEK_TO_MEDIA_ITEM,
            // 定位 seek / 曲内 seek / 快进快退——非换项
            Player.COMMAND_SEEK_TO_DEFAULT_POSITION,
            Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
            Player.COMMAND_SEEK_BACK,
            Player.COMMAND_SEEK_FORWARD,
        )) {
            assertFalse(
                "command=$command 不应命中跳曲路由",
                shouldRouteSkip(command),
            )
        }
    }

    @Test
    fun `非跳曲命令不拦且与 ended 谓词互斥`() {
        // PLAY_PAUSE 是 ended 谓词唯一命中命令——此处钉死不进跳曲路由，
        // 其余播放控制命令同样交 media3 默认派发
        for (command in listOf(
            Player.COMMAND_PLAY_PAUSE,
            Player.COMMAND_STOP,
            Player.COMMAND_PREPARE,
            Player.COMMAND_SET_REPEAT_MODE,
            Player.COMMAND_SET_SHUFFLE_MODE,
        )) {
            assertFalse(
                "command=$command 不应命中跳曲路由",
                shouldRouteSkip(command),
            )
        }
    }
}
