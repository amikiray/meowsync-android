package io.github.aimkiray.meowsync.core.download

import io.github.aimkiray.meowsync.core.data.DownloadDao
import io.github.aimkiray.meowsync.core.data.DownloadState
import io.github.aimkiray.meowsync.core.model.Track
import io.github.aimkiray.meowsync.core.playback.ServerArtifactProber
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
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
        if (dao.markRunningIfQueued(trackId, claimStamp) == 0) {
            if (dao.byTrackId(trackId) == null) trackRefs.remove(trackId)
            return
        }
        val row = dao.byTrackId(trackId)
        try {
            val track = trackRefs[trackId]
            var plan = planResolver.audioUrl(trackId, track)
            logger.info("下载开始 url=${redactUrlForLog(plan.url)} artifact=${plan.isArtifactPlan}")
            val part = layout.partFile(trackId)
            val lineageStatus = reconcilePartLineage(trackId, plan)
            var resumeGate = lineageStatus.gate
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
                    val startsOver = total == remaining
                    if (startsOver) progress.evict(trackId)
                    dao.updateProgressIfRunning(
                        trackId, if (startsOver) 0f else it.progress, if (startsOver) 0L else it.bytes, total,
                    )
                }
            }
            val onProgress: suspend (Long, Long?) -> Unit =
                { bytes, total -> progress.persist(trackId, bytes, total) }
            suspend fun transfer(): DownloadResult = try {
                transport.download(plan.url, part, resumeGate, onStart, onProgress).also {
                    it.requireComplete(layout.partFile(trackId))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (e is DownloadLengthException || resumeGate.lineage.read() == null) {
                    resetParts(trackId, resumeGate.lineage)
                }
                throw e
            }
            val result = if (lineageStatus.alreadyCompleteBytes != null) {
                DownloadResult(
                    bytes = lineageStatus.alreadyCompleteBytes,
                    totalBytes = lineageStatus.alreadyCompleteBytes,
                    contentType = null,
                    contentDisposition = null,
                    url = plan.url,
                )
            } else {
                try {
                    transfer()
                } catch (e: DownloadHttpException) {
                    if (e.code != 404 || !plan.isArtifactPlan) throw e
                    resetParts(trackId, resumeGate.lineage)
                    artifactProber?.forget(trackId)
                    plan = planResolver.audioUrl(trackId, track)
                    logger.info("工件 404 重 plan url=${redactUrlForLog(plan.url)}")
                    resumeGate = reconcilePartLineage(trackId, plan).gate
                    transfer()
                }
            }
            val ext = lineageStatus.alreadyCompleteExt ?: layout.audioExt(
                result.contentType,
                result.contentDisposition,
                result.url,
            ).also { resolvedExt ->
                // 副工件阶段可能被暂停/取消：把已解析的真实音频扩展名写入 lineage，避免复下无后缀 URL 时误回退 .mp3
                runCatching { resumeGate.lineage.recordExt(resolvedExt) }
            }
            val target = layout.audioFile(trackId, ext)
            val targetPath = layout.relative(target)
            var placedCover: String? = null
            var placedLyrics: String? = null
            var renamedToTarget = false
            var finalized = false
            try {
                // Fetch cancellable sidecars BEFORE renaming .part -> target so a pause/cancel
                // during cover/lyrics I/O keeps the completed audio safely in .part for instant resume.
                val notes = mutableListOf<String>()
                placedCover = sidecars.fetchCover(trackId, track, ext, notes)
                placedLyrics = sidecars.fetchLyrics(trackId, track, ext, notes)
                currentCoroutineContext().ensureActive()
                if (!part.renameTo(target)) {
                    throw IOException("rename failed: ${part.getName()} -> ${target.getName()}")
                }
                renamedToTarget = true
                // 落位后本地 SQLite 提交与对账不可被取消劈开，避免 completeIfRunning 已提交
                // 却抛 CancellationException 导致 finally 把 audio 回迁 .part 并删掉副件留下幽灵行。
                withContext(NonCancellable) {
                    val completed = dao.completeIfRunning(
                        trackId = trackId,
                        filePath = targetPath,
                        coverPath = placedCover,
                        lyricsPath = placedLyrics,
                        bytes = result.bytes,
                        totalBytes = result.totalBytes,
                        now = clock(),
                    )
                    if (completed == 0) {
                        val cur = dao.byTrackId(trackId)
                        if (cur?.state == DownloadState.COMPLETED) {
                            if (cur.filePath != targetPath) {
                                runCatching { target.delete() }
                            }
                            if (placedCover != null && placedCover != cur.coverPath) {
                                runCatching { layout.resolve(placedCover)?.delete() }
                            }
                            if (placedLyrics != null && placedLyrics != cur.lyricsPath) {
                                runCatching { layout.resolve(placedLyrics)?.delete() }
                            }
                        } else if (cur == null) {
                            runCatching { target.delete() }
                            listOfNotNull(placedCover, placedLyrics)
                                .forEach { runCatching { layout.resolve(it)?.delete() } }
                        } else {
                            runCatching { if (!target.renameTo(part)) target.delete() }
                            listOfNotNull(placedCover, placedLyrics)
                                .forEach { runCatching { layout.resolve(it)?.delete() } }
                        }
                        finalized = true
                        return@withContext
                    }
                    finalized = true
                    runCatching { resumeGate.lineage.clear() }
                    logger.info("下载完成 bytes=${result.bytes}")
                    if (notes.isNotEmpty()) {
                        runCatching { dao.noteErrorIfCompleted(trackId, notes.joinToString(";")) }
                    }
                    trackRefs.remove(trackId)       // 终态清凭据，防只增不减
                }
            } finally {
                if (!finalized) {
                    if (renamedToTarget) {
                        runCatching { if (!target.renameTo(part)) target.delete() }
                    }
                    listOfNotNull(placedCover, placedLyrics)
                        .forEach { runCatching { layout.resolve(it)?.delete() } }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            // pause()/cancel() 竞态：failIfActive 的 WHERE 只钉 RUNNING——
            // PAUSED/已删行写不动（返回 0），替代旧「读-改-写」复检路径
            val offline = !connectivity.isOnlineNow()
            val storage = e.isStorageFull()
            // 确定性错误（存储不足 / 服务端 HTTP 响应 / 不可播异常）优先于离线态，
            // 避免把 401 AUTH 或 UNPLAYABLE 误写为可自动续跑的 PAUSED(NETWORK)
            val deterministicFailure = storage ||
                e is DownloadHttpException ||
                e is DownloadUnplayableException
            val newState = when {
                deterministicFailure -> DownloadState.FAILED
                offline -> DownloadState.PAUSED       // §11.4 网络断开 → PAUSED
                else -> DownloadState.FAILED
            }
            val reason = errorReason(e, offline)
            val transitioned =
                dao.failIfActive(trackId, newState, reason, clock()) > 0
            if (transitioned) {
                // PAUSED(NETWORK) 与 FAILED 同记——断网暂停与真失败都该留痕
                // The persisted reason may carry retry details; only its fixed category goes to logs.
                logger.warn("下载中断 → $newState error=${reason.substringBefore(':')}")
            }
            if (transitioned && newState == DownloadState.FAILED) {
                trackRefs.remove(trackId)   // FAILED 终态清凭据
            }
        }
    }

    private data class PartLineageStatus(
        val gate: DownloadResumeGate,
        val alreadyCompleteBytes: Long? = null,
        val alreadyCompleteExt: String? = null,
    )

    private suspend fun reconcilePartLineage(trackId: String, plan: AudioPlan): PartLineageStatus {
        val lineage = DownloadLineage(layout.srcFile(trackId), plan.lineageKey())
        // URLSession resumeData does not expose a validator bound to this plan.
        layout.resumePartFile(trackId).removeDownloadPart()
        val size = layout.partFile(trackId).diskLength() ?: 0L
        val validator = lineage.read()
        val completeExt = validator?.ext ?: layout.extFromUrl(plan.url)
        // 100% 已下载完的 .part（如在副工件拉取或落位前暂停/取消）仅在扩展名明确时直接复用，否则清档重下以拿响应头扩展名
        if (validator != null && validator.total != null && size > 0L && size == validator.total && completeExt != null) {
            return PartLineageStatus(
                gate = DownloadResumeGate(lineage),
                alreadyCompleteBytes = size,
                alreadyCompleteExt = completeExt,
            )
        }
        if (validator == null || size <= 0 || (validator.total != null && size >= validator.total)) {
            resetParts(trackId, lineage)
            dao.updateProgressIfRunning(trackId, 0f, 0L, null)
            progress.evict(trackId)
        }
        return PartLineageStatus(DownloadResumeGate(lineage))
    }

    private fun resetParts(trackId: String, lineage: DownloadLineage) {
        lineage.clear()
        layout.partFile(trackId).removeDownloadPart()
        layout.resumePartFile(trackId).removeDownloadPart()
    }
}
