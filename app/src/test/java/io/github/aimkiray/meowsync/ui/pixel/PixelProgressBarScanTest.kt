package io.github.aimkiray.meowsync.ui.pixel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `PixelProgressBar` indeterminate 扫描窗口纯逻辑（[scanLitRange] /
 * [resolveSegments]）：往返两端、中间帧、窄条收敛与段数解析。
 *
 * 回归基线：`PixelLoaderStyle.Scan` 曾以 `segmentCount = 4` 命中
 * 「亮窗 = 总段数」退化——head 恒 0、4 段全亮静态条。修复后段数按宽
 * 解析（96dp / 8dp pitch → v5 C-8 ceil 口径 13 段），亮窗 min(4, n-1) 在段列上往返
 * 平移，任意 n>1 两端帧可辨。
 */
class PixelProgressBarScanTest {

    @Test
    fun `resolveSegments - 96dp 宽 8dp pitch 自适应解析 13 段`() {
        // v5 C-8 floor→ceil：ceil((96 + 2) / 8) = 13——第 13 段起始于 x=96
        // 恰贴右缘，drawSegments clamp 成 0 宽跳过；余量 <1 段时窄末段补出
        assertEquals(13, resolveSegments(96f, 8f, 0))
        // 显式 segmentCount > 0 直通；极窄宽度下限 1 段
        assertEquals(6, resolveSegments(96f, 8f, 6))
        assertEquals(1, resolveSegments(4f, 8f, 0))
    }

    @Test
    fun `scanLitRange - n=12 往返两端贴边 中间帧居中`() {
        assertEquals(0 until 4, scanLitRange(12, 0f)) // 左端
        assertEquals(8 until 12, scanLitRange(12, 1f)) // 右端：travel=n-4=8
        assertEquals(4 until 8, scanLitRange(12, 0.5f)) // 中点
    }

    @Test
    fun `scanLitRange - 近端点相位两端驻留等分`() {
        // n=12 → travel=8：floor(phase*(travel+1)) 使 9 个起点各驻留
        // 相位的 1/9。右端位 8 占 [8/9≈0.889, 1]——0.99 即贴右端 8..11
        // （旧式 floor(phase*travel) 同相位只得 7..10，最右端仅
        // phase=1 一帧，Reverse 往返左右驻留不对称）
        assertEquals(8 until 12, scanLitRange(12, 0.99f))
        assertEquals(8 until 12, scanLitRange(12, 0.9f))
        // 左端位 0 对称驻留 [0, 1/9)：0.1 仍在位 0，0.12 跨入位 1
        assertEquals(0 until 4, scanLitRange(12, 0.1f))
        assertEquals(1 until 5, scanLitRange(12, 0.12f))
    }

    @Test
    fun `scanLitRange - n=12 全程 4 段亮窗不越界`() {
        var phase = 0f
        while (phase <= 1f) {
            val lit = scanLitRange(12, phase)
            assertEquals(4, lit.last - lit.first + 1)
            assertTrue(lit.first >= 0 && lit.last < 12)
            phase += 0.05f
        }
    }

    @Test
    fun `scanLitRange - n=4 两端帧可辨 不再恒亮`() {
        // window 收敛为 3：phase 两端帧 {0,1,2} 与 {1,2,3} 相异——
        // 修复前同形参（segmentCount=4）产出 4 段全亮静态条
        assertEquals(0 until 3, scanLitRange(4, 0f))
        assertEquals(1 until 4, scanLitRange(4, 1f))
    }

    @Test
    fun `scanLitRange - n 小于 4 亮窗收敛不越界且留位移`() {
        assertEquals(0 until 1, scanLitRange(2, 0f))
        assertEquals(1 until 2, scanLitRange(2, 1f))
        assertEquals(0 until 2, scanLitRange(3, 0f))
        assertEquals(1 until 3, scanLitRange(3, 1f))
        // n=1 无位可移：单段恒亮而非越界
        assertEquals(0 until 1, scanLitRange(1, 0f))
        assertEquals(0 until 1, scanLitRange(1, 1f))
    }

    @Test
    fun `scanLitRange - 任意 n 大于 1 两端帧必有别且不越界`() {
        for (n in 2..32) {
            val start = scanLitRange(n, 0f)
            val end = scanLitRange(n, 1f)
            assertNotEquals("n=$n 两端帧应不同", start, end)
            assertEquals(0, start.first)
            assertEquals(n - 1, end.last)
            assertTrue(end.last < n)
        }
    }

    @Test
    fun `scanLitRange - phase 越界被钳制在两端`() {
        assertEquals(scanLitRange(12, 0f), scanLitRange(12, -0.5f))
        assertEquals(scanLitRange(12, 1f), scanLitRange(12, 1.5f))
    }
}
