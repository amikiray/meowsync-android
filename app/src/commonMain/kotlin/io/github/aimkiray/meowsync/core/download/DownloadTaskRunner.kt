package io.github.aimkiray.meowsync.core.download

import io.github.aimkiray.meowsync.core.data.DownloadDao
import io.github.aimkiray.meowsync.core.data.DownloadState
import io.github.aimkiray.meowsync.core.model.Track
import io.github.aimkiray.meowsync.core.playback.ServerArtifactProber
import kotlinx.coroutines.CancellationException
import okio.IOException

/**
 * worker 任务执行编排（自 `TrackDownloadManager.runTask` 平移）——
 * QUEUED→RUNNING 条件夺行、存储门、传输执行、原子落位（rename）、
 * 副工件收口、完成/失败条件写与 trackRef 凭据清理。
 *
 * 无第二事实源：DB 写全走 dao 条件 UPDATE（WHERE 钉死前置状态）；
 * `trackRefs` 为 `TrackDownloadManager` 持有的同一 map 实例（enqueue
 * 写入的凭据在此读取/终态清除）；进度节流归注入的
 * [DownloadProgressLedger]；副工件归 [DownloadSidecarFetcher]。
 */
internal class DownloadTaskRunner(
    private val dao: DownloadDao,
    private val transport: DownloadTransport,
    private val planResolver: DownloadPlanResolver,
    private val layout: DownloadLayout,
    private val connectivity: DownloadNetworkPort,
    private val trackRefs: PlatformConcurrentMap<String, Track>,
    private val progress: DownloadProgressLedger,
    private val clock: () -> Long,
    private val logger: DownloadLogger,
    // 工件 404 自愈的探测逐出钩（local-file-shortcut）——缺席时跳过 forget
    // 仍重 plan（status 重取本身即失效探测——forget 只清绑定判决缓存余温）
    private val artifactProber: ServerArtifactProber? = null,
) {

    private val sidecars = DownloadSidecarFetcher(planResolver, transport, layout)

    suspend fun run(trackId: String) {
        // QUEUED→RUNNING 条件夺行：pump 摘头与 worker 起跑间的 pause/cancel
        // 已把行转走 → 0，直接退出（不读-改-写，绝无复活窗）
        val claimStamp = clock()
        if (dao.markRunningIfQueued(trackId, claimStamp) == 0) return
        // N8 `.resume` 血缘门：`.epoch` 行代际戳（缺件立戳=本代际首戳——
        // deleteFor 连戳同清，删后重建的新代际重立新戳 → 旧代际残件
        // 判死信整下；同代际续跑戳不推进 → 合法 `.resume` 放行）。
        // rowDeleted：戳推进过本 claim（行已删重建）→ 迟到的
        // resumeData 回调径不落盘（陈旧凭据防复活）。
        val resumeGate = DownloadResumeGate(
            consumeBarrier = layout.markResumeEpochIfAbsent(trackId, claimStamp),
            claimStamp = claimStamp,
            rowDeleted = { layout.resumeEpochStamp(trackId) > claimStamp },
        )
        val row = dao.byTrackId(trackId)
        try {
            val track = trackRefs[trackId]
            var plan = planResolver.audioUrl(trackId, track)
            logger.info("下载开始 id=$trackId url=${redactUrlForLog(plan.url)} tag=${plan.srcTag}")
            val part = layout.partFile(trackId)
            // `.src` 血缘门：前次字节前缀属他桶工件则清档（.resume 同桶域
            // 连带——resumeData 内嵌旧 URL，续它即拼错工件），随后写本次桶
            reconcilePartLineage(trackId, plan)
            val onStart: suspend (Long?, Long?) -> Unit = { total, remaining ->
                // §11.4 存储门：enqueue 时 Content-Length 未知，响应头
                // 到达后校验。D4：判「还需写入的字节」——206 续传时
                // total 含盘上 prefix（资源全长），按全长判会把大文件
                // 续传误毙 INSUFFICIENT_STORAGE 永远撞墙；remaining
                // = Content-Length 余量。实现层未拆余量时桥回
                // remaining=total（旧语义兜底）；DB totalBytes 落库
                // 语义不变（仍记资源全长，供进度分母）
                if (!layout.hasSpaceFor(remaining ?: row?.totalBytes)) {
                    throw InsufficientStorageException()
                }
                // 条件写 totalBytes：pause 落库后在飞帧不复活 RUNNING
                dao.byTrackId(trackId)?.let {
                    dao.updateProgressIfRunning(
                        trackId, it.progress, it.bytes, total,
                    )
                }
            }
            val onProgress: suspend (Long, Long?) -> Unit =
                { bytes, total -> progress.persist(trackId, bytes, total) }
            val result = try {
                transport.download(plan.url, part, resumeGate, onStart, onProgress)
            } catch (e: DownloadHttpException) {
                // 工件 404 窄口径自愈（local-file-shortcut）：art:/up: 桶计划的
                // /file 404 = 工件在 plan 后被清——prober.forget 逐判决余温后
                // 恰一次重 plan（status 如实报无工件 → net 计划）重传；再败
                // 或非工件桶/非 404 归原失败面
                if (e.code != 404 || !plan.isArtifactPlan) throw e
                artifactProber?.forget(trackId)
                plan = planResolver.audioUrl(trackId, track)
                logger.info("工件 404 重 plan id=$trackId url=${redactUrlForLog(plan.url)} tag=${plan.srcTag}")
                reconcilePartLineage(trackId, plan)
                transport.download(plan.url, part, resumeGate, onStart, onProgress)
            }
            val ext = layout.audioExt(
                result.contentType,
                result.contentDisposition,
                result.url,
            )
            val target = layout.audioFile(trackId, ext)
            target.getParentFile()?.mkdirs()
            if (target.exists()) target.delete()
            if (!part.renameTo(target)) {
                throw IOException("rename failed: ${part.getName()} -> ${target.getName()}")
            }
            val notes = mutableListOf<String>()
            // N8：副工件 `.cover.resume`/`.lrc.resume` 同工件域——同门透传
            val coverPath = sidecars.fetchCover(trackId, track, ext, notes, resumeGate)
            val lyricsPath = sidecars.fetchLyrics(trackId, track, ext, notes, resumeGate)
            val completed = dao.completeIfRunning(
                trackId = trackId,
                filePath = layout.relative(target),
                coverPath = coverPath,
                lyricsPath = lyricsPath,
                bytes = result.bytes,
                totalBytes = result.totalBytes,
                now = clock(),
            )
            if (completed == 0) {
                // 收尾窗行被外部转移：
                // - PAUSED/QUEUED（pause→resume 连击）：音频回退 .part 保续传
                //   语义、已落位副工件清除防 DB 无引用孤儿
                // - COMPLETED（pause→resume 后另一路径已收口）：文件归属
                //   有效保留；仅命名脱钩的残件删除
                val cur = dao.byTrackId(trackId)
                if (cur?.state == DownloadState.COMPLETED) {
                    if (cur.filePath != layout.relative(target)) {
                        runCatching { target.delete() }
                    }
                } else {
                    runCatching { if (!target.renameTo(part)) target.delete() }
                    listOfNotNull(coverPath, lyricsPath)
                        .forEach { runCatching { layout.resolve(it).delete() } }
                }
                return
            }
            logger.info("下载完成 id=$trackId bytes=${result.bytes} file=${layout.relative(target)}")
            // 副工件失败备注：completeIfRunning 不写 error 列——COMPLETED
            // 稳定态上补登。D6：条件 UPDATE（WHERE state='COMPLETED'）替代
            // 旧「读-改-写」upsert——读与写之间 delete 可插队复活整行，
            // 条件写命中即写、行不在则 0，无复活窗
            if (notes.isNotEmpty()) {
                dao.noteErrorIfCompleted(trackId, notes.joinToString(";"))
            }
            trackRefs.remove(trackId)       // 终态清凭据，防只增不减
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            // pause()/cancel() 竞态：failIfActive 的 WHERE 只钉 RUNNING——
            // PAUSED/已删行写不动（返回 0），替代旧「读-改-写」复检路径
            val offline = !connectivity.isOnlineNow()
            val storage = e.isStorageFull()
            val newState = when {
                storage -> DownloadState.FAILED
                offline -> DownloadState.PAUSED       // §11.4 网络断开 → PAUSED
                else -> DownloadState.FAILED
            }
            val reason = errorReason(e, offline)
            val transitioned =
                dao.failIfActive(trackId, newState, reason, clock()) > 0
            if (transitioned) {
                // PAUSED(NETWORK) 与 FAILED 同记——断网暂停与真失败都该留痕
                logger.warn("下载中断 id=$trackId → $newState error=$reason", e)
            }
            if (transitioned && newState == DownloadState.FAILED) {
                trackRefs.remove(trackId)   // FAILED 终态清凭据
            }
        }
    }

    /**
     * `.src` 血缘门（local-file-shortcut U4）：`.part` 已存在且 `.src` 记录
     * 与本次桶不符 → 清 `.part`（前次字节前缀属他桶工件——Range 续传
     * 即跨工件拼档；`.resume` 同桶域连带清——iOS resumeData 内嵌旧请求
     * URL，续它同样拼错工件；android 无此件 delete no-op）。
     * `.src` 读径三分：缺件按 [AudioPlan.TAG_NET] 计——升级前落下的
     * `.part` 续传语义不回归；**存在但读败/空件按「恒不匹配」计**
     * （recorded=null 异桶清档——不可读≠缺席，与其赌他桶前缀混档不如
     * 保守清档重下）。随后无条件写本次桶——为下一次续跑立血缘凭据；
     * 写败分桶处置：net 计划维持静默宽容（凭据缺失只退化为缺件口径）；
     * 工件计划（`art:`/`up:`）血缘凭据立不住时 `.part` 不可证——清
     * `.part`（`.resume` 同域连带）+ 抛 IOException 归 FAILED，宁可
     * 整档重下不留写败静默混档窗。
     */
    private fun reconcilePartLineage(trackId: String, plan: AudioPlan) {
        val part = layout.partFile(trackId)
        val src = layout.srcFile(trackId)
        // 三分读径：缺件→"net"（升级前语义不回归）；存在→读回非空串；
        // 读败/空件→null=恒不匹配（不可读≠缺席——清档向保守）
        val recorded: String? = if (src.exists()) {
            runCatching { platformReadText(src).trim().takeIf { it.isNotEmpty() } }
                .getOrNull()
        } else {
            AudioPlan.TAG_NET
        }
        if (part.exists() && recorded != plan.srcTag) {
            runCatching { part.delete() }
            runCatching { layout.resumePartFile(trackId).delete() }
        }
        val written = runCatching {
            if (!layout.tmpDir.exists()) layout.tmpDir.mkdirs()
            platformWriteText(src, plan.srcTag)
        }
        if (written.isFailure && plan.isArtifactPlan) {
            // 工件桶凭据立不住——留 .part 即「下次按缺件/net 口径续传他桶
            // 前缀」混档窗：清档后抛 IOException 归 FAILED（net 计划不进
            // 此枝，宽容径不变）
            runCatching { part.delete() }
            runCatching { layout.resumePartFile(trackId).delete() }
            throw IOException("src lineage write failed: ${written.exceptionOrNull()?.message}")
        }
    }
}
