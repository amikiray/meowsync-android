package io.github.aimkiray.meowsync.feature.home

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.unit.dp
import io.github.aimkiray.meowsync.core.model.ServerPlaylist
import io.github.aimkiray.meowsync.core.util.ServerProvenance
import io.github.aimkiray.meowsync.core.util.coverThumbUrl
import io.github.aimkiray.meowsync.core.util.provenance
import io.github.aimkiray.meowsync.core.util.refreshableByUpstream
import io.github.aimkiray.meowsync.feature.playlist.PlaylistIdCodec
import io.github.aimkiray.meowsync.ui.adaptive.AdaptiveWidths
import io.github.aimkiray.meowsync.ui.adaptive.centeredSideInset
import io.github.aimkiray.meowsync.ui.components.CoverImage
import io.github.aimkiray.meowsync.ui.components.ErrorState
import io.github.aimkiray.meowsync.ui.components.LoadingBox
import io.github.aimkiray.meowsync.ui.components.LocalServerUrlProvider
import io.github.aimkiray.meowsync.ui.components.PixelTag
import io.github.aimkiray.meowsync.ui.components.ScreenState
import io.github.aimkiray.meowsync.ui.ipod.LocalIpodColors
import io.github.aimkiray.meowsync.ui.ipod.isIpodChrome
import io.github.aimkiray.meowsync.ui.pixel.PixelButton
import io.github.aimkiray.meowsync.ui.pixel.PixelButtonSize
import io.github.aimkiray.meowsync.ui.pixel.PixelButtonVariant
import io.github.aimkiray.meowsync.ui.pixel.PixelColors
import io.github.aimkiray.meowsync.ui.pixel.PixelCornerShape
import io.github.aimkiray.meowsync.ui.pixel.PixelDialog
import io.github.aimkiray.meowsync.ui.pixel.PixelEmptyState
import io.github.aimkiray.meowsync.ui.pixel.PixelIconButton
import io.github.aimkiray.meowsync.ui.pixel.PixelIcons
import io.github.aimkiray.meowsync.ui.pixel.PixelListItem
import io.github.aimkiray.meowsync.ui.pixel.PixelLoader
import io.github.aimkiray.meowsync.ui.pixel.PixelLoaderStyle
import io.github.aimkiray.meowsync.ui.pixel.PixelMenuItem

/**
 * §13.4/§6.5 archives tab：固定区块头「已下载」+「导入」`PixelButton(Small)`
 * （原 FAB 导入入口迁入，三态下恒可达）；`GET /playlists` 渲染为
 * `PixelListItem` 行（leading 封面块 + 歌单名 marquee + 曲数 caption +
 * trailing 出处徽标/已下载徽标/⋮ 菜单）。行点击 → `srv_<dbId>`；行尾菜单：
 * 「从网易云重新拉取」（仅 `refreshableByUpstream` 数字 nid 行）/「下载到本机」/
 * 「删除歌单」（uploads 伪单隐藏，`PixelDialog` 轻确认——srv_ 删除级联清
 * 服务器已下载文件）。下拉 = `onPullRefresh`（重拉 /playlists）。导入对话框在 HomeScreen。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ArchivesTab(
    state: ScreenState<List<ServerPlaylist>>,
    downloadedCounts: Map<String, Int>,
    busy: Boolean = false,
    pullRefreshing: Boolean,
    onPullRefresh: () -> Unit,
    onImport: () -> Unit,
    onOpenPlaylist: (String) -> Unit,
    onRetry: () -> Unit,
    onRefreshRow: (ServerPlaylist) -> Unit,
    onDeleteRow: (ServerPlaylist) -> Unit,
    onDownloadAll: (ServerPlaylist) -> Unit,
    header: (@Composable () -> Unit)? = null,
) {
    // rememberLazyListState = rememberSaveable 底座：tab 来回切不丢滚动位置
    val listState = rememberLazyListState()
    // S16：rememberSaveable——进程回收/配置变更不丢挂起确认；ServerPlaylist
    // 非 Bundle 可存，只持 dbId、渲染时回查 Ready 列表（行消失自清）
    var pendingDeleteId by rememberSaveable { mutableStateOf<Long?>(null) }
    val refreshState = rememberPullToRefreshState()
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val side = centeredSideInset(maxWidth, AdaptiveWidths.List)
        Column(Modifier.fillMaxSize()) {
            if (!isIpodChrome()) {
            HomeSectionHeader(
                title = "已下载",
                caption = "服务端歌单 · 导入或随下载产生",
                modifier = Modifier.padding(
                    start = 12.dp + side,
                    end = 12.dp + side,
                    top = 8.dp,
                    bottom = 4.dp,
                ),
            ) {
                PixelButton(
                    label = "导入",
                    onClick = onImport,
                    size = PixelButtonSize.Small,
                    variant = PixelButtonVariant.Outline,
                )
            }
            }
            PullToRefreshBox(
                isRefreshing = pullRefreshing,
                onRefresh = onPullRefresh,
                state = refreshState,
                modifier = Modifier.weight(1f).fillMaxWidth(),
                indicator = {
                    // 与 LibraryTab 同口径：PixelLoader 步进菊花（拉动中/刷新中可见）
                    if (pullRefreshing || refreshState.distanceFraction > 0f) {
                        PixelLoader(
                            style = PixelLoaderStyle.Spin,
                            modifier = Modifier.align(Alignment.TopCenter),
                        )
                    }
                },
            ) {
                // Loading/Error/空态一律作 item 落进 LazyColumn——PullToRefreshBox
                // 下拉手势依赖可滚子项，异常态同样要可下拉触发重拉恢复
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(horizontal = side),
                ) {
                    header?.let { slot ->
                        item(key = "ipod_home_chooser") { slot() }
                    }
                    when (val s = state) {
                        ScreenState.Loading -> item(key = "loading") {
                            LoadingBox(Modifier.fillParentMaxSize())
                        }
                        is ScreenState.Error -> item(key = "error") {
                            ErrorState(
                                message = s.message,
                                onRetry = if (s.retryable) onRetry else null,
                                modifier = Modifier.fillParentMaxSize(),
                            )
                        }
                        is ScreenState.Ready -> {
                            val list = s.data
                            if (list.isEmpty()) {
                                // 空态须作 item 落进 LazyColumn——PullToRefreshBox
                                // 下拉手势依赖可滚子项（同 LibraryTab 口径）
                                item(key = "empty") {
                                    PixelEmptyState(
                                        icon = PixelIcons.Archive,
                                        title = "还没有已下载歌单",
                                        supporting = "保存在服务器的歌单 · 可导入网易云歌单，下载时也会自动建立镜像",
                                        actionLabel = "导入",
                                        onAction = onImport,
                                        // v5 §0#2：同 LibraryTab——删分数锁高
                                        // 改 min 下限，矮视口不再压扁按钮；
                                        // v6 E-1：随空态收紧下限 200→140（纯保底）
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .heightIn(min = 140.dp),
                                    )
                                }
                            } else {
                                items(list, key = { it.id }) { p ->
                                    ArchivesRow(
                                        playlist = p,
                                        downloaded = archivesDownloadedCount(
                                            downloadedCounts,
                                            p,
                                        ),
                                        busy = busy,
                                        onClick = {
                                            onOpenPlaylist(PlaylistIdCodec.encodeSrv(p.id))
                                        },
                                        onRefresh = { onRefreshRow(p) },
                                        onDelete = { pendingDeleteId = p.id },
                                        onDownloadAll = { onDownloadAll(p) },
                                    )
                                }
                            }
                            item(key = "bottom_space") { Spacer(Modifier.height(8.dp)) }
                        }
                    }
                }
            }
        }
    }

    // srv_ 删除会级联清服务器已下载文件——轻确认（参照 DownloadsScreen 删除确认用法）
    pendingDeleteId?.let { id ->
        val ready = state as? ScreenState.Ready
        val p = ready?.data?.firstOrNull { it.id == id }
        if (p == null) {
            // 仅在数据就绪且目标行确已不存在时清挂起 id，避免配置变更/首载 Loading 误吞确认框
            if (ready != null) {
                LaunchedEffect(id) { pendingDeleteId = null }
            }
        } else {
            PixelDialog(
                title = "删除歌单",
                text = archivesDeleteDialogText(p),
                icon = PixelIcons.WarningDiamond,
                confirmLabel = "删除",
                onConfirm = { onDeleteRow(p); pendingDeleteId = null },
                dismissLabel = "取消",
                onDismiss = { pendingDeleteId = null },
                confirmDestructive = true,
            )
        }
    }
}

/**
 * 「已下载 x」徽标计数（S22）：下载行登记的 `playlistId` 可能是
 * `srv_<dbId>`（archives 行内「下载到本机」/详情屏上下文）或
 * `lib_<webId>`（library 我的歌单上下文——镜像行 `neteasePlaylistId`
 * 即该 webId）。单行 `playlistId` 唯一 ⇒ 两 key 的计数集互斥，相加不双计；
 * uploads 伪单（`local_uploads`）不映射 lib_ 键。
 */
internal fun archivesDownloadedCount(counts: Map<String, Int>, p: ServerPlaylist): Int {
    val srv = counts[PlaylistIdCodec.encodeSrv(p.id)] ?: 0
    val lib = p.neteasePlaylistId
        ?.takeIf { it.isNotBlank() && it != "local_uploads" }
        ?.let { counts[PlaylistIdCodec.encodeLib(it)] } ?: 0
    return srv + lib
}

/**
 * 删除确认正文（JVM 直测）：镜像行删的是服务器镜像与其已下载文件；
 * 其余（网易云导入/默认）删该云端歌单本体及服务器对应已下载文件。
 */
internal fun archivesDeleteDialogText(p: ServerPlaylist): String =
    if (p.provenance() == ServerProvenance.Mirror) {
        "将删除服务器上的镜像及其已下载文件；我的歌单不受影响。"
    } else {
        "将删除该云端歌单及服务器上对应的已下载文件。"
    }

@Composable
private fun ArchivesRow(
    playlist: ServerPlaylist,
    downloaded: Int,
    busy: Boolean,
    onClick: () -> Unit,
    onRefresh: () -> Unit,
    onDelete: () -> Unit,
    onDownloadAll: () -> Unit,
) {
    PixelListItem(
        headline = playlist.name.ifBlank { "(未命名歌单)" },
        supporting = listOfNotNull(
            "${playlist.trackCount} 首",
            playlist.creator?.nickname?.takeIf { it.isNotBlank() },
        ).joinToString(" · "),
        onClick = onClick,
        leading = {
            CoverImage(
                // base 喂白名单图床 /img-proxy 包装（ytimg 等直连会裂图）
                url = coverThumbUrl(
                    playlist.coverImgUrl,
                    104,
                    LocalServerUrlProvider.current,
                ),
                modifier = Modifier.size(56.dp), // §6.4：与我的歌单行同尺寸
                steps = 2,
                contentDescription = null,
            )
        },
        trailing = {
            ProvenanceTag(playlist.provenance().tag)
            Spacer(Modifier.width(4.dp))
            if (downloaded > 0) {
                DownloadedTag(downloaded)
                Spacer(Modifier.width(4.dp))
            }
            RowMenu(
                playlist = playlist,
                busy = busy,
                onRefresh = onRefresh,
                onDelete = onDelete,
                onDownloadAll = onDownloadAll,
            )
        },
    )
}

/**
 * 行内出处徽标（网易云导入/镜像/上传资产/默认）：共享 [PixelTag] 像素
 * 框架（1dp 同色描边 + color@12% 底 + `caption` 字），信息色走 `pxInfo`。
 */
@Composable
private fun ProvenanceTag(tag: String) {
    PixelTag(label = tag, color = PixelColors.pxInfo)
}

/** 行尾三点菜单：ghost `PixelIconButton` + `DropdownMenu` 行为壳（像素壳注入） */
@Composable
private fun RowMenu(
    playlist: ServerPlaylist,
    busy: Boolean,
    onRefresh: () -> Unit,
    onDelete: () -> Unit,
    onDownloadAll: () -> Unit,
) {
    var menuOpen by remember { mutableStateOf(false) }
    val ipod = isIpodChrome()
    val lcd = if (ipod) LocalIpodColors.current else null
    // uploads 伪单：删除被服务端硬拒——不展示；「重新拉取」仅数字 nid 行（其余回 400）
    val isUploads = playlist.provenance() == ServerProvenance.Uploads
    // 三项全空（uploads 伪单 + 0 首 + 不可重拉）→ 菜单本身是死入口，隐 ⋮（S-02；
    // !isUploads 时「删除歌单」恒挂兜底，非 uploads 行不进本分支）
    if (!playlist.refreshableByUpstream() && playlist.trackCount <= 0 && isUploads) return
    Box {
        PixelIconButton(
            icon = PixelIcons.MoreVertical,
            onClick = { menuOpen = true },
            contentDescription = "更多",
            boxed = false,
        )
        DropdownMenu(
            expanded = menuOpen,
            onDismissRequest = { menuOpen = false },
            shape = if (ipod) RectangleShape else PixelCornerShape(steps = 2, step = 2.dp),
            containerColor = if (ipod) lcd!!.surface else PixelColors.pxSurfaceHi,
            tonalElevation = 0.dp,
            shadowElevation = 0.dp,
            border = BorderStroke(1.dp, if (ipod) lcd!!.divider else PixelColors.pxBorder),
        ) {
            if (playlist.refreshableByUpstream()) {
                PixelMenuItem(
                    text = "从网易云重新拉取",
                    onClick = { menuOpen = false; onRefresh() },
                    // 协议（PixelMenu.kt:25-26）：disabled 需调用方压 pxTextDim
                    color = if (busy) PixelColors.pxTextDim else PixelColors.pxText,
                    enabled = !busy,
                )
            }
            // 0 首无可下载对象——隐藏而非禁用（对本行无意义，S-02）
            if (playlist.trackCount > 0) {
                PixelMenuItem(
                    text = "下载到本机",
                    onClick = { menuOpen = false; onDownloadAll() },
                    color = if (busy) PixelColors.pxTextDim else PixelColors.pxText,
                    enabled = !busy,
                )
            }
            if (!isUploads) {
                PixelMenuItem(
                    text = "删除歌单",
                    // 保 pxError 错误色族，busy 时统一压 dim
                    color = if (busy) PixelColors.pxTextDim else PixelColors.pxError,
                    onClick = { menuOpen = false; onDelete() },
                    enabled = !busy,
                )
            }
        }
    }
}
