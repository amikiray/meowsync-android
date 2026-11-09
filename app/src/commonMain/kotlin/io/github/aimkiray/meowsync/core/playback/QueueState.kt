package io.github.aimkiray.meowsync.core.playback

/** §9.1 播放序：LINEAR=插入序；SHUFFLED=乱序后顺序（items 物理序即播放序） */
enum class PlaybackOrder { LINEAR, SHUFFLED }

/** §9.1 循环：NONE→REPEAT_MODE_OFF / ALL→REPEAT_MODE_ALL / ONE→REPEAT_MODE_ONE */
enum class LoopMode { NONE, ALL, ONE }

/**
 * §9.1 队列状态（唯一事实源）。`items` 是**有效播放序**——`items[i]` 即「第 i 个播的」，
 * ExoPlayer media item 列表与之一一对应（单一索引空间，`shuffleModeEnabled` 恒 false）。
 *
 * `nextUpIds` 是 NextUp 区段的**一等公民身份集合**（成员 `queueId`，身份即
 * 集合相等性）——不变式：成员在 `items` 中连续紧随 `currentIndex` 之后
 *（窗口 = `items[currentIndex+1 .. +nextUpIds.size)`），由 QueueManager 各
 * 编辑算子按集合语义维护——含 `nextUpAfterAdvance` 的 delta<0 回退/回卷支
 * 按新窗口位次重建成员（F-01/F-03 收口：窗口随 currentIndex 滑动，滞留
 * 成员不可游离窗外）；`nextUp`/`mainQueue` 皆按 items 序过滤派生，不变式
 * 成立时逐位等价于窗口切片。快照持久层仅存计数（`QueueSnapshot.VERSION=1`
 * 格式不变），`restoreSnapshot` 按窗口位次把成员 queueId 映射回集合——
 * 持久化即归一（F-05 记档）。
 */
data class QueueState(
    val items: List<QueueItem> = emptyList(),
    val currentIndex: Int = -1,            // items 下标；空队列 -1
    val nextUpIds: Set<Long> = emptySet(), // NextUp 成员 queueId 集合（窗口成员身份）
    val order: PlaybackOrder = PlaybackOrder.LINEAR,
    // loopMode 字段默认 NONE 是「settings 偏好 collect 落定前」的瞬态占位
    //（QueueState.EMPTY 同理）——出厂用户默认的真源是
    // SettingsRepository.DEFAULT_LOOP_MODE（=ALL），勿以本初值推断出厂模式
    val loopMode: LoopMode = LoopMode.NONE,
    val source: QueueSource? = null,       // 队列创建来源
    val revision: Long = 0,                // 变更计数（UI 重组锚）
) {
    val previousCount: Int get() = currentIndex.coerceAtLeast(0)
    val current: QueueItem? get() = items.getOrNull(currentIndex)
    /** NextUp 区段长度——身份集合大小的投影（与旧 `nextUpCount` 字段同值口径） */
    val nextUpCount: Int get() = nextUpIds.size
    val nextUp: List<QueueItem>
        get() = items.filter { it.queueId in nextUpIds }
    val mainQueue: List<QueueItem>
        get() = items
            .drop((currentIndex + 1).coerceAtLeast(0))
            .filterNot { it.queueId in nextUpIds }

    companion object { val EMPTY = QueueState() }
}
