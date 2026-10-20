package io.github.aimkiray.meowsync.core.data

import androidx.room.TypeConverter

/**
 * §11.4 `downloads.state` 取值域——词表密封为枚举（DB 列仍 TEXT，schema
 * 零改动）：`DownloadEntity.state` 直承本类型，列面往返由
 * [DownloadStateConverters] codec 承载，非法词在 Kotlin 面不可构造。
 *
 * ## 词表（5 词——CANCELLED 幽灵态已收口）
 *
 * 历史常量表声明的 `CANCELLED` 是幽灵态：全仓 0 个生产写点——取消语义
 * 实线为 `cancel`/`cancelAll`/`purgeForServerSwitch` 的**物理删行+删工件**
 * （`TrackDownloadManager.cancel`），无迁移抵达。本批自词表移除：新词
 * 在 Kotlin 面不可构造；存量库若残有 `"CANCELLED"`/未知字面量，codec
 * 坍缩为 [FAILED]（终态可重试可删——不复活不崩读）。
 *
 * ## 实测迁移表（活迁移 10 条——与实线逐点核对，非 SPEC 旧图 7 条）
 *
 * | 迁移 | 产出位点 |
 * |---|---|
 * | ∅ → QUEUED | `TrackDownloadManager.enqueueInternal` 建行 upsert |
 * | FAILED → QUEUED | `resume`/`retryFailed`/`enqueueInternal` 重排队 |
 * | PAUSED → QUEUED | `resume`/`onOnline` 断网恢复（error=NETWORK 限定）/重排队 |
 * | COMPLETED → QUEUED | D9 自愈：`enqueueInternal` 行在件亡重排队 |
 * | QUEUED → RUNNING | `DownloadDao.markRunningIfQueued`（CAS 夺行） |
 * | QUEUED → PAUSED | `DownloadDao.pauseIfActive` |
 * | RUNNING → PAUSED | `pauseIfActive` / `failIfActive`（断网 error=NETWORK） |
 * | RUNNING → COMPLETED | `DownloadDao.completeIfRunning` |
 * | RUNNING → FAILED | `DownloadDao.failIfActive` |
 * | RUNNING → QUEUED | `DownloadDao.recoverStaleRunning`（冷启动残留回队） |
 *
 * 契约保留迁移（[CONTRACT_ONLY_TRANSITIONS]）：`markComplete` 的
 * PAUSED→COMPLETED / FAILED→COMPLETED——无生产调用方，仅
 * `LocalFileLocator` 契约实现存在，非活路径。
 *
 * 取消不是状态迁移：任意态 → 行物理删除（见上「词表」节）。
 *
 * ## 正交字段不变量（显式化——原 `state: String`+散列字段可表达非法组合）
 *
 * | state | filePath | error | progress |
 * |---|---|---|---|
 * | QUEUED | null | null | 0..1（.part 续传快照可非 0） |
 * | RUNNING | null | null | 0..1（totalBytes=null 时 UI 走不定态哨兵） |
 * | PAUSED | null | null / `"NETWORK"`（仅此二词——手停 null、断网 NETWORK） | 0..1 |
 * | COMPLETED | 非空（`completeIfRunning` 形参非空强制；外删由 D9 存在性自愈） | null / `cover:*`·`lrc:*` 副工件备注 | 1.0 |
 * | FAILED | null | 归因词表（`errorReason`：AUTH / HTTP_n / UNPLAYABLE:‹reason› / IO:‹brief› / INSUFFICIENT_STORAGE / ERR:‹x›） | 0..1 |
 *
 * 消费侧按态分发在 `toRowUi`（FAILED/PAUSED→errorText 红字槽、
 * COMPLETED→noteText 低度槽）——非法组合不入屏。
 */
enum class DownloadState(
    /** DB 列面字面量（wire）——与历史 `DownloadStates` 常量表逐字同值 */
    val wire: String,
) {
    QUEUED("QUEUED"),
    RUNNING("RUNNING"),
    PAUSED("PAUSED"),
    COMPLETED("COMPLETED"),
    FAILED("FAILED"),
    ;

    companion object {
        /**
         * wire → 枚举；未知/死词（含历史 `"CANCELLED"`）→ null。
         * 读库经 [DownloadStateConverters.fromWire]——未知词坍缩 FAILED，
         * 本函数只产可判空的原貌解码。
         */
        fun fromWire(raw: String?): DownloadState? =
            entries.firstOrNull { it.wire == raw }

        /** 一条状态迁移（[from]==null = 无前行的新建行写入） */
        data class Transition(val from: DownloadState?, val to: DownloadState)

        /** 活迁移表（生产可达 10 条——表内位点见类级 KDoc；`DownloadStateVocabularyTest` 钉死） */
        val LIVE_TRANSITIONS: Set<Transition> = setOf(
            Transition(null, QUEUED),
            Transition(FAILED, QUEUED),
            Transition(PAUSED, QUEUED),
            Transition(COMPLETED, QUEUED),
            Transition(QUEUED, RUNNING),
            Transition(QUEUED, PAUSED),
            Transition(RUNNING, PAUSED),
            Transition(RUNNING, COMPLETED),
            Transition(RUNNING, FAILED),
            Transition(RUNNING, QUEUED),
        )

        /**
         * 契约保留迁移（0 生产调用方）：`markComplete` 仅 `LocalFileLocator`
         * 契约实现——worker 收口走 `completeIfRunning` 条件写；钉表防
         * 「实线迁移数」口径再与 SPEC 漂移。
         */
        val CONTRACT_ONLY_TRANSITIONS: Set<Transition> = setOf(
            Transition(PAUSED, COMPLETED),
            Transition(FAILED, COMPLETED),
        )
    }
}

/**
 * Room TEXT ↔ [DownloadState] codec——列面 schema 不变（`state` 仍 TEXT）。
 * 解码宽容：历史死词/未知字面量（如 `"CANCELLED"`）坍缩 [FAILED]——
 * 终态可重试可删，胜过硬编码 `valueOf` 崩读整表。
 */
class DownloadStateConverters {
    @TypeConverter
    fun stateToWire(state: DownloadState): String = state.wire

    @TypeConverter
    fun wireToState(raw: String): DownloadState =
        DownloadState.fromWire(raw) ?: DownloadState.FAILED
}
