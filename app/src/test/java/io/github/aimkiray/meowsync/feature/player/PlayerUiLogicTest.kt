package io.github.aimkiray.meowsync.feature.player

import io.github.aimkiray.meowsync.core.data.DownloadState
import io.github.aimkiray.meowsync.core.lyrics.LyricLine
import io.github.aimkiray.meowsync.core.playback.PlaybackUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * U6 纯逻辑测试：进度/时长格式化、歌词高亮行（§13.4 `lastIndexWhere` 口径）、
 * 队列拖拽落点（§9.4 moveInBounds 夹取域）、offset 展示——全部 JVM 直测。
 */
class PlayerUiLogicTest {

    // ── formatDurationMs ──

    @Test
    fun `formatDurationMs - 常规分秒`() {
        assertEquals("0:00", formatDurationMs(0))
        assertEquals("0:59", formatDurationMs(59_000))
        assertEquals("1:01", formatDurationMs(61_000))
        assertEquals("3:04", formatDurationMs(184_320))
        assertEquals("1:01:01", formatDurationMs(3_661_000))
    }

    @Test
    fun `formatDurationMs - 负值与毫秒截断`() {
        assertEquals("0:00", formatDurationMs(-5_000))
        assertEquals("0:00", formatDurationMs(999))      // 999ms → 0:00（向下取整）
    }

    // ── progressFraction ──

    @Test
    fun `progressFraction - 边界与夹取`() {
        assertEquals(0f, progressFraction(0, 0), 1e-6f)
        assertEquals(0f, progressFraction(1_000, 0), 1e-6f)     // duration 未知 → 0
        assertEquals(0.5f, progressFraction(500, 1_000), 1e-6f)
        assertEquals(1f, progressFraction(2_000, 1_000), 1e-6f) // 越界夹取
    }

    // ── speedLabel / qualityLabel ──

    @Test
    fun `speedLabel - 档位文案`() {
        assertEquals("1.0x", speedLabel(1.0f))
        assertEquals("0.5x", speedLabel(0.5f))
        assertEquals("1.25x", speedLabel(1.25f))
        assertEquals("3.0x", speedLabel(3.0f))
    }

    @Test
    fun `qualityLabel - 映射`() {
        assertEquals("HQ", qualityLabel(320_000))
        assertEquals("SQ", qualityLabel(192_000))
        assertEquals("128k", qualityLabel(128_000))
    }

    // ── 下载按钮态 ──

    @Test
    fun `download 状态判定`() {
        assertTrue(isDownloaded(DownloadState.COMPLETED))
        assertFalse(isDownloaded(DownloadState.RUNNING))
        assertTrue(isDownloading(DownloadState.QUEUED))
        assertTrue(isDownloading(DownloadState.RUNNING))
        assertFalse(isDownloading(DownloadState.FAILED))
        assertFalse(isDownloading(null))
    }

    // ── currentLyricIndex（§13.4 高亮行）──

    private fun lyric(vararg timesSec: Long): List<LyricLine> =
        timesSec.map { LyricLine(timeMs = it * 1000, text = "l$it") }

    @Test
    fun `currentLyricIndex - 命中与间奏`() {
        val lines = lyric(1, 3, 5)
        assertEquals(-1, currentLyricIndex(lines, 500, 0))        // 首行前的间奏
        assertEquals(0, currentLyricIndex(lines, 1_000, 0))       // 恰命中行首
        assertEquals(0, currentLyricIndex(lines, 2_999, 0))
        assertEquals(2, currentLyricIndex(lines, 9_999, 0))       // 末行后
    }

    @Test
    fun `currentLyricIndex - offset 正提前语义（displayTime = pos + offset）`() {
        val lines = lyric(1, 3, 5)
        assertEquals(-1, currentLyricIndex(lines, 400, 0))
        assertEquals(0, currentLyricIndex(lines, 400, 600))       // +0.6s 提前高亮
        assertEquals(1, currentLyricIndex(lines, 2_500, 500))     // 2500+500=3000 → 行2
        assertEquals(0, currentLyricIndex(lines, 3_000, -500))    // 负偏移延后
    }

    @Test
    fun `currentLyricIndex - timeMs=-1 哨兵行不参与高亮`() {
        val plain = listOf(LyricLine(-1, "静态词1"), LyricLine(-1, "静态词2"))
        assertEquals(-1, currentLyricIndex(plain, 0, 0))
        assertEquals(-1, currentLyricIndex(plain, 60_000, 0))
    }

    // ── formatOffsetMs ──

    @Test
    fun `formatOffsetMs - 步进与符号`() {
        assertEquals("+0.0s", formatOffsetMs(0))
        assertEquals("+0.5s", formatOffsetMs(500))
        assertEquals("-1.5s", formatOffsetMs(-1_500))
        assertEquals("+3.0s", formatOffsetMs(3_000))
    }

    // ── dragTargetIndex / neighborDisplacement（§9.4 合法域夹取）──

    @Test
    fun `dragTargetIndex - 半行舍入与边界夹取`() {
        // 行高 60px：+90px=1.5 行 → 四舍五入 +2 行；+30px 半行 → +1；29px → 0
        assertEquals(4, dragTargetIndex(startIndex = 2, offsetYPx = 90f, rowHeightPx = 60f, minIndex = 1, maxIndex = 9))
        assertEquals(3, dragTargetIndex(2, 30f, 60f, 1, 9))
        assertEquals(2, dragTargetIndex(2, 29f, 60f, 1, 9))
        // previous/current 禁拖：minIndex=currentIndex+1 夹取下界
        assertEquals(1, dragTargetIndex(2, -500f, 60f, 1, 9))
        // 队尾夹取上界
        assertEquals(9, dragTargetIndex(2, 500f, 60f, 1, 9))
    }

    @Test
    fun `neighborDisplacement - 区间让位`() {
        // from=2 → to=5：下标 3,4,5 上移一行；1/6 不动
        assertEquals(-60f, neighborDisplacement(3, from = 2, to = 5, rowHeightPx = 60f), 1e-6f)
        assertEquals(-60f, neighborDisplacement(5, 2, 5, 60f), 1e-6f)
        assertEquals(0f, neighborDisplacement(2, 2, 5, 60f), 1e-6f)      // 被拖行自身不让位
        assertEquals(0f, neighborDisplacement(6, 2, 5, 60f), 1e-6f)
        // 反向 from=5 → to=2：下标 2,3,4 下移一行
        assertEquals(60f, neighborDisplacement(2, 5, 2, 60f), 1e-6f)
        assertEquals(60f, neighborDisplacement(4, 5, 2, 60f), 1e-6f)
        assertEquals(0f, neighborDisplacement(5, 5, 2, 60f), 1e-6f)
        // 未在拖（from/to = -1）→ 全体不动
        assertEquals(0f, neighborDisplacement(3, -1, -1, 60f), 1e-6f)
    }

    // ── QueueDragState 结算 ──

    @Test
    fun `QueueDragState - finish 返回 from-to 且原地或取消不触发`() {
        val d = QueueDragState(rowHeightPx = 60f)
        // 模拟 items：queueId 42 在下标 2；7 在下标 3
        val resolve: (Long) -> Int = { qid -> if (qid == 42L) 2 else if (qid == 7L) 3 else -1 }
        d.begin(queueId = 42L, index = 2)
        d.dragBy(130f)                                             // +2 行
        assertEquals(2 to 4, d.finish(resolve, minIndex = 1, maxIndex = 9))
        assertFalse(d.isDragging)                                  // 状态复位

        d.begin(7L, 3)
        d.dragBy(10f)                                              // 不足半行 → 原地
        assertEquals(null, d.finish(resolve, 1, 9))

        d.begin(7L, 3)
        d.reset()
        assertEquals(null, d.finish(resolve, 1, 9))                // cancel 后 finish 为空

        // 拖动间隙项已消失（自动连播前移）→ 不落 move
        d.begin(99L, 4)
        d.dragBy(130f)
        assertEquals(null, d.finish(resolve, 1, 9))
    }

    @Test
    fun `QueueDragState - finish 用落点时刻实时下标（startIndex 漂移不吃）`() {
        val d = QueueDragState(rowHeightPx = 60f)
        // 拖起时 queueId 42 在下标 2；拖动间隙自动连播将其挤到下标 3
        var indexOf42 = 2
        val driftingResolve: (Long) -> Int = { qid -> if (qid == 42L) indexOf42 else -1 }
        d.begin(queueId = 42L, index = 2)
        d.dragBy(65f)                                              // +1 行
        indexOf42 = 3                                              // 松手前下标漂移
        // from 应取实时 3 而非捕获的 2——否则落点整体前移一格
        assertEquals(3 to 4, d.finish(driftingResolve, minIndex = 1, maxIndex = 9))
    }

    // ── formatTotalDuration ──

    @Test
    fun `formatTotalDuration - 分级`() {
        assertEquals("45 分钟", formatTotalDuration(45 * 60_000L))
        assertEquals("3 小时 27 分", formatTotalDuration((3 * 3600 + 27 * 60) * 1000L))
        assertEquals("52 秒", formatTotalDuration(52_000))
        assertEquals("0 秒", formatTotalDuration(0))
    }

    // ── 歌词居中数学（LazyList offset 原点 = 内容区起点 beforeContentPadding）──

    @Test
    fun `centerScrollOffset - contentPadding=vpH半 时退化为行高一半`() {
        // beforePad = vpH/2 → s* = itemH/2（scrollToItem 后 offset = -itemH/2，
        // 行顶在 beforePad-itemH/2 = (vpH-itemH)/2，行中点恰贴视口中点）
        assertEquals(48, centerScrollOffset(itemH = 96, vpH = 800, beforePad = 400))
        assertEquals(400, centerScrollOffset(itemH = 800, vpH = 800, beforePad = 400))
    }

    @Test
    fun `centerScrollOffset - 通用 pad 非 vpH 一半`() {
        // s* = beforePad - (vpH-itemH)/2：pad 小于 vpH/2 时可取负值
        assertEquals(-252, centerScrollOffset(itemH = 96, vpH = 800, beforePad = 100))
        assertEquals(52, centerScrollOffset(itemH = 96, vpH = 800, beforePad = 404))
    }

    @Test
    fun `centerError - 居中零误差与偏差方向`() {
        // 已居中：offset* = (vpH-size)/2 - beforePad = -48 → error = 0
        assertEquals(0, centerError(offset = -48, size = 96, vpH = 800, beforePad = 400))
        // 行偏低（offset 高于目标，行顶 y 过大）→ error > 0：scrollOffset += error 使行上移
        assertEquals(48, centerError(offset = 0, size = 96, vpH = 800, beforePad = 400))
        // 行偏高 → error < 0
        assertEquals(-52, centerError(offset = -100, size = 96, vpH = 800, beforePad = 400))
    }

    @Test
    fun `centerError - applied累加单趟收敛（offset=-s 线性）`() {
        // 首滚用估高 100、实测 96 → 残差 -2px；applied += error 后再落位 error=0
        val s = centerScrollOffset(itemH = 100, vpH = 800, beforePad = 400)
        val e = centerError(offset = -s, size = 96, vpH = 800, beforePad = 400)
        assertEquals(-2, e)
        assertEquals(0, centerError(offset = -(s + e), size = 96, vpH = 800, beforePad = 400))
    }

    // ── progressOwnerPosition / pairedLyricPosition（R5-03 末道比对真决策）──

    @Test
    fun `progressOwnerPosition - 戳相符透传 戳不符归0`() {
        // current=B 而 playback 帧滞留 A 投影（(B, A旧位) 混配窗）→ 0；
        // B 戳非零帧 → 透传
        val aStamped = PlaybackUiState(positionMs = 180_000, progressOwnerQueueId = 1L)
        assertEquals(0L, progressOwnerPosition(aStamped, itemQueueId = 2L))
        val bStamped = PlaybackUiState(positionMs = 42_000, progressOwnerQueueId = 2L)
        assertEquals(42_000L, progressOwnerPosition(bStamped, itemQueueId = 2L))
        // 双双 null（空队/IDLE）亦算相符——该帧 positionMs 本即投影 0
        assertEquals(0L, progressOwnerPosition(PlaybackUiState.IDLE, itemQueueId = null))
    }

    @Test
    fun `pairedLyricPosition - 样本属主与所呈词表属主配对`() {
        // 词表呈 B（linesOwnerQueueId=B）而样本戳 A → 0；B 戳样本 → 透传
        assertEquals(0L, pairedLyricPosition(LyricPosition(180_000, 1L), 2L))
        assertEquals(42_000L, pairedLyricPosition(LyricPosition(42_000, 2L), 2L))
        // 双双 null 亦算匹配
        assertEquals(0L, pairedLyricPosition(LyricPosition(0L, null), null))
    }

    // ── finishSeekTarget（R6-04 SeekBar finish 提交目标真决策）──

    @Test
    fun `finishSeekTarget - NaN 拒提交 有值按 fraction 换算`() {
        // 键控重置后松手/空 finish 帧（dragValue=NaN）→ null 不 seek
        assertEquals(null, finishSeekTarget(Float.NaN, 240_000))
        // 有值 → fraction * durationMs（a11y setProgress 活读路径同口径）
        assertEquals(120_000L, finishSeekTarget(0.5f, 240_000))
        assertEquals(0L, finishSeekTarget(0f, 240_000))
        assertEquals(240_000L, finishSeekTarget(1f, 240_000))
        // 残余记档：finish 回调「活读 dragValue」语义本身无纯函可钉——
        // 病灶在组合期 dragging 快照与活读的差异，需 compose-ui-test 才
        // 能按 codex 原案 pin setProgress；本仓无该依赖（见 R6 报告）
    }

    // ── queueFailureMessage ──

    @Test
    fun `queueFailureMessage - 透传异常文案`() {
        assertEquals("队列已满 5000", queueFailureMessage(Exception("队列已满 5000")))
        assertEquals("操作失败", queueFailureMessage(Exception("")))
        assertEquals("操作失败", queueFailureMessage(object : Throwable() {
            override val message: String? get() = null
        }))
    }
}
