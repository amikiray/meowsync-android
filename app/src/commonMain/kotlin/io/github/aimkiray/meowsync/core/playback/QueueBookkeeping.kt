package io.github.aimkiray.meowsync.core.playback

import io.github.aimkiray.meowsync.core.data.SettingsRepository
import io.github.aimkiray.meowsync.core.model.Track

/**
 * `QueueManager` 簿记面——QueueItem 身份分配、NextUp 窗口成员维护、
 * loopMode 双向映射、容量闸、播放意图判定、封面补缺合并、registry 同步。
 * 全部 `internal`、无 I/O；`QueueOps.kt` 纯函数范式同构（本面偏「状态
 * 搬运的簿记算术」，`QueueOps` 偏「队列语义裁决」）。
 */

// ── QueueItem 身份簿记 ──

/**
 * `queueId`/`seq` 水位分配器——队列条目身份唯一事实源（单调自增）。
 * 全部分配点均在 `QueueManager.mutex` 临界区内（与原裸字段位序一致）；
 * 快照恢复后按已占水位抬高——新分配不得撞恢复载荷。
 */
internal class QueueIdAllocator {
    private var nextQueueId = 1L
    private var nextSeq = 1L

    /** 按入队序铸一批新条目（queueId/seq 逐条单调递增） */
    fun mint(tracks: List<Track>, source: QueueSource): List<QueueItem> =
        tracks.map { QueueItem(nextQueueId++, nextSeq++, it, source) }

    /** 快照恢复：已占 queueId/seq 水位抬高。前提：`items` 非空（调用方已闸空快照） */
    fun reserveExisting(items: List<QueueItem>) {
        nextQueueId = maxOf(nextQueueId, items.maxOf { it.queueId } + 1)
        nextSeq = maxOf(nextSeq, items.maxOf { it.seq } + 1)
    }
}

// ── NextUp 窗口簿记 ──

/**
 * 前进到 `newIndex` 后的 NextUp 成员集（delta==0 各调用点已先行短路）：
 * - `delta > 0` 消费窗口前 `min(|ids|, delta)` 个成员——窗口收缩防主队列项
 *   被吸入（集合语义 = 被消费成员 queueId 出集；窗口不变式下 `s.nextUp`
 *   即窗口连续段，`drop(delta)` 按播放序从头出列）；
 * - `delta < 0`（skipToPrevious/playAt 倒退/playAtQueueId/skipByOffset
 *   负回卷/REPEAT_ALL 队尾回卷——attached 经 transition 回调、unattached
 *   经 playAtLocked/skipByOffsetLocked 同函数）按**新窗口位次重建**：
 *   成员 = `items[newIndex+1 .. newIndex+|ids|)` 内条目的 queueId——
 *   回退越过、重新领先的 `items[newIndex+1 .. s.currentIndex]` 区段曲
 *   落入窗口头者补回集，仍在窗口余段的旧成员保留，滑出窗口的旧成员出集
 *  （=旧「窗口即计数切片」投影语义逐位恢复，F-01）。不清集合原样沿用会让
 *   滞留成员与新 currentIndex 之间隔入非成员，破「成员=紧随 currentIndex
 *   的连续前缀」不变式——`clearNextUp` 的 player 位段删除赖此对齐
 *  （否则 state 身份删 / player 位段删双轨错位 → 槽位永久 desync）。
 */
internal fun nextUpAfterAdvance(s: QueueState, newIndex: Int): Set<Long> {
    val delta = newIndex - s.currentIndex
    return if (delta > 0) {
        s.nextUp.drop(delta).mapTo(LinkedHashSet()) { it.queueId }
    } else {
        s.items.drop(newIndex + 1).take(s.nextUpIds.size)
            .mapTo(LinkedHashSet()) { it.queueId }
    }
}

/**
 * 前进/回退 transition 的整态投影：`newIndex` 先双侧夹取（§9.3 越界防御——
 * 空表夹 -1，与播放器侧口径一致），同下标 → 原实例返回（零增量不发射，
 * attached `seekToIndex` 同值无事件/unattached 同 index 不增 revision 的
 * 口径天然由「返回 this」兑现）；异下标 → currentIndex 落定 + NextUp 窗口
 * 随动重建 + revision 递推。attached（onItemTransition CAS）与 unattached
 * （playAt/skipByOffset 锁内直写）路径共用同一投影。
 */
internal fun QueueState.afterAdvanceTo(newIndex: Int): QueueState {
    val idx = if (items.isEmpty()) -1 else newIndex.coerceIn(0, items.size - 1)
    return if (idx == currentIndex) {
        this
    } else {
        // §9.4 前进 transition 消费 NextUp：窗口随 currentIndex 前移收缩
        copy(
            currentIndex = idx,
            nextUpIds = nextUpAfterAdvance(this, idx),
            revision = revision + 1,
        )
    }
}

// ── `_poll` 心跳样本属主簿记 ──

/**
 * `_poll` 心跳样本的属主判据（属主闸纯函——android 内环 `emitPoll` 写口
 * 的 `owned` 证据件）：**双件证**——
 * - `items[playerIndex]` 判「镜像样本落在哪一格」：`currentMediaItemIndex`
 *   与 `items` 一一对应（单一索引空间 §9.2，shuffle 恒 false）；
 * - `items[playerIndex].track.id == playerMediaId` 兜「整列重建同下标异曲」
 *   窗——`items` 已覆写而新 `queueId` 会误放行旧曲位置；同 `track.id` 双份
 *   入队则由 index+queueId 联合区分（mediaId 不可独任——`QueueItem.kt:6`
 *   的 queueId 实例唯一语义先例）。
 *
 * `INDEX_UNSET(-1)`/越界、`current` 为 null、`playerMediaId` 为 null 一律
 * `getOrNull`→null → false（安全向：无 owned 误放路径，双件证全过才放行）。
 */
internal fun pollSampleOwned(
    state: QueueState,
    playerIndex: Int,
    playerMediaId: String?,
): Boolean {
    val current = state.current ?: return false
    val sampled = state.items.getOrNull(playerIndex) ?: return false
    return sampled.queueId == current.queueId && sampled.track.id == playerMediaId
}

/**
 * `insertAtLocked` 的 NextUp 成员簿记（`countsAsNextUp` 语义）：
 * - 非 NextUp 插入 → 集合原样沿用；
 * - 空队列（currentIndex=-1）首项提升为 current，其余 n-1 项留在 NextUp
 *  （旧 `nextUpCount = n-1` 的集合表达）；
 * - 非空队列 → 集合 `+` = 旧 `+n`：并入序按物理落点保序——窗口头插入
 *   新块居前（addNext: at=cur+1）、尾追加居后；消费面皆按 items 序过滤，
 *   序仅保持与物理段一致的直读性。
 */
internal fun nextUpIdsAfterInsert(
    currentIndex: Int,
    nextUpIds: Set<Long>,
    insertAt: Int,
    newItems: List<QueueItem>,
    countsAsNextUp: Boolean,
): Set<Long> = when {
    !countsAsNextUp -> nextUpIds
    currentIndex < 0 -> newItems.drop(1).mapTo(LinkedHashSet()) { it.queueId }
    else -> {
        val newIds = newItems.mapTo(LinkedHashSet()) { it.queueId }
        if (insertAt <= currentIndex + 1) newIds + nextUpIds else nextUpIds + newIds
    }
}

// ── 插入位/容量簿记 ──

/** `addNext` 落点 = `currentIndex+1`（空队列夹 0） */
internal fun nextInsertIndex(currentIndex: Int): Int = (currentIndex + 1).coerceAtLeast(0)

/**
 * §9.2 容量闸：`add` 项写入前校验 `QueueManager.MAX_QUEUE_SIZE` 上限，
 * 超限抛 `QueueFullException`。`replacingUpcoming` 的 base 只计
 * previous+current（`replaceUpcoming` 会先清掉后续再追加）。
 */
internal fun ensureQueueCapacity(
    state: QueueState,
    add: Int,
    replacingUpcoming: Boolean = false,
) {
    val base = if (replacingUpcoming) {
        state.currentIndex + 1                        // replaceUpcoming 只保留 previous+current
    } else {
        state.items.size
    }
    if (base + add > QueueManager.MAX_QUEUE_SIZE) throw QueueFullException()
}

// ── loopMode 双向映射簿记 ──

/** `LoopMode` → `QueuePlayer.REPEAT_MODE_*` 派生投影 */
internal fun repeatModeFor(mode: LoopMode): Int = when (mode) {
    LoopMode.NONE -> QueuePlayer.REPEAT_OFF
    LoopMode.ALL -> QueuePlayer.REPEAT_ALL
    LoopMode.ONE -> QueuePlayer.REPEAT_ONE
}

/** `player.repeatMode` → loopMode 镜像（B3 回写链逆映射；未知值兜底 NONE） */
internal fun loopModeFor(repeatMode: Int): LoopMode = when (repeatMode) {
    QueuePlayer.REPEAT_ALL -> LoopMode.ALL
    QueuePlayer.REPEAT_ONE -> LoopMode.ONE
    else -> LoopMode.NONE
}

/**
 * `settings.loopMode` 串（`LoopMode.name`；repo 读口已白名单自愈）→ 枚举——
 * 三层兜底：**原串名 → 出厂默认（`SettingsRepository.DEFAULT_LOOP_MODE`）→
 * `NONE` 终极**。出厂默认串自身若漂成非枚举名（`valueOf` 会 IAE）也回落
 * NONE 而非抛穿——与 repo 读口「未写/脏值→默认」同口径。调用面的串源
 * 在 repo 读口之后，理论不可达——本函数是防漂移第二闸。
 */
internal fun String?.toLoopModeOrDefault(): LoopMode =
    LoopMode.entries.firstOrNull { it.name == this }
        ?: LoopMode.entries.firstOrNull { it.name == SettingsRepository.DEFAULT_LOOP_MODE }
        ?: LoopMode.NONE

// ── 播放意图与重放判定 ──

/**
 * `play()` 幂等闸：意图已播且播放器认账——不重复下发/调度（缓冲期连点
 * 防抖）。ENDED 不算播放中：ExoPlayer 播完仍留 pWR=true（media3
 * `shouldShowPlayButton` 同口径——ENDED/IDLE 按非播放态处理）。
 */
internal fun playAlreadyEffective(p: QueuePlayer?, shouldBePlaying: Boolean): Boolean =
    p != null && p.playWhenReady &&
        p.playbackState != QueuePlayer.STATE_ENDED && shouldBePlaying

/** `pause()` 幂等闸：pWR 已 false 且记账已 false → 纯 no-op */
internal fun pauseAlreadyEffective(p: QueuePlayer?, shouldBePlaying: Boolean): Boolean =
    p != null && !p.playWhenReady && !shouldBePlaying

/**
 * `togglePlayPause` 意图判据（P1）：按播放意图（playWhenReady）而非
 * isPlaying——缓冲期 isPlaying=false 不再把暂停意图误翻成 play（死窗
 * 消除）；ENDED 态 pWR 残留 true 但已是播完事实——与图标「显示▶点下
 * 必 play」闭环。未挂接期落回 `shouldBePlaying` 记账位（detach 态的
 * 意图语义同构）。
 */
internal fun effectivePlayingIntent(p: QueuePlayer?, shouldBePlaying: Boolean): Boolean =
    p?.let {
        it.playWhenReady && it.playbackState != QueuePlayer.STATE_ENDED
    } ?: shouldBePlaying

/**
 * ENDED 复活前置：平台 `play()` 于 ENDED 是 no-op（media3
 * play≡setPlayWhenReady(true) 不动 ENDED；FakeQueuePlayer 同语义记
 * `play-ended-stuck`）——先 seek 回**队首**再播（B1 产品决策：
 * 队尾播完后按播放 = 整队从头重播，非 media3 默认的当前项/尾曲重播；
 * 单曲队列 index0=同曲语义不变）。回落点由 `QueueOps.endedReplayIndex`
 * 单源裁决——iOS `play()` 的 activateAndReport 支与
 * `ExoQueuePlayer.play()` 内部 ENDED 兜底（防直调漏网）同口径。
 */
internal fun QueuePlayer.playOrRestartEnded() {
    QueueOps.endedReplayIndex(
        replayAllowed = playbackState == QueuePlayer.STATE_ENDED,
        hasCurrent = currentIndex >= 0,
    )?.let { seekToIndex(it, 0) }
    play()
}

// ── 封面补缺簿记（PlayingTrackCoverHydrator 消费面）──

/**
 * `updateTrack` 的队列内封面补缺（**fill-missing**）：对每个同 `track.id`
 * 条目以**当前存储实例**为基 `PlayingTrackCoverHydrator.mergeCover` 补缺
 *（al/album/picUrl 只补不覆盖，非封面字段从不回灌）：水合在途期间队列若被
 * `playQueue` 富实例重建，陈旧供体的空字段不会回退已富字段。
 *
 * 命中 id 但全部命中项零增量 → `null`（零变更不发射——revision 空转会
 * 白扰 UI 重组）。前提：调用方已确认 `items` 含 donor.id——「队列未含
 * 该 id」（matched 位）与「零增量」是两件事，前者判别归调用方。
 */
internal fun QueueState.mergedWithCovers(donor: Track): QueueState? {
    var changed = false
    val merged = items.map { item ->
        if (item.track.id != donor.id) return@map item
        val healed = PlayingTrackCoverHydrator.mergeCover(item.track, donor)
            ?: return@map item
        changed = true
        item.copy(track = healed)
    }
    return if (changed) copy(items = merged, revision = revision + 1) else null
}

/** `updateTrack` 的 registry 半支：现存条目为基同口径补缺，陈旧供体不回退已富字段 */
internal fun TrackRegistry.mergeCoverInto(donor: Track) {
    val cur = get(donor.id)
    put(
        if (cur == null) donor
        else PlayingTrackCoverHydrator.mergeCover(cur, donor) ?: cur,
    )
}

/** 队列重建/恢复后 registry 重置为队列曲目集（putAll + 孤儿 retainOnly 同批） */
internal fun TrackRegistry.resetWith(items: List<QueueItem>) {
    putAll(items.map { it.track })
    retainOnly(items.mapTo(HashSet()) { it.track.id })
}
