@file:OptIn(
    kotlinx.cinterop.ExperimentalForeignApi::class,
    kotlinx.cinterop.BetaInteropApi::class,
    kotlinx.coroutines.DelicateCoroutinesApi::class,
)

package io.github.aimkiray.meowsync.feature.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import io.github.aimkiray.meowsync.core.themepack.themePacksScratch
import io.github.aimkiray.meowsync.core.util.iosNsLog
import io.github.aimkiray.meowsync.core.util.platformIoDispatcher
import kotlin.random.Random
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.ObjCObjectVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.autoreleasepool
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.readBytes
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.value
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okio.ByteString
import okio.FileSystem
import okio.IOException
import okio.Path
import platform.Foundation.NSBundle
import platform.Foundation.NSData
import platform.Foundation.NSError
import platform.Foundation.NSFileHandle
import platform.Foundation.NSURL
import platform.Foundation.closeFile
import platform.Foundation.fileHandleForReadingFromURL
import platform.UIKit.UIAdaptivePresentationControllerDelegateProtocol
import platform.UIKit.UIApplication
import platform.UIKit.UIDocumentPickerDelegateProtocol
import platform.UIKit.UIDocumentPickerViewController
import platform.UIKit.UIPresentationController
import platform.UIKit.UISceneActivationStateForegroundActive
import platform.UIKit.UIViewController
import platform.UIKit.UIWindow
import platform.UIKit.UIWindowScene
import platform.UIKit.presentationController
import platform.UniformTypeIdentifiers.UTTypeData
import platform.UniformTypeIdentifiers.UTTypeZIP
import platform.darwin.NSObject
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue

/**
 * iOS actual：`NSBundle` `CFBundleShortVersionString`/`CFBundleVersion`——
 * 同语义字段；键缺失/非 String 时 "?" 占位（AboutSheet 纯展示件，不抛）。
 */
internal actual val appVersionName: String
    get() = NSBundle.mainBundle
        .objectForInfoDictionaryKey("CFBundleShortVersionString") as? String ?: "?"
internal actual val appVersionCode: String
    get() = NSBundle.mainBundle
        .objectForInfoDictionaryKey("CFBundleVersion") as? String ?: "?"

internal actual val ipodFullscreenSupported: Boolean = true

/**
 * 拷贝层硬上限（§4.3 外层 32MiB 护栏之前的粗筛）：超限截断保留残件——
 * store/parser 按落盘尺寸判 `OVERSIZE` → UI 文案统一走 `ThemePackError` 映射，
 * 拷贝层不自建第二套错误通道（android `SettingsPlatform` 同值同义）。
 */
private const val MAX_STAGE_BYTES = 64L * 1024 * 1024
private const val STAGE_COPY_CHUNK = 32 * 1024

/**
 * iOS actual：`UIDocumentPickerViewController(forOpeningContentTypes:)`
 * 拉起系统文件选择器；选中后经 `NSFileHandle` 分块流拷入
 * `themePacksScratch`（NSCachesDirectory 下，系统可回收 + VM 导入后即焚）
 * 暂存件，再把暂存 Path + `lastPathComponent` 文件名回调给调用方——
 * iOS 文件名天然可得，优于 Android `DISPLAY_NAME` 查询路径。
 * 拷贝挪 `platformIoDispatcher`（=Dispatchers.Default）——回调线程不阻塞
 * 主线程；用户取消（`documentPickerWasCancelled`）→ 静默不回调；
 * 源流打不开/拷贝中断 → 照常回调缺席件，由 store 归 `IO` 错误映射出口。
 *
 * UTType 选型：`UTTypeZIP`（UniformTypeIdentifiers 全局常量，public.zip-archive）
 * 主判定 + `UTTypeData` 兜底——QQ 皮肤包重命名 zip（无 .zip 扩展/其它 UTI
 * 声明）经 data 兜底放行，格式护栏仍归 parser（`NOT_ZIP` 映射出口）。
 *
 * 生命周期：picker VC 由 UIKit present 链强持，但 `delegate` 槽为 weak——
 * [ThemePackPickSession] 自持 delegate 并注册进 [activePickSession]
 * object 级 var 活到回调沿；回调（主线程）沿即释放。
 */
@Composable
internal actual fun rememberThemePackPicker(
    onPicked: (path: Path, fileNameHint: String?) -> Unit,
): (() -> Unit)? {
    val scope = rememberCoroutineScope()
    val pickedState = rememberUpdatedState(onPicked)
    return remember {
        {
            // 防重入——前一会话未收口（picker 仍在前台）不再拉起第二个；
            // sheet 导入钮自身有 importing 禁用，本闸兜 sheet 外/连点路径
            if (activePickSession == null) {
                ThemePackPickSession(
                    onPicked = { dest, hint -> pickedState.value(dest, hint) },
                    scope = scope,
                ).also {
                    activePickSession = it
                    it.launch()
                }
            }
        }
    }
}

/** 存活窗内的 picker 会话——delegate 是 weak 槽，须强引用至回调（回调后清） */
private var activePickSession: ThemePackPickSession? = null

/**
 * picker 会话自持件：构造/呈现 VC + delegate 实现收口。
 * delegate 回调恒主线程（UIKit 委托约定）；拷贝与 [onPicked] 回调挪
 * `platformIoDispatcher`（android 同口径——`importThemePack` 首动作是
 * 磁盘删除，主线程不做）。
 */
private class ThemePackPickSession(
    private val onPicked: (Path, String?) -> Unit,
    private val scope: CoroutineScope,
) {
    /** 强引用 delegate——picker.delegate 与 presentationController.delegate 均为 weak 槽 */
    private var delegate: PickerDelegate? = null
    private var finished = false

    fun launch() {
        val picker = UIDocumentPickerViewController(
            forOpeningContentTypes = listOf(UTTypeZIP, UTTypeData),
        ).apply {
            allowsMultipleSelection = false
            shouldShowFileExtensions = true
        }
        val pickerDelegate = PickerDelegate(
            onPicked = ::handlePicked,
            onCancelled = ::handleCancelled,
        )
        picker.delegate = pickerDelegate
        picker.presentationController?.delegate = pickerDelegate
        delegate = pickerDelegate
        val host = topmostViewController()
        if (host == null) {
            // 呈现宿主缺位或正在转场（窗口未建/全 scene 非活跃/host 正在 dismiss 或 present）
            iosNsLog("ThemePackPicker: 无可用呈现宿主，放弃拉起")
            handleCancelled()
            return
        }
        host.presentViewController(picker, animated = true) {
            if (picker.presentingViewController == null) {
                iosNsLog("ThemePackPicker: presentViewController 未能呈现，释放会话")
                handleCancelled()
            } else if (picker.presentationController?.delegate == null) {
                picker.presentationController?.delegate = delegate
            }
        }
        // UIKit rejects presentViewController without always invoking completion
        // (e.g. mid-transition or detached view hierarchy); verify on next main turn.
        dispatch_async(dispatch_get_main_queue()) {
            if (!finished && picker.presentingViewController == null && !picker.isBeingPresented()) {
                iosNsLog("ThemePackPicker: 呈现被 UIKit 静默忽略，释放会话")
                handleCancelled()
            }
        }
    }

    private fun handlePicked(urls: List<*>) {
        if (finished) return
        finished = true
        // 回调沿即释放会话——picker 已由系统 dismiss，VC/delegate 不再被需要
        release()
        val url = urls.firstOrNull() as? NSURL ?: return
        // security-scoped 访问须在回调沿就地开启（picker dismiss 后系统授予窗
        // 即收，worker 里再 start 可能已拿不到）；start/stop 进程级配平——
        // stop 挪 worker 与拷贝同段收尾
        val accessing = url.startAccessingSecurityScopedResource()
        if (!scope.isActive) {
            if (accessing) url.stopAccessingSecurityScopedResource()
            return
        }
        scope.launch(platformIoDispatcher, start = CoroutineStart.ATOMIC) {
            var handedOff = false
            var dest: Path? = null
            try {
                if (!isActive) return@launch
                val target = themePacksScratch(null) /
                    "pick-${ByteString.of(*Random.nextBytes(8)).hex()}.zip"
                dest = target
                stagePickedFile(url, target, isCancelled = { !isActive })
                if (!isActive) return@launch
                onPicked(target, url.lastPathComponent)
                handedOff = true
            } finally {
                if (!handedOff) {
                    dest?.let { runCatching { FileSystem.SYSTEM.delete(it) } }
                }
                if (accessing) url.stopAccessingSecurityScopedResource()
            }
        }
    }

    private fun handleCancelled() {
        if (finished) return
        finished = true
        release()   // 取消即静默（android uri=null 同口径——不回调、无提示）
    }

    private fun release() {
        if (activePickSession === this) {
            activePickSession = null
        }
        delegate = null
    }
}

/**
 * `UIDocumentPickerDelegate` + `UIAdaptivePresentationControllerDelegate` 实现件
 *（覆盖下拉/手势关闭 sheet 等未回调 `documentPickerWasCancelled` 的退场路径）。
 */
private class PickerDelegate(
    private val onPicked: (List<*>) -> Unit,
    private val onCancelled: () -> Unit,
) : NSObject(), UIDocumentPickerDelegateProtocol, UIAdaptivePresentationControllerDelegateProtocol {

    /** `allowsMultipleSelection=false` 时 urls 单元素（iOS14+ 统一走复数回调） */
    override fun documentPicker(
        controller: UIDocumentPickerViewController,
        didPickDocumentsAtURLs: List<*>,
    ) = onPicked(didPickDocumentsAtURLs)

    override fun documentPickerWasCancelled(controller: UIDocumentPickerViewController) =
        onCancelled()

    override fun presentationControllerDidDismiss(
        presentationController: UIPresentationController,
    ) = onCancelled()
}

/**
 * 呈现宿主：topmost VC——`connectedScenes` 活跃 `UIWindowScene` 的
 * `keyWindow.rootViewController` 沿 `presentedViewController` 走到底
 * （dialog/sheet 在顶时 picker 正确叠上）；scene 枚举缺 keyWindow 时兜
 * `UIApplication.keyWindow`（iOS15 deprecated 但可用）。
 * 若 topmost VC 正处于转场态（beingDismissed/beingPresented）或未挂载窗口，
 * 返回 null 避免 UIKit 拒绝呈现而锁死会话。
 */
private fun topmostViewController(): UIViewController? {
    val app = UIApplication.sharedApplication
    val sceneWindow = app.connectedScenes
        .asSequence()
        .mapNotNull { it as? UIWindowScene }
        .filter { it.activationState == UISceneActivationStateForegroundActive }
        .flatMap { it.windows.asSequence().mapNotNull { w -> w as? UIWindow } }
        .firstOrNull { it.keyWindow }
    var host = (sceneWindow ?: app.keyWindow)?.rootViewController
    while (host?.presentedViewController != null) {
        host = host.presentedViewController
    }
    if (host == null ||
        host.isBeingDismissed() ||
        host.isBeingPresented() ||
        host.viewIfLoaded?.window == null
    ) {
        return null
    }
    return host
}

/**
 * url → dest 有界流拷（32KiB 块，不整读内存；`NSFileHandle` 分块读 +
 * okio 写——选型论证：`NSFileManager.copyItemAtURL` 整拷无中途界，超帽
 * 只能事后删件把 >64MiB 包错配成 `IO` 文案；分块读与 android 逐字同构，
 * 截断残件保 `OVERSIZE` 映射出口）：
 * - 超 `maxBytes` 截断保留（>64MiB 残件喂给 parser 判 OVERSIZE）；
 * - 拷贝中途取消或异常 → 回收半件（取消重抛 `CancellationException`，异常由 store 归 IO）；
 * - 源流打不开 → 不建文件直接返回（同样归 IO）；
 * - 每块读入包在 `autoreleasepool {}` 内，避免 64MiB 拷贝期间 `NSData` 持续驻留内存。
 *
 * `maxBytes`/`chunkBytes`/`isCancelled` 为 iosTest 注入缝（生产路径走默认 64MiB/32KiB——
 * 截断与取消语义按块粒度验证无须整 64MiB 工件）。
 */
internal fun stagePickedFile(
    src: NSURL,
    dest: Path,
    maxBytes: Long = MAX_STAGE_BYTES,
    chunkBytes: Int = STAGE_COPY_CHUNK,
    isCancelled: () -> Boolean = { false },
) {
    val fs = FileSystem.SYSTEM
    if (isCancelled()) throw CancellationException("Theme pack staging cancelled")
    try {
        // 源打不开（句柄 null）不建文件——回调缺席件让 store 走 IO 错误映射出口
        val input = NSFileHandle.fileHandleForReadingFromURL(src, null) ?: return
        fs.createDirectories(dest.parent ?: return)
        var total = 0L
        try {
            fs.write(dest) {
                while (true) {
                    if (isCancelled()) throw CancellationException("Theme pack staging cancelled")
                    val bytes = autoreleasepool {
                        val chunk = memScoped {
                            val err = alloc<ObjCObjectVar<NSError?>>()
                            val data = input.readDataUpToLength(chunkBytes.toULong(), err.ptr)
                            if (data == null) {
                                throw IOException(err.value?.localizedDescription ?: "NSFileHandle read failed")
                            }
                            data
                        }
                        val n = chunk.length.toInt()
                        if (n <= 0) null else chunk.toByteArrayCopy()
                    } ?: break
                    if (isCancelled()) throw CancellationException("Theme pack staging cancelled")
                    write(bytes, 0, bytes.size)
                    total += bytes.size
                    if (total > maxBytes) break   // 截断保留——上游判 OVERSIZE
                }
            }
        } finally {
            runCatching { input.closeFile() }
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

/** `NSData` → `ByteArray`（`bytes` 指针按 `length` 逐字读出） */
private fun NSData.toByteArrayCopy(): ByteArray =
    bytes?.reinterpret<ByteVar>()?.readBytes(length.toInt()) ?: ByteArray(0)
