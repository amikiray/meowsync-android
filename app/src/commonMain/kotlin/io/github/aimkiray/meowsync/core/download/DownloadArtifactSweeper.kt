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
        ).flatMap { layout.tempNames(it.trackId) }.toSet()
        return layout.reapOrphanParts(clock(), protected)
    }

    /** 删行连带的工件清扫（cancel/cancelAll/purge 同口径） */
    fun deleteFor(trackId: String, row: DownloadEntity?) {
        listOfNotNull(row?.filePath, row?.coverPath, row?.lyricsPath)
            .forEach { layout.resolveForDelete(it)?.removeDownloadPart() }
        layout.artifactFiles(trackId).forEach { it.removeDownloadPart() }
        layout.tempArtifacts(trackId).forEach { it.removeDownloadPart() }
    }
}
