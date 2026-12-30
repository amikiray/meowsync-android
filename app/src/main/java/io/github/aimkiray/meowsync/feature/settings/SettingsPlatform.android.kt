package io.github.aimkiray.meowsync.feature.settings

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import io.github.aimkiray.meowsync.BuildConfig
import io.github.aimkiray.meowsync.core.themepack.themePacksScratch
import io.github.aimkiray.meowsync.core.util.platformIoDispatcher
import java.io.InputStream
import kotlin.random.Random
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okio.ByteString
import okio.FileSystem
import okio.Path

/**
 * Android actual：`BuildConfig.VERSION_NAME`/`VERSION_CODE`——与搬迁前
 * `AboutSheet` 直接引用逐字等价（`toString()` 渲染同 `${Int}` 插值结果）。
 */
internal actual val appVersionName: String
    get() = BuildConfig.VERSION_NAME
internal actual val appVersionCode: String
    get() = BuildConfig.VERSION_CODE.toString()

internal actual val ipodFullscreenSupported: Boolean = true

/** SAF mime 过滤：zip 主判定 + octet-stream 与通配兜底（部分 ROM/网盘 provider 不上报 zip mime） */
private val THEME_PACK_MIMES =
    arrayOf("application/zip", "application/octet-stream", "*/*")

/**
 * 拷贝层硬上限（§4.3 外层 32MiB 护栏之前的粗筛）：超限截断保留残件——
 * store/parser 按落盘尺寸判 `OVERSIZE` → UI 文案统一走 `ThemePackError` 映射，
 * 拷贝层不自建第二套错误通道。
 */
private const val MAX_STAGE_BYTES = 64L * 1024 * 1024
private const val STAGE_COPY_CHUNK = 32 * 1024

/**
 * Android actual：SAF `OpenDocument` 拉起系统文件选择器；选中后经
 * contentResolver 流式拷入 `themePacksScratch`（cacheDir 下，系统可回收 +
 * VM 导入后即焚）暂存件，再把暂存 Path + DISPLAY_NAME 回调给调用方。
 * 拷贝挪 `platformIoDispatcher`——回调线程不阻塞主线程。
 * 用户取消（uri=null）→ 静默不回调（规格约束「挑不到/取消无提示」）；
 * 源流打不开/拷贝中断 → 照常回调缺席件，由 store 归 `IO` 错误映射出口。
 */
@Composable
internal actual fun rememberThemePackPicker(
    onPicked: (path: Path, fileNameHint: String?) -> Unit,
): (() -> Unit)? {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val pickedState = rememberUpdatedState(onPicked)
    val launcher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        // 取消即静默（规格：文件挑不到/取消无提示）
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch(platformIoDispatcher) {
            val hint = queryDisplayName(context, uri)
            val dest = themePacksScratch(context) /
                "pick-${ByteString.of(*Random.nextBytes(8)).hex()}.zip"
            var handedOff = false
            try {
                // 源打不开（流 null/SecurityException）不建文件——回调缺席件让
                // store 走 IO 错误映射出口（用户可读提示，不留半落盘）
                stagePickedFile(context, uri, dest, isCancelled = { !isActive })
                if (!isActive) return@launch
                pickedState.value(dest, hint)
                handedOff = true
            } finally {
                if (!handedOff) {
                    runCatching { FileSystem.SYSTEM.delete(dest) }
                }
            }
        }
    }
    return remember(launcher) { { launcher.launch(THEME_PACK_MIMES) } }
}

/** `DISPLAY_NAME` 查询——provider 缺列/抛错一律 null（hint 可缺，packId 走 hash 兜底） */
private fun queryDisplayName(context: Context, uri: Uri): String? =
    runCatching {
        context.contentResolver.query(
            uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null,
        )?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
    }.getOrNull()?.takeIf { it.isNotBlank() }

/**
 * uri → dest 有界流拷（32KiB 块，不整读内存）：
 * - 超 `MAX_STAGE_BYTES` 截断保留（>64MiB 残件喂给 parser 判 OVERSIZE）；
 * - 拷贝中途异常 → 回收半件，dest 不存在由 store 归 IO；
 * - 源流打不开 → 不建文件直接返回（同样归 IO）。
 */
private fun stagePickedFile(
    context: Context,
    uri: Uri,
    dest: Path,
    isCancelled: () -> Boolean = { false },
) {
    stagePickedFileStream(
        openInput = { context.contentResolver.openInputStream(uri) },
        dest = dest,
        isCancelled = isCancelled,
    )
}

/**
 * 流 → dest 有界拷（32KiB 块，不整读内存）：
 * - 超 `maxBytes` 截断保留（>64MiB 残件喂给 parser 判 OVERSIZE）；
 * - 拷贝中途取消 → 回收半件并重抛 `CancellationException`；
 * - 拷贝中途异常 → 回收半件，dest 不存在由 store 归 IO；
 * - 源流打不开 → 不建文件直接返回（同样归 IO）。
 */
internal fun stagePickedFileStream(
    openInput: () -> InputStream?,
    dest: Path,
    fs: FileSystem = FileSystem.SYSTEM,
    maxBytes: Long = MAX_STAGE_BYTES,
    chunkBytes: Int = STAGE_COPY_CHUNK,
    isCancelled: () -> Boolean = { false },
) {
    if (isCancelled()) throw CancellationException("Theme pack staging cancelled")
    try {
        val input = openInput() ?: return
        fs.createDirectories(dest.parent ?: return)
        var total = 0L
        input.use { ins ->
            fs.write(dest) {
                val buf = ByteArray(chunkBytes)
                while (true) {
                    if (isCancelled()) throw CancellationException("Theme pack staging cancelled")
                    val n = ins.read(buf)
                    if (n < 0) break
                    if (isCancelled()) throw CancellationException("Theme pack staging cancelled")
                    write(buf, 0, n)
                    total += n
                    if (total > maxBytes) break   // 截断保留——上游判 OVERSIZE
                }
            }
        }
        if (isCancelled()) {
            runCatching { fs.delete(dest) }
            throw CancellationException("Theme pack staging cancelled")
        }
    } catch (e: CancellationException) {
        runCatching { fs.delete(dest) }
        throw e
    } catch (e: Exception) {
        runCatching { fs.delete(dest) }
    }
}
