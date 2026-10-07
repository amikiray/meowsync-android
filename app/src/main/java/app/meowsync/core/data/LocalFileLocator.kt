package app.meowsync.core.data

import java.io.File
import kotlinx.coroutines.flow.Flow

/**
 * §7.3 `LocalFileLocator`——接口归 U2，实现归 U4（`TrackDownloadManager` 经
 * `@Binds` 绑定）。U3 `StreamUrlResolver` 的离线优先依赖此口（§8.6）。
 *
 * 返回 `File` 为本地下载工件（`filesDir/downloads/<trackId>.<ext>[.cover|.lrc]`，
 * §11.3）；实现侧口径：COMPLETED 行 + 文件存在才命中。
 */
interface LocalFileLocator {
    /** 音频工件（COMPLETED 且文件存在）；null = 未下载/未完成 */
    suspend fun audioFile(trackId: String): File?

    /** 封面工件（`.cover` 副件）；无封面曲返回 null */
    suspend fun coverFile(trackId: String): File?

    /** 歌词工件（`.lrc` 副件）；无词曲返回 null */
    suspend fun lyricsFile(trackId: String): File?

    /** 清单查询：downloads 单行（任意状态） */
    suspend fun entry(trackId: String): DownloadEntity?

    /** 清单查询：downloads 全表流（下载管理屏 §11.5） */
    fun observeDownloads(): Flow<List<DownloadEntity>>

    /** 完成登记：state=COMPLETED + downloadedAt（U4 下载收口时调用） */
    suspend fun markComplete(trackId: String)
}
