package io.github.aimkiray.meowsync.ui.pixel

import io.github.aimkiray.meowsync.core.themepack.TestZipBuilder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import okio.Buffer
import okio.ByteString
import okio.ByteString.Companion.encodeUtf8
import okio.ByteString.Companion.toByteString

/**
 * v7 §5-1..3 npTc 块解析（P-0 [canonical]）逐值钉测——纯函数直测，无 UI
 * 初始化依赖。P-2 轴分段渲染几何钉测已随 navbg-tile 退役删除（渲染侧
 * 分段链不复存在；本文件钉仍活的元数据物化管线面）。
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
        // §5-3：yDivs 空（0 除轴，该轴无拉伸段）合法解析；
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
        // 恶意件每轴可塞 254 divs，当时渲染侧 xSegs×ySegs 交叉至 ~65k 次
        // 位图绘制/帧（jank 注入面）。上限 32（证据=仓外样本 6048/6190 内嵌
        // skin.zip 的 12 件 .9.png 实测 max 4/轴；非仓内夹具）；navbg-tile
        // 后渲染消费退役、上限保留为元数据卫生界——超限与非法件同口径
        // null（仅该资产不发 spec、**不拒包**）、恰帽照常解析。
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
}
