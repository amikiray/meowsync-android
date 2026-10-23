package io.github.aimkiray.meowsync.core.util

/**
 * SQLite `CURRENT_TIMESTAMP` 文本时间解析（download-refresh 批次新增）——
 * 服务端 `GET /unlock/manual` 的 `hit.updatedAt` 落库形如
 * `'YYYY-MM-DD HH:MM:SS'`（UTC、秒精度），与 `DownloadEntity.downloadedAt`
 *（epoch ms）比较须先换算。仓内无 kotlinx.datetime 依赖、common 无
 * java.time——days-from-civil（Hinnant）纯函数换算，K/N 兼容、无平台调用。
 */
private val SQLITE_UTC_RE = Regex("^(\\d{4})-(\\d{2})-(\\d{2}) (\\d{2}):(\\d{2}):(\\d{2})$")

/**
 * `'YYYY-MM-DD HH:MM:SS'`（UTC）→ epoch ms；非法形/越界 → null。
 * `s > 60` 拒绝（闰秒 60 放行——SQLite 可产 `:60`，按当秒取整不比真实
 * 闰秒表更糟）；月日只做域界检查（`02-31` 等非历法日期由 days-from-civil
 * 溢出到相邻日——与比较用途的误差量级可接受，不再校历）。
 */
internal fun sqliteUtcMs(text: String?): Long? {
    val m = SQLITE_UTC_RE.matchEntire(text?.trim() ?: return null) ?: return null
    val y = m.groupValues[1].toInt()
    val mo = m.groupValues[2].toInt()
    val d = m.groupValues[3].toInt()
    val h = m.groupValues[4].toInt()
    val mi = m.groupValues[5].toInt()
    val s = m.groupValues[6].toInt()
    if (mo !in 1..12 || d !in 1..31 || h > 23 || mi > 59 || s > 60) return null
    // days-from-civil（Howard Hinnant）：公历日期 → 距 1970-01-01 天数
    val yy = if (mo <= 2) y - 1 else y
    val era = yy.floorDiv(400)
    val yoe = yy - era * 400
    val mp = (mo + 9) % 12
    val doy = (153 * mp + 2) / 5 + d - 1
    val doe = yoe * 365 + yoe / 4 - yoe / 100 + doy
    val days = era * 146097L + doe - 719468L          // 1970-01-01 偏移
    return days * 86_400_000L + h * 3_600_000L + mi * 60_000L + s * 1_000L
}
