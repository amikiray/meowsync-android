package io.github.aimkiray.meowsync.feature.downloads

import androidx.compose.ui.semantics.ProgressBarRangeInfo
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame

/**
 * 下载行布局逻辑：[downloadSizeSlot] / [downloadSubtitleLine] 大小文案落位
 *（进行中 → 进度条右侧；有错误 → 错误行右侧（inFlight 优先于 error）；
 * 常态 → 并入副标题「副标题 · 大小」）+ [downloadProgressRangeInfo]
 * 行底进度条范围语义。
 */
class DownloadRowLayoutTest {

    @Test
    fun `downloadSizeSlot - 三分支且 inFlight 优先于 error`() {
        assertEquals(DownloadSizeSlot.Progress, downloadSizeSlot(inFlight = true, hasError = false))
        assertEquals(DownloadSizeSlot.Progress, downloadSizeSlot(inFlight = true, hasError = true))
        assertEquals(DownloadSizeSlot.ErrorLine, downloadSizeSlot(inFlight = false, hasError = true))
        assertEquals(DownloadSizeSlot.Subtitle, downloadSizeSlot(inFlight = false, hasError = false))
    }

    @Test
    fun `downloadSubtitleLine - Subtitle 槽拼接副标题与大小`() {
        assertEquals(
            "周杰伦 · 3.2 MB / 3.2 MB",
            downloadSubtitleLine("周杰伦", "3.2 MB / 3.2 MB", DownloadSizeSlot.Subtitle),
        )
    }

    @Test
    fun `downloadSubtitleLine - Subtitle 槽空副标题只显大小`() {
        assertEquals(
            "3.2 MB / 3.2 MB",
            downloadSubtitleLine("", "3.2 MB / 3.2 MB", DownloadSizeSlot.Subtitle),
        )
    }

    @Test
    fun `downloadSubtitleLine - Progress 与 ErrorLine 槽仅副标题`() {
        assertEquals(
            "周杰伦",
            downloadSubtitleLine("周杰伦", "3.2 MB / 3.2 MB", DownloadSizeSlot.Progress),
        )
        assertEquals(
            "周杰伦",
            downloadSubtitleLine("周杰伦", "3.2 MB / 3.2 MB", DownloadSizeSlot.ErrorLine),
        )
    }

    @Test
    fun `downloadSubtitleLine - 非 Subtitle 槽空副标题不渲染`() {
        assertNull(downloadSubtitleLine("", "3.2 MB / 3.2 MB", DownloadSizeSlot.Progress))
        assertNull(downloadSubtitleLine("  ", "3.2 MB / 3.2 MB", DownloadSizeSlot.ErrorLine))
    }

    @Test
    fun `downloadProgressRangeInfo - 负值哨兵报不定态`() {
        assertSame(ProgressBarRangeInfo.Indeterminate, downloadProgressRangeInfo(-1f))
        assertSame(ProgressBarRangeInfo.Indeterminate, downloadProgressRangeInfo(-0.001f))
    }

    @Test
    fun `downloadProgressRangeInfo - 非负值报 0 到 1 定值区间`() {
        val info = downloadProgressRangeInfo(0.5f)
        assertEquals(0.5f, info.current)
        assertEquals(0f, info.range.start)
        assertEquals(1f, info.range.endInclusive)
        assertEquals(0, info.steps)
    }

    @Test
    fun `downloadProgressRangeInfo - 边界 0 与 1 仍走定值区间`() {
        assertEquals(0f, downloadProgressRangeInfo(0f).current)
        assertEquals(1f, downloadProgressRangeInfo(1f).current)
    }
}
