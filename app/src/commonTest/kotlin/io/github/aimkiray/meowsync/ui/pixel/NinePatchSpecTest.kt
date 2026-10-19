package io.github.aimkiray.meowsync.ui.pixel

import io.github.aimkiray.meowsync.core.themepack.TestZipBuilder
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import okio.Buffer
import okio.ByteString
import okio.ByteString.Companion.encodeUtf8
import okio.ByteString.Companion.toByteString

/**
 * v7 §5-1..9 npTc 块解析（P-0 [canonical]）与轴分段几何（P-2 [canonical]）
 * 逐值钉测——纯函数直测，无 UI 初始化依赖。
 */
class NinePatchSpecTest {

    // ── npTc 解析（P-0）──

    @Test
    fun `npTc 正解 - 6190 实参形态`() {
        // §5-1：750×253、xDivs=[0,750]、yDivs=[251,253]、densityScale=2f
        val spec = parseNinePatchChunk(
            TestZipBuilder.pngNinePatch(
                750, 253, intArrayOf(0, 750), intArrayOf(251, 253),
            ),
            densityScale = 2f,
        )
        assertNotNull(spec)
        assertEquals(750, spec.srcWidth)
        assertEquals(253, spec.srcHeight)
        assertEquals(listOf(0, 750), spec.xDivs)
        assertEquals(listOf(251, 253), spec.yDivs)
        assertEquals(2f, spec.densityScale)
    }

    @Test
    fun `npTc 校验负面 - 无块-奇数 divs-越界 divs-非 PNG-偏移不自洽`() {
        // §5-2：逐形态均 null
        // 纯 PNG（无 npTc——签名 + IHDR + IEND）
        assertNull(parseNinePatchChunk(plainPng(750, 253), 2f))
        // numYDivs=3（奇数 → P-0-4 拦）
        assertNull(
            parseNinePatchChunk(
                TestZipBuilder.pngNinePatch(
                    750, 253, intArrayOf(0, 750), intArrayOf(10, 20, 30),
                ),
                2f,
            ),
        )
        // xDivs=[0,9999] 越界（9999 > srcWidth → P-0-4 拦）
        assertNull(
            parseNinePatchChunk(
                TestZipBuilder.pngNinePatch(
                    750, 253, intArrayOf(0, 9999), intArrayOf(251, 253),
                ),
                2f,
            ),
        )
        // 非 PNG 字节（签名不匹配 → P-0-1 拦）
        assertNull(parseNinePatchChunk("x".encodeUtf8(), 2f))
        // 偏移不自洽：yDivsOffset 改写为 36（≠ 32+4·numXDivs=40）→ 自洽闸拦。
        // npTc data 起点 = 8(签名) + 25(IHDR块) + 8(npTc头) = 41；yDivsOffset 在 data+8 → 49
        val good = TestZipBuilder.pngNinePatch(
            750, 253, intArrayOf(0, 750), intArrayOf(251, 253),
        )
        val bad = good.toByteArray().also { it[49] = 0x24 }.toByteString()
        assertNull(parseNinePatchChunk(bad, 2f))
    }

    @Test
    fun `npTc 边界 - 0 除轴与贴边 divs`() {
        // §5-3：yDivs 空（0 除轴，该轴无拉伸段由分段兜底）合法解析；
        // xDivs=[0,750] 贴满宽不判越界
        val spec = parseNinePatchChunk(
            TestZipBuilder.pngNinePatch(
                750, 253, intArrayOf(0, 750), intArrayOf(),
            ),
            densityScale = 2f,
        )
        assertNotNull(spec)
        assertEquals(listOf(0, 750), spec.xDivs)
        assertEquals(emptyList(), spec.yDivs)
        // densityScale 防御（P-0-6）：非有限/≤0 → 2.0f
        assertEquals(
            2f,
            parseNinePatchChunk(
                TestZipBuilder.pngNinePatch(
                    750, 253, intArrayOf(0, 750), intArrayOf(),
                ),
                densityScale = 0f,
            )!!.densityScale,
        )
    }

    @Test
    fun `npTc 分段格数上限 - 每轴超帽 null-恰帽正解`() {
        // 评审 S1：numXDivs/numYDivs u8 旧码仅校验偶数+递增+越界无封顶——
        // 恶意件每轴可塞 254 divs，渲染侧 xSegs×ySegs 交叉至 ~65k 次位图
        // 绘制/帧（jank 注入面）。上限 32（证据=仓外样本 6048/6190 内嵌
        // skin.zip 的 12 件 .9.png 实测 max 4/轴；非仓内夹具）——超限与非法
        // 件同口径 null（仅该资产回落 fillBounds 整图拉伸、**不拒包**）、
        // 恰帽照常解析。
        val atCap = parseNinePatchChunk(
            TestZipBuilder.pngNinePatch(
                750, 253,
                IntArray(32) { it },                 // 0..31 严格递增、∈[0,750]
                intArrayOf(251, 253),
            ),
            2f,
        )
        assertNotNull(atCap)
        assertEquals((0 until 32).toList(), atCap.xDivs)
        // 超帽 34 → null：numXDivs 向（其余字段全合法，隔离上限闸单一变量）
        assertNull(
            parseNinePatchChunk(
                TestZipBuilder.pngNinePatch(
                    750, 253,
                    IntArray(34) { it },
                    intArrayOf(251, 253),
                ),
                2f,
            ),
        )
        // 超帽同拦：numYDivs 向
        assertNull(
            parseNinePatchChunk(
                TestZipBuilder.pngNinePatch(
                    750, 253,
                    intArrayOf(0, 750),
                    IntArray(34) { it },             // 0..33 严格递增、∈[0,253]
                ),
                2f,
            ),
        )
    }

    // ── 轴分段（P-2）──

    @Test
    fun `分段 - 整列形态`() {
        // §5-4：divs=[251,253]、srcLen=253、dstLen=423、fixedScale=1.315 →
        // 固定段 dst 0→330.065（251×1.315）、拉伸段 330.065→423
        val segs = ninePatchAxisSegments(
            listOf(251, 253), srcLen = 253, dstLen = 423f, fixedScale = 1.315f,
        )
        assertSeg(segs[0], 0, 251, 0f, 330.065f, stretch = false)
        assertSeg(segs[1], 251, 253, 330.065f, 423f, stretch = true)
        // 尾界零长固定段产出（绘制期跳过）
        assertEquals(3, segs.size)
        assertEquals(253, segs[2].srcStart)
        assertEquals(253, segs[2].srcEnd)
    }

    @Test
    fun `分段 - 矮带不压缩条款`() {
        // §5-5：dstLen=241 → 固定段仍 dst 0→330.065（冠零压缩——越界靠 clip）、
        // 拉伸段 dstStart==dstEnd==330.065
        val segs = ninePatchAxisSegments(
            listOf(251, 253), srcLen = 253, dstLen = 241f, fixedScale = 1.315f,
        )
        assertSeg(segs[0], 0, 251, 0f, 330.065f, stretch = false)
        assertSeg(segs[1], 251, 253, 330.065f, 330.065f, stretch = true)
    }

    @Test
    fun `分段 - 全幅拉伸轴`() {
        // §5-6：divs=[0,750]、srcLen=750、dstLen=1080 → 唯一有效拉伸段 0→1080
        //（两端零长固定段产出但绘制期跳过）
        val segs = ninePatchAxisSegments(
            listOf(0, 750), srcLen = 750, dstLen = 1080f, fixedScale = 1.315f,
        )
        val effective = segs.filter { it.srcEnd > it.srcStart }
        assertEquals(1, effective.size)
        assertSeg(effective[0], 0, 750, 0f, 1080f, stretch = true)
    }

    @Test
    fun `分段 - 多对 divs 按源比分摊`() {
        // §5-7 等长对照：divs=[100,200,400,500]、srcLen=600、dstLen=800、
        // fixedScale=1 → 段序 F/S/F/S/F、Σ固定=400、拉伸余量 400 按源段长
        // 比例分配——两拉伸源段等长（100:100 → 各 200 均分）。
        // §5-7 示例输入（100:200 → 133.33/266.67 实锤）见下方第二组断言。
        val segs = ninePatchAxisSegments(
            listOf(100, 200, 400, 500), srcLen = 600, dstLen = 800f, fixedScale = 1f,
        )
        assertEquals(
            listOf(false, true, false, true, false),
            segs.map { it.stretch },
        )
        assertSeg(segs[0], 0, 100, 0f, 100f, stretch = false)
        assertSeg(segs[1], 100, 200, 100f, 300f, stretch = true)
        assertSeg(segs[2], 200, 400, 300f, 500f, stretch = false)
        assertSeg(segs[3], 400, 500, 500f, 700f, stretch = true)
        assertSeg(segs[4], 500, 600, 700f, 800f, stretch = false)
        // §5-7 示例正例：源段长 100:200 分摊实锤——拉伸源段 100/200 →
        // 400×(1/3)=133.33、400×(2/3)=266.67；dst 边界按段序累计——
        // S2 起止 = 100+133.33+200=433.33 → 700
        val segs2 = ninePatchAxisSegments(
            listOf(100, 200, 400, 600), srcLen = 700, dstLen = 800f, fixedScale = 1f,
        )
        assertEquals(
            listOf(false, true, false, true, false),
            segs2.map { it.stretch },
        )
        assertSeg(segs2[1], 100, 200, 100f, 233.33333f, stretch = true)
        assertSeg(segs2[3], 400, 600, 433.33333f, 700f, stretch = true)
    }

    @Test
    fun `分段 - 无拉伸段轴退化铺满`() {
        // §5-8：divs=空表 → 单段 [0,srcLen,0,dstLen,S]（铺满优于空洞）
        val segs = ninePatchAxisSegments(
            emptyList(), srcLen = 253, dstLen = 423f, fixedScale = 1.315f,
        )
        assertEquals(1, segs.size)
        assertSeg(segs[0], 0, 253, 0f, 423f, stretch = true)
    }

    @Test
    fun `分段 - 钳空拉伸段轴退化铺满`() {
        // P-2-4 硬化：divs=[800,900] 对 srcLen=750 全越界 → 钳位 [750,750]
        // → 去重 [750] → bounds=[0,750,750]：唯一奇数段 S[750,750) 零长，
        // 有效拉伸段源长总和=0 → 退化单段铺满（旧判据产出
        // F[0,750)+S[750,750)，dst 右缘留 dstLen−750·fixedScale 未绘缝）
        val segs = ninePatchAxisSegments(
            listOf(800, 900), srcLen = 750, dstLen = 1080f, fixedScale = 1.315f,
        )
        assertEquals(1, segs.size)
        assertSeg(segs[0], 0, 750, 0f, 1080f, stretch = true)
    }

    @Test
    fun `分段 - 钳位与去重`() {
        // §5-9：越界/倒挂项在分段层再被钳位 [0,srcLen] 与相邻等值去重
        //（手改 manifest 防御路径——解析层已拦，本层兜底）
        val segs = ninePatchAxisSegments(
            listOf(-10, 800, 100, 100, 50, 50),
            srcLen = 600, dstLen = 800f, fixedScale = 1f,
        )
        // sorted [-10,50,50,100,100,800] → clamp [0,50,50,100,100,600] →
        // dedup [0,50,100,600] → bounds [0,0,50,100,600,600]：
        // F[0,0) / S[0,50) / F[50,100) / S[100,600) / F[600,600)
        assertEquals(
            listOf(
                0 to 0, 0 to 50, 50 to 100, 100 to 600, 600 to 600,
            ),
            segs.map { it.srcStart to it.srcEnd },
        )
        assertEquals(
            listOf(false, true, false, true, false),
            segs.map { it.stretch },
        )
        // dst 不变量：起点=0、终点恰好铺满 dstLen（Σ固定=50、拉伸余量 750
        // 全被分摊）、相邻段共享同一边界值（无缝无叠）
        assertTrue(abs(segs.first().dstStart - 0f) <= 0.01f)
        assertTrue(abs(segs.last().dstEnd - 800f) <= 0.01f)
        segs.zipWithNext().forEach { (a, b) ->
            assertEquals(a.dstEnd, b.dstStart, 0.001f)
        }
        // 倒挂项（[500,100]）排序归一 → F[0,100) S[100,500) F[500,600)
        val inv = ninePatchAxisSegments(
            listOf(500, 100), srcLen = 600, dstLen = 800f, fixedScale = 1f,
        )
        assertEquals(
            listOf(false, true, false),
            inv.map { it.stretch },
        )
        assertSeg(inv[1], 100, 500, 100f, 700f, stretch = true)
    }

    // ── 内部 ──

    /** 无 npTc 纯 PNG（签名 + IHDR + IEND）——P-0-2「遇 IEND/流尽 → null」面 */
    private fun plainPng(width: Int, height: Int): ByteString {
        val out = Buffer()
        out.write(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))
        val ihdr = Buffer()
        ihdr.writeInt(width); ihdr.writeInt(height)
        ihdr.writeByte(8); ihdr.writeByte(2); ihdr.writeByte(0); ihdr.writeByte(0); ihdr.writeByte(0)
        out.writeInt(ihdr.size.toInt()); out.writeUtf8("IHDR")
        out.write(ihdr, ihdr.size); out.writeInt(0)
        out.writeInt(0); out.writeUtf8("IEND"); out.writeInt(0)
        return out.readByteString()
    }

    private fun assertSeg(
        seg: NinePatchSeg,
        srcStart: Int,
        srcEnd: Int,
        dstStart: Float,
        dstEnd: Float,
        stretch: Boolean,
    ) {
        assertEquals(srcStart, seg.srcStart, "srcStart")
        assertEquals(srcEnd, seg.srcEnd, "srcEnd")
        assertEquals(stretch, seg.stretch, "stretch")
        assertTrue(abs(seg.dstStart - dstStart) <= 0.01f, "dstStart ${seg.dstStart} != $dstStart")
        assertTrue(abs(seg.dstEnd - dstEnd) <= 0.01f, "dstEnd ${seg.dstEnd} != $dstEnd")
    }
}
