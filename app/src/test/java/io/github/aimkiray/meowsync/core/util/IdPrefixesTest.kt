package io.github.aimkiray.meowsync.core.util

import io.github.aimkiray.meowsync.core.model.BilibiliMeta
import io.github.aimkiray.meowsync.core.model.FileMeta
import io.github.aimkiray.meowsync.core.model.QqMeta
import io.github.aimkiray.meowsync.core.model.Track
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** §5.1 id 正则全分支 + provider 对象优先的 sourceKind */
class IdPrefixesTest {

    @Test
    fun `bv 正则 - 含分页与不含分页`() {
        val m = BV_TRACK_ID_RE.find("bv_BV1ab2CdEf_p2")
        assertTrue(m != null)
        assertEquals("BV1ab2CdEf", m!!.groupValues[1])
        assertEquals("2", m.groupValues[2])

        val noP = BV_TRACK_ID_RE.find("bv_BV1ab2CdEf")
        assertTrue(noP != null)
        assertEquals("", noP!!.groupValues[2])

        assertTrue(BV_TRACK_ID_RE.matches("bv_BV1xx_p10"))
        assertFalse(BV_TRACK_ID_RE.matches("bv_"))
        assertFalse(BV_TRACK_ID_RE.matches("bv_abc!"))
        assertFalse(BV_TRACK_ID_RE.matches("BV_BV1xx"))      // 前缀小写
        assertFalse(BV_TRACK_ID_RE.matches("bv_BV1xx_px"))   // _p 后必须数字
    }

    @Test
    fun `yt 正则 - 6 至 15 位含下划线连字符`() {
        val m = YT_TRACK_ID_RE.find("yt_dQw4w9WgXcQ")
        assertEquals("dQw4w9WgXcQ", m!!.groupValues[1])
        assertTrue(YT_TRACK_ID_RE.matches("yt_-aBc_09"))
        assertFalse(YT_TRACK_ID_RE.matches("yt_abc12"))          // 不足 6 位
        assertFalse(YT_TRACK_ID_RE.matches("yt_abcdefghijklmnop")) // 超 15 位
        assertFalse(YT_TRACK_ID_RE.matches("yt_"))
    }

    @Test
    fun `qq 与 file 与纯数字正则`() {
        assertEquals("0034abc", QQ_TRACK_ID_RE.find("qq_0034abc")!!.groupValues[1])
        assertFalse(QQ_TRACK_ID_RE.matches("qq_"))
        assertFalse(QQ_TRACK_ID_RE.matches("qq_a-b"))

        assertEquals("uploads/a.mp3", FILE_TRACK_ID_RE.find("file_uploads/a.mp3")!!.groupValues[1])
        assertFalse(FILE_TRACK_ID_RE.matches("file_"))

        assertTrue(NETEASE_ID_RE.matches("33894312"))
        assertFalse(NETEASE_ID_RE.matches("33894312a"))
        assertFalse(NETEASE_ID_RE.matches(""))
    }

    @Test
    fun `换源数值闸 - bounded 20 位边沿与前缀 id 拒收`() {
        // 1-20 位纯数字放行（服务端 NETEASE_ID_BOUNDED_RE 逐字同口径；
        // 前导零形放行——服务端 normSongId 归一 '000123'→'123'）
        assertTrue(isNeteaseManualUnlockableId("33894312"))
        assertTrue(isNeteaseManualUnlockableId("000123"))
        assertTrue(isNeteaseManualUnlockableId("12345678901234567890"))   // 20 位过
        // 21 位拒 / 空串拒 / 非数字拒
        assertFalse(isNeteaseManualUnlockableId("123456789012345678901")) // 21 位
        assertFalse(isNeteaseManualUnlockableId(""))
        assertFalse(isNeteaseManualUnlockableId("33894312a"))
        assertFalse(isNeteaseManualUnlockableId("1e5"))
        // 自有源前缀 id 不进解锁链（收下=僵尸绑定）
        assertFalse(isNeteaseManualUnlockableId("qq_0034abc"))
        assertFalse(isNeteaseManualUnlockableId("bv_BV1xx411c7mD"))
        assertFalse(isNeteaseManualUnlockableId("bv_BV1xx411c7mD_p2"))
        assertFalse(isNeteaseManualUnlockableId("yt_dQw4w9WgXcQ"))
        assertFalse(isNeteaseManualUnlockableId("file_uploads/a.mp3"))
        // 常量本体同边沿（与服务端 \d{1,20} 同形——有上界别于 NETEASE_ID_RE）
        assertTrue(NETEASE_ID_BOUNDED_RE.matches("0"))
        assertFalse(NETEASE_ID_BOUNDED_RE.matches("000000000000000000000"))
        assertTrue(NETEASE_ID_RE.matches("123456789012345678901")) // 旧常量无上界不变
    }

    @Test
    fun `sourceKind - provider 对象优先于 id 前缀`() {
        // 持久化老行：id 是数字但带 bilibili 凭据 → BILIBILI
        assertEquals(SourceKind.BILIBILI, Track(id = "33894312", bilibili = BilibiliMeta(bvid = "BV1")).sourceKind())
        assertEquals(SourceKind.FILE, Track(id = "123", file = FileMeta()).sourceKind())
        assertEquals(SourceKind.QQ, Track(id = "123", qq = QqMeta(mid = "x")).sourceKind())
    }

    @Test
    fun `sourceKind - id 前缀兜底`() {
        assertEquals(SourceKind.BILIBILI, Track(id = "bv_BV1xx_p2").sourceKind())
        assertEquals(SourceKind.YOUTUBE, Track(id = "yt_dQw4w9WgXcQ").sourceKind())
        assertEquals(SourceKind.QQ, Track(id = "qq_0034abc").sourceKind())
        assertEquals(SourceKind.FILE, Track(id = "file_up/x").sourceKind())
        assertEquals(SourceKind.NETEASE, Track(id = "33894312").sourceKind())
        assertEquals(SourceKind.NETEASE, Track(id = "unknown!!").sourceKind())
        assertNull(YT_TRACK_ID_RE.find("yt_x"))
    }
}
