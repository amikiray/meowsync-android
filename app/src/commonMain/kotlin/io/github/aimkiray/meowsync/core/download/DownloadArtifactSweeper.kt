package io.github.aimkiray.meowsync.core.download

import io.github.aimkiray.meowsync.core.data.DownloadDao
import io.github.aimkiray.meowsync.core.data.DownloadEntity
import io.github.aimkiray.meowsync.core.data.DownloadState

/**
 * 工件清扫协作者（自 `TrackDownloadManager` 平移）——孤儿 .part 收割与
 * 删行连带的工件/残件物理删除。无自身状态：全部经注入的 dao/layout/clock
 * 读写，DB 行与文件系统仍是唯一事实源。
 */
internal class DownloadArtifactSweeper(
    private val dao: DownloadDao,
    private val layout: DownloadLayout,
    private val clock: () -> Long,
) {

    /**
     * §11.4 孤儿 .part 清理：仍被非终态/可重试行引用的残件跳过；返回清理数。
     * 保护集 = QUEUED/RUNNING/PAUSED + FAILED（D7：FAILED 行 .part 是
     * retry 续传凭据——`enqueueInternal` 的 hasPart 逻辑明示续传语义，
     * 收割后重试会从 0 重下）。
     */
    suspend fun reapOrphanParts(): Int {
        val protected = dao.byState(
            listOf(
                DownloadState.QUEUED, DownloadState.RUNNING,
                DownloadState.PAUSED, DownloadState.FAILED,
            ),
        ).flatMap {
            listOf(
                layout.partFile(it.trackId).getName(),
                layout.coverPartFile(it.trackId).getName(),
                layout.lyricsPartFile(it.trackId).getName(),
                // iOS downloadTask resumeData 件（含 cover/lrc 同名件）——
                // 非终态行的续传凭据同位保护（android 无此件，仅名单扩位）
                layout.resumePartFile(it.trackId).getName(),
                layout.coverResumePartFile(it.trackId).getName(),
                layout.lyricsResumePartFile(it.trackId).getName(),
                // N8 `.epoch` 行代际戳同位保护——收割戳会把同代际合法
                // `.resume` 误判死信（戳缺件则下代际按新戳重建）
                layout.resumeEpochFile(it.trackId).getName(),
                // `.src` 血缘标签同位保护——收割标签会把续传中的 .part
                // 血缘记录弄丢，异桶工件续传即混档
                layout.srcFile(it.trackId).getName(),
            )
        }.toSet()
        return layout.reapOrphanParts(clock(), protected)
    }

    /** 删行连带的工件清扫（cancel/cancelAll/purge 同口径） */
    fun deleteFor(trackId: String, row: DownloadEntity?) {
        listOfNotNull(row?.filePath, row?.coverPath, row?.lyricsPath)
            .forEach { layout.resolve(it).delete() }
        // 兜底清扫：safeName 前缀匹配已落位工件——cover/lyrics 落位后行
        // 尚未写路径（worker 收尾窗）/历史孤儿一并覆盖
        layout.artifactFiles(trackId).forEach { it.delete() }
        layout.partFile(trackId).delete()
        layout.coverPartFile(trackId).delete()
        layout.lyricsPartFile(trackId).delete()
        // iOS downloadTask resumeData 件同清（android 无此件——缺件 delete no-op）；
        // 异步 resumeData 回调晚于本删的竞窗残件归 reapOrphanParts 超龄清扫兜底
        layout.resumePartFile(trackId).delete()
        layout.coverResumePartFile(trackId).delete()
        layout.lyricsResumePartFile(trackId).delete()
        // N8 `.epoch` 行代际戳连戳同清——行删则当前代际终结：删后重建的新
        // 代际重立新戳，旧代际残件（迟到的 resumeData 回调落盘）按
        // 「mtime/内嵌戳 < 新戳」判死信整下，不可复活进新行。
        layout.resumeEpochFile(trackId).delete()
        // `.src` 血缘标签连清——行删则血缘记录随 .part 同灭（重入队重新立桶）
        layout.srcFile(trackId).delete()
    }
}
