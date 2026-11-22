@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package io.github.aimkiray.meowsync.core.data

import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.readBytes
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okio.IOException
import platform.CoreFoundation.CFDataCreate
import platform.CoreFoundation.CFDataGetBytePtr
import platform.CoreFoundation.CFDataGetLength
import platform.CoreFoundation.CFDataGetTypeID
import platform.CoreFoundation.CFDataRef
import platform.CoreFoundation.CFDictionaryCreateMutable
import platform.CoreFoundation.CFDictionaryGetTypeID
import platform.CoreFoundation.CFDictionaryGetValue
import platform.CoreFoundation.CFDictionaryRef
import platform.CoreFoundation.CFDictionarySetValue
import platform.CoreFoundation.CFGetTypeID
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.CFStringCompare
import platform.CoreFoundation.CFStringCreateWithCString
import platform.CoreFoundation.CFStringGetTypeID
import platform.CoreFoundation.CFTypeRef
import platform.CoreFoundation.CFTypeRefVar
import platform.CoreFoundation.kCFBooleanFalse
import platform.CoreFoundation.kCFBooleanTrue
import platform.CoreFoundation.kCFCompareEqualTo
import platform.CoreFoundation.kCFStringEncodingUTF8
import platform.CoreFoundation.kCFTypeDictionaryKeyCallBacks
import platform.CoreFoundation.kCFTypeDictionaryValueCallBacks
import platform.Security.SecItemAdd
import platform.Security.SecItemCopyMatching
import platform.Security.SecItemUpdate
import platform.Security.errSecDuplicateItem
import platform.Security.errSecItemNotFound
import platform.Security.errSecSuccess
import platform.Security.kSecAttrAccessible
import platform.Security.kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
import platform.Security.kSecAttrAccount
import platform.Security.kSecAttrService
import platform.Security.kSecAttrSynchronizable
import platform.Security.kSecClass
import platform.Security.kSecClassGenericPassword
import platform.Security.kSecReturnAttributes
import platform.Security.kSecReturnData
import platform.Security.kSecValueData

internal const val IOS_COOKIE_KEY = "session_cookies"
internal const val IOS_TOKEN_KEY = "download_token"

@Serializable
internal class IosCredentialRecord(
    val version: Int,
    val sessionCookies: String?,
    val downloadToken: String?,
    val deploymentKey: String? = null,
) {
    val hasCredentials get() = sessionCookies != null || downloadToken != null

    fun encode(): String = Json.encodeToString(this)

    companion object {
        val empty = IosCredentialRecord(1, null, null)

        fun decode(payload: String): IosCredentialRecord {
            val record = try {
                Json.decodeFromString<IosCredentialRecord>(payload)
            } catch (_: IllegalArgumentException) {
                // Serialization errors can contain parts of the payload.
                throw IOException("Invalid credential record")
            }
            if (record.version != empty.version) throw IOException("Unknown credential record version")
            return record
        }
    }
}

internal interface IosCredentialKeychain {
    fun load(): String?
    /** False means another item already exists; its contents must be re-read, not overwritten. */
    fun add(payload: String): Boolean
    fun update(payload: String)
}

internal object SecurityCredentialKeychain : IosCredentialKeychain {
    private const val SERVICE = "io.github.aimkiray.meowsync.ios.credentials"
    private const val ACCOUNT = "server-credentials"

    override fun load(): String? = withIdentity { query ->
        put(query, kSecReturnAttributes, kCFBooleanTrue)
        put(query, kSecReturnData, kCFBooleanTrue)
        memScoped {
            val result = alloc<CFTypeRefVar>().apply { value = null }
            val status = SecItemCopyMatching(query, result.ptr)
            val item = result.value
            try {
                if (status == errSecItemNotFound) return@memScoped null
                checkStatus("read", status)
                if (item == null || CFGetTypeID(item) != CFDictionaryGetTypeID()) {
                    throw IOException("Invalid Keychain reply")
                }
                val attrs: CFDictionaryRef = item.reinterpret()
                val accessibility = CFDictionaryGetValue(attrs, kSecAttrAccessible)
                val expectedAccessibility = checkNotNull(kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly)
                if (accessibility == null || CFGetTypeID(accessibility) != CFStringGetTypeID() ||
                    CFStringCompare(accessibility.reinterpret(), expectedAccessibility, 0uL) != kCFCompareEqualTo
                ) {
                    throw IOException("Unexpected Keychain accessibility")
                }
                val raw = CFDictionaryGetValue(attrs, kSecValueData)
                if (raw == null || CFGetTypeID(raw) != CFDataGetTypeID()) throw IOException("Invalid Keychain data")
                val data: CFDataRef = raw.reinterpret()
                val length = CFDataGetLength(data)
                val bytes = CFDataGetBytePtr(data)
                if (length !in 1..Int.MAX_VALUE.toLong() || bytes == null) throw IOException("Invalid Keychain data length")
                try {
                    bytes.readBytes(length.toInt()).decodeToString(throwOnInvalidSequence = true)
                } catch (_: CharacterCodingException) {
                    throw IOException("Invalid Keychain data encoding")
                }
            } finally {
                if (item != null) CFRelease(item)
            }
        }
    }

    override fun add(payload: String): Boolean = withIdentity { attrs ->
        putPayload(attrs, payload)
        val status = SecItemAdd(attrs, null)
        if (status == errSecDuplicateItem) false else {
            checkStatus("add", status)
            true
        }
    }

    override fun update(payload: String) = withIdentity { query ->
        withDictionary { attrs ->
            putPayload(attrs, payload)
            checkStatus("update", SecItemUpdate(query, attrs))
        }
    }

    private inline fun <T> withIdentity(block: (CFDictionaryRef) -> T): T = withDictionary { dict ->
        put(dict, kSecClass, kSecClassGenericPassword)
        put(dict, kSecAttrSynchronizable, kCFBooleanFalse)
        putString(dict, kSecAttrService, SERVICE)
        putString(dict, kSecAttrAccount, ACCOUNT)
        block(dict)
    }

    private inline fun <T> withDictionary(block: (CFDictionaryRef) -> T): T {
        val dict = CFDictionaryCreateMutable(null, 0, kCFTypeDictionaryKeyCallBacks.ptr, kCFTypeDictionaryValueCallBacks.ptr)
            ?: throw IOException("Cannot allocate Keychain query")
        return try {
            block(dict)
        } finally {
            CFRelease(dict)
        }
    }

    private fun put(dict: CFDictionaryRef, key: CFTypeRef?, value: CFTypeRef?) {
        CFDictionarySetValue(dict, checkNotNull(key), checkNotNull(value))
    }

    private fun putString(dict: CFDictionaryRef, key: CFTypeRef?, text: String) {
        val value = CFStringCreateWithCString(null, text, kCFStringEncodingUTF8)
            ?: throw IOException("Cannot allocate Keychain identifier")
        try {
            put(dict, key, value)
        } finally {
            CFRelease(value)
        }
    }

    private fun putPayload(dict: CFDictionaryRef, payload: String) {
        val bytes = payload.encodeToByteArray()
        val data = bytes.usePinned { CFDataCreate(null, it.addressOf(0).reinterpret(), bytes.size.toLong()) }
            ?: throw IOException("Cannot allocate Keychain data")
        try {
            put(dict, kSecValueData, data)
            put(dict, kSecAttrAccessible, kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly)
        } finally {
            CFRelease(data)
        }
    }

    private fun checkStatus(operation: String, status: Int) {
        if (status != errSecSuccess) throw IOException("Keychain $operation failed (OSStatus $status)")
    }
}
