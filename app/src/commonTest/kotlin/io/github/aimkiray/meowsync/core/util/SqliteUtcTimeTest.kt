package io.github.aimkiray.meowsync.core.util

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** `sqliteUtcMs` 边界钉测——锚点/闰日/epoch 对拍/非法形/越界/trim。 */
class SqliteUtcTimeTest {

    @Test
    fun `epoch 锚点 1970-01-01`() {
        assertEquals(0L, sqliteUtcMs("1970-01-01 00:00:00"))
        assertEquals(3_723_000L, sqliteUtcMs("1970-01-01 01:02:03"))
    }

    @Test
    fun `epoch 前日期为负`() {
        assertEquals(-3_600_000L, sqliteUtcMs("1969-12-31 23:00:00"))
    }

    @Test
    fun `闰日 2024-02-29`() {
        // 2024-01-01Z=1704067200，+59 天（Jan31+Feb28）= 1709164800
        assertEquals(1_709_164_800_000L, sqliteUtcMs("2024-02-29 00:00:00"))
    }

    @Test
    fun `已知 epoch 对拍 2026-04-01`() {
        // 2026-01-01Z=1767225600，+90 天（Jan31+Feb28+Mar31）= 1775001600
        assertEquals(1_775_001_600_000L, sqliteUtcMs("2026-04-01 00:00:00"))
    }

    @Test
    fun `世纪边界 1999-12-31`() {
        // 2000-01-01Z=946684800，-1s
        assertEquals(946_684_799_000L, sqliteUtcMs("1999-12-31 23:59:59"))
    }

    @Test
    fun `首尾空白 trim 容忍`() {
        assertEquals(1_775_001_600_000L, sqliteUtcMs("  2026-04-01 00:00:00  "))
    }

    @Test
    fun `闰秒 60 放行`() {
        assertEquals(1_775_001_660_000L, sqliteUtcMs("2026-04-01 00:00:60"))
    }

    @Test
    fun `非法形归 null`() {
        listOf(
            null,
            "",
            "   ",
            "2026/04/01",
            "2026-04-01T00:00:00Z",        // ISO 形不收——契约钉死空格分隔无时区
            "2026-4-1 00:00:00",          // 非补零形
            "2026-04-01",
            "abc",
            "2026-04-01 00:00:00.000",    // 毫秒尾缀不收
        ).forEach { assertNull(sqliteUtcMs(it), "input=$it") }
    }

    @Test
    fun `域界越回归 null`() {
        listOf(
            "2026-13-01 00:00:00",   // 月 >12
            "2026-00-01 00:00:00",   // 月 0
            "2026-04-00 00:00:00",   // 日 0
            "2026-04-32 00:00:00",   // 日 >31
            "2026-04-01 24:00:00",   // 时 >23
            "2026-04-01 00:60:00",   // 分 >59
            "2026-04-01 00:00:61",   // 秒 >60
        ).forEach { assertNull(sqliteUtcMs(it), "input=$it") }
    }
}
