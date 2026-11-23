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

    // ── T7：isUnlockManualTrackId 真值表——服务端 UNLOCK_MANUAL_TRACK_RES 逐条对账 ──

    @Test
    fun `isUnlockManualTrackId - 网易数值 1 至 20 位收 21 位拒`() {
        // 服务端 NETEASE_ID_BOUNDED_RE ^\d{1,20}$（predicates.js L28）
        assertTrue(isUnlockManualTrackId("0"))                        // 1 位下界收
        assertTrue(isUnlockManualTrackId("33894312"))
        assertTrue(isUnlockManualTrackId("12345678901234567890"))     // 20 位上界收
        assertFalse(isUnlockManualTrackId("123456789012345678901"))   // 21 位拒
        assertFalse(isUnlockManualTrackId(""))
    }

    @Test
    fun `isUnlockManualTrackId - qq_ 仅收 10 至 20 位 songmid`() {
        // 服务端 QQ_SONG_ID_RE ^qq_[0-9A-Za-z]{10,20}$（L30，无 /i——大写 QQ_ 前缀拒）
        assertFalse(isUnlockManualTrackId("qq_123456789"))            // 9 位拒
        assertTrue(isUnlockManualTrackId("qq_1234567890"))            // 10 位下界收
        assertTrue(isUnlockManualTrackId("qq_004b3F0m0YgHhD"))        // 14 位混排收
        assertTrue(isUnlockManualTrackId("qq_1234567890AbCdEfGhIJ"))  // 20 位上界收
        assertFalse(isUnlockManualTrackId("qq_1234567890AbCdEfGhIJ2"))// 21 位拒
        // 收单集比路由宽集窄：宽集收的 7 位短 mid 在此拒（§8.6 刻意从严）
        assertTrue(QQ_TRACK_ID_RE.matches("qq_0034abc"))
        assertFalse(isUnlockManualTrackId("qq_0034abc"))
        assertFalse(isUnlockManualTrackId("QQ_004b3F0m0YgHhD"))       // 大写前缀拒
        assertFalse(isUnlockManualTrackId("qq_004b3F0m0YgHh-"))       // '-' 不入 [0-9A-Za-z]
        assertFalse(isUnlockManualTrackId("qq_"))
    }

    @Test
    fun `isUnlockManualTrackId - bv_ 需 BV 头加 10 位 _pN 可选 大小写放行`() {
        // 服务端 BV_TRACK_ID_RE ^bv_(BV[0-9A-Za-z]{10})(_p\d+)?$ 整串 /i（L35）
        assertTrue(isUnlockManualTrackId("bv_BV1xx411c7mD"))          // BV+10 收
        assertTrue(isUnlockManualTrackId("bv_BV1xx411c7mD_p2"))       // _pN 收
        assertTrue(isUnlockManualTrackId("bv_BV1xx411c7mD_p10"))
        // 同 /i：BV_/bV_ 前缀、小写内段 bv 头、_P 后缀全收
        assertTrue(isUnlockManualTrackId("BV_BV1XX411C7MD"))
        assertTrue(isUnlockManualTrackId("bv_bv1xx411c7md"))
        assertTrue(isUnlockManualTrackId("bV_Bv1Xx411C7Md_P3"))
        // BV 段宽于 BVID_RE——不强卡第 3 位 '1'（L33-34：非法 bvid 由服务端严校拒）
        assertTrue(isUnlockManualTrackId("bv_BVab2CdEfGhI"))
        // 无 BV 头拒 / 位数不足·超长拒 / _p 后非数字拒
        assertFalse(isUnlockManualTrackId("bv_ab2CdEfGhIJ"))          // 11 位但无 BV 头
        assertFalse(isUnlockManualTrackId("bv_1ab2CdEfGh"))
        assertFalse(isUnlockManualTrackId("bv_BV1xx411c7m"))          // BV+9 不足
        assertFalse(isUnlockManualTrackId("bv_BV1xx411c7mDEx"))       // BV+11 超长
        assertFalse(isUnlockManualTrackId("bv__p2"))                  // 无 bvid 段
        assertFalse(isUnlockManualTrackId("bv_BV1xx411c7mD_px"))      // _p 后非数字
        assertFalse(isUnlockManualTrackId("bv_BV1xx411c7mD_p2x"))
    }

    @Test
    fun `isUnlockManualTrackId - yt_ 恒 11 位 videoId`() {
        // 服务端 YT_TRACK_ID_RE ^yt_[A-Za-z0-9_-]{11}$（L36，无 /i——大写 YT_ 前缀拒）
        assertTrue(isUnlockManualTrackId("yt_dQw4w9WgXcQ"))
        assertTrue(isUnlockManualTrackId("yt_-aBc_09xYz1"))           // 含 - _ 收
        assertFalse(isUnlockManualTrackId("yt_dQw4w9WgXc"))           // 10 位拒
        assertFalse(isUnlockManualTrackId("yt_dQw4w9WgXcQx"))         // 12 位拒
        // 收单集比路由宽集（{6,15}）窄：宽集收的 8 位在此拒
        assertTrue(YT_TRACK_ID_RE.matches("yt_-aBc_09"))
        assertFalse(isUnlockManualTrackId("yt_-aBc_09"))
        assertFalse(isUnlockManualTrackId("YT_dQw4w9WgXcQ"))
        assertFalse(isUnlockManualTrackId("yt_abc!defghij"))
        assertFalse(isUnlockManualTrackId("yt_"))
    }

    @Test
    fun `isUnlockManualTrackId - file_mix_ext_local_pl_srv 与脏串拒收`() {
        // 服务端同拒（predicates.js L85-88：file_ 僵尸绑定、mix_/ext_ 命名空间撞型）
        listOf(
            "file_uploads/a.mp3", "file_abc123",
            "mix_xxx", "ext_xxx",
            "local_pl_123", "local_pl_yt_PLxxxx",
            "srv_123", "single_song_x", "saved_queue_x",
            "netease_33894312", "unknown!!",
            " yt_dQw4w9WgXcQ",                                        // 前后空白拒（同 JS 不 trim）
            "qq_004b3F0m0YgHhD "
        ).forEach { assertFalse(it, isUnlockManualTrackId(it)) }
    }

    // ── T8：两谓词并存——isNeteaseManualUnlockableId 原真值表不回退 ──

    @Test
    fun `isNeteaseManualUnlockableId 与 isUnlockManualTrackId 并存不回退`() {
        // 数值 id 两谓词同收
        assertTrue(isNeteaseManualUnlockableId("33894312"))
        assertTrue(isUnlockManualTrackId("33894312"))
        // 前缀曲仅新谓词收——旧谓词口径不动（仍走数值闸的路由消费面不混）
        listOf("qq_004b3F0m0YgHhD", "bv_BV1xx411c7mD", "bv_BV1xx411c7mD_p2", "yt_dQw4w9WgXcQ").forEach {
            assertFalse(it, isNeteaseManualUnlockableId(it))
            assertTrue(it, isUnlockManualTrackId(it))
        }
        // 两边同拒：空串 / file_ / 超界数字 / 短 mid
        listOf("", "file_x", "123456789012345678901", "qq_0034abc").forEach {
            assertFalse(it, isNeteaseManualUnlockableId(it))
            assertFalse(it, isUnlockManualTrackId(it))
        }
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
