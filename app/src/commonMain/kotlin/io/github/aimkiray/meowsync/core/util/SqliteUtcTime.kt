package io.github.aimkiray.meowsync.core.util

/**
 * SQLite `CURRENT_TIMESTAMP` 文本时间解析（download-refresh 批次新增）——
 * 服务端 `GET /unlock/manual` 的 `hit.updatedAt` 落库形如
 * `'YYYY-MM-DD HH:MM:SS'`（UTC、秒精度），与 `DownloadEntity.downloadedAt`
 *（epoch ms）比较须先换算。仓内无 kotlinx.datetime 依赖、common 无
 * java.time——days-from-civil（Hinnant）纯函数换算，K/N 兼容、无平台调用。
 */
private val SQLITE_UTC_RE = Regex("^(\\d{4})-(\\d{2})-(\\d{2}) (\\d{2}):(\\d{2}):(\\d{2})$")
private val ISO_UTC_RE =
    Regex("^(\\d{4})-(\\d{2})-(\\d{2})[T ](\\d{2}):(\\d{2}):(\\d{2})(\\.\\d+)?(Z|[+-]\\d{2}:?\\d{2})?$")

/**
 * `'YYYY-MM-DD HH:MM:SS'`（UTC）→ epoch ms；非法形/越界 → null。
 * `s > 60` 拒绝（闰秒 60 放行——SQLite 可产 `:60`，按当秒取整不比真实
 * 闰秒表更糟）；月日只做域界检查（`02-31` 等非历法日期由 days-from-civil
 * 溢出到相邻日——与比较用途的误差量级可接受，不再校历）。
 */
internal fun sqliteUtcMs(text: String?): Long? {
    val m = SQLITE_UTC_RE.matchEntire(text?.trim() ?: return null) ?: return null
    return civilUtcMs(
        m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].toInt(),
        m.groupValues[4].toInt(), m.groupValues[5].toInt(), m.groupValues[6].toInt(),
        fracSec = null, offsetText = null,
    )
}

/**
 * ISO-8601 宽形 `'YYYY-MM-DD[T| ]HH:MM:SS[.fff][Z|±HH:MM]'` → epoch ms；
 * 无时区后缀按 UTC（与 sqliteUtcMs 同口径——Node `toISOString()`/手工
 * `datetime()` 产出都可进）。`.fff` 截断到毫秒；`s > 60` 拒绝；越界/非法 → null。
 */
internal fun isoUtcMs(text: String?): Long? {
    val m = ISO_UTC_RE.matchEntire(text?.trim() ?: return null) ?: return null
    return civilUtcMs(
        m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].toInt(),
        m.groupValues[4].toInt(), m.groupValues[5].toInt(), m.groupValues[6].toInt(),
        fracSec = m.groupValues[7].ifEmpty { null },
        offsetText = m.groupValues[8].ifEmpty { null },
    )
}

private fun civilUtcMs(
    y: Int, mo: Int, d: Int, h: Int, mi: Int, s: Int,
    fracSec: String?, offsetText: String?,
): Long? {
    if (mo !in 1..12 || d !in 1..31 || h > 23 || mi > 59 || s > 60) return null
    // days-from-civil（Howard Hinnant）：公历日期 → 距 1970-01-01 天数
    val yy = if (mo <= 2) y - 1 else y
    val era = yy.floorDiv(400)
    val yoe = yy - era * 400
    val mp = (mo + 9) % 12
    val doy = (153 * mp + 2) / 5 + d - 1
    val doe = yoe * 365 + yoe / 4 - yoe / 100 + doy
    val days = era * 146097L + doe - 719468L          // 1970-01-01 偏移
    var ms = days * 86_400_000L + h * 3_600_000L + mi * 60_000L + s * 1_000L
    // 小数秒截断到毫秒（".123456"→123）
    if (fracSec != null) {
        ms += fracSec.drop(1).take(3).padEnd(3, '0').toLongOrNull() ?: return null
    }
    // ±HH:MM/±HHMM 偏移：UTC = 本地时刻 − 偏移（"+08:00"→减 8h）；Z/缺省=UTC
    if (offsetText != null && offsetText != "Z") {
        val sign = if (offsetText[0] == '-') -1L else 1L
        val digits = offsetText.drop(1).filter { it.isDigit() }
        if (digits.length !in 3..4) return null
        val oh = digits.take(2).toIntOrNull() ?: return null
        val om = digits.drop(2).take(2).padEnd(2, '0').toIntOrNull() ?: return null
        if (oh > 14 || om > 59) return null
        ms -= sign * (oh * 3_600_000L + om * 60_000L)
    }
    return ms
}
