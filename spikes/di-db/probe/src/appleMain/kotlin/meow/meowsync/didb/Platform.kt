@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package meow.meowsync.didb

import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.readBytes
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import kotlinx.coroutines.runBlocking
import platform.CoreFoundation.CFDataCreate
import platform.CoreFoundation.CFDataRef
import platform.CoreFoundation.CFDictionaryAddValue
import platform.CoreFoundation.CFDictionaryCreateMutable
import platform.CoreFoundation.CFDictionaryRef
import platform.CoreFoundation.CFMutableDictionaryRef
import platform.CoreFoundation.CFStringCreateWithCString
import platform.CoreFoundation.CFStringRef
import platform.CoreFoundation.CFTypeRefVar
import platform.CoreFoundation.kCFBooleanTrue
import platform.CoreFoundation.kCFStringEncodingUTF8
import platform.Foundation.CFBridgingRelease
import platform.Foundation.NSData
import platform.Foundation.NSFileManager
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSThread
import platform.Foundation.NSUserDefaults
import platform.Security.SecItemAdd
import platform.Security.SecItemCopyMatching
import platform.Security.SecItemDelete
import platform.Security.errSecSuccess
import platform.Security.kSecAttrAccount
import platform.Security.kSecAttrService
import platform.Security.kSecClass
import platform.Security.kSecClassGenericPassword
import platform.Security.kSecReturnData
import platform.Security.kSecValueData

// ── expect actuals（ios/macos 共用）─────────────────────────────────

actual fun probeDbPath(): String = "${NSTemporaryDirectory()}meowsync-s4.db"

actual fun purgeProbeDb(path: String) {
    val fm = NSFileManager.defaultManager
    for (suffix in listOf("", "-wal", "-shm", "-journal")) {
        fm.removeItemAtPath(path + suffix, null)
    }
}

actual fun currentThreadLabel(): String {
    val t = NSThread.currentThread
    return if (t.isMainThread) "main" else (t.description ?: "worker")
}

actual fun createSessionStore(): SessionStore = NsUserDefaultsSessionStore()

actual fun platformSessionStores(): List<Pair<String, SessionStore>> =
    listOf(
        "NSUserDefaults" to NsUserDefaultsSessionStore(),
        "Keychain" to KeychainSessionStore(),
    )

// ── NSUserDefaults 实现：与 S1 PersistentCookieStorage 同一读写机制 ──

class NsUserDefaultsSessionStore : SessionStore {
    override val storeName = "NSUserDefaults"
    private val defaults = NSUserDefaults.standardUserDefaults

    override fun load(): String? = defaults.stringForKey(KEY)

    override fun save(value: String?) {
        if (value == null) {
            defaults.removeObjectForKey(KEY)
        } else {
            defaults.setObject(value, forKey = KEY)
        }
        defaults.synchronize()
    }

    companion object {
        private const val KEY = "ms_session"
    }
}

// ── Keychain 实现：SecItem* 同步 C API 最小回环 ─────────────────────
//
// SecItemCopyMatching/SecItemAdd/SecItemDelete 均同步返回 OSStatus——
// 无 callback/queue 参数，读路径天然同步。simctl spawn 无 app 容器场景
// 可能 errSecMissingEntitlement(-34018)——失败也如实打出状态码。

class KeychainSessionStore : SessionStore {
    override val storeName = "Keychain"

    private fun cfStr(s: String): CFStringRef? =
        CFStringCreateWithCString(null, s, kCFStringEncodingUTF8)

    /** 组装 SecItem 查询字典（null 回调字典不 retain 值——所填皆为 +1/常量引用，进程短命可承受）。 */
    private fun query(withData: Boolean, payload: CFDataRef? = null): CFDictionaryRef? {
        val d: CFMutableDictionaryRef = CFDictionaryCreateMutable(null, 0, null, null)
            ?: return null
        CFDictionaryAddValue(d, kSecClass, kSecClassGenericPassword)
        CFDictionaryAddValue(d, kSecAttrService, cfStr(SERVICE))
        CFDictionaryAddValue(d, kSecAttrAccount, cfStr(ACCOUNT))
        if (withData) CFDictionaryAddValue(d, kSecReturnData, kCFBooleanTrue)
        if (payload != null) CFDictionaryAddValue(d, kSecValueData, payload)
        // CFMutableDictionaryRef → CFDictionaryRef（同一指针面，重解释即可）
        return d.reinterpret()
    }

    override fun load(): String? = memScoped {
        val result = alloc<CFTypeRefVar>()
        val status = SecItemCopyMatching(query(withData = true), result.ptr)
        if (status != errSecSuccess) {
            println("[KEYCHAIN] SecItemCopyMatching status=$status（非0=未取到；调用仍同步返回）")
            null
        } else {
            // CFTypeRef 出参桥回 ObjC 侧（toll-free NSData），同步解码
            val data = CFBridgingRelease(result.value) as? NSData
            val bytes = data?.bytes?.readBytes(data.length.toInt())
            bytes?.decodeToString()
        }
    }

    override fun save(value: String?) {
        if (value == null) {
            val st = SecItemDelete(query(withData = false))
            println("[KEYCHAIN] SecItemDelete status=$st")
            return
        }
        SecItemDelete(query(withData = false)) // 覆盖语义：先删后加
        val bytes = value.encodeToByteArray()
        val data = bytes.usePinned { pinned ->
            CFDataCreate(null, pinned.addressOf(0).reinterpret(), bytes.size.toLong())
        }
        val st = SecItemAdd(query(withData = false, payload = data), null)
        println("[KEYCHAIN] SecItemAdd status=$st (0=errSecSuccess)")
    }

    companion object {
        private const val SERVICE = "meowsync-s4-probe"
        private const val ACCOUNT = "ms_session"
    }
}

// ── 进程入口（appleMain 一份 main 同时喂 ios/macos executable）────────

fun main() {
    runBlocking { runProbe() }
}
