@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package io.github.aimkiray.meowsync.core.data

import io.github.aimkiray.meowsync.core.download.PlatformLock
import io.github.aimkiray.meowsync.core.download.withLock
import io.ktor.http.URLBuilder
import io.ktor.http.Url
import io.ktor.http.URLProtocol
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okio.FileSystem
import okio.IOException
import okio.Path
import okio.Path.Companion.toPath
import okio.use
import platform.Foundation.NSApplicationSupportDirectory
import platform.Foundation.NSBundle
import platform.Foundation.NSDocumentDirectory
import platform.Foundation.NSFileManager
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSURL
import platform.Foundation.NSURLIsExcludedFromBackupKey
import platform.Foundation.NSUUID
import platform.Foundation.NSUserDefaults
import platform.Foundation.NSUserDomainMask

internal const val IOS_SERVER_URL_KEY = "server_url"
private const val KEYCHAIN_MARKER = "credentials_keychain_version"
private val productionSettings by lazy {
    IosSettingsKv(
        NSUserDefaults.standardUserDefaults,
        applicationSupportDirectoryPath().toPath() / "settings-kv.json",
        FileSystem.SYSTEM,
        SecurityCredentialKeychain,
        checkNotNull(NSBundle.mainBundle.bundleIdentifier),
    )
}

actual class KeyValueStore private constructor(private val settings: IosSettingsKv) {
    constructor() : this(productionSettings)

    // Explicit isolated fixtures; the no-arg production store never falls back from Keychain.
    internal constructor(
        defaults: NSUserDefaults,
        file: Path = NSTemporaryDirectory().toPath() / "meowsync-kv-${NSUUID().UUIDString}.json",
        fs: FileSystem = FileSystem.SYSTEM,
        keychain: IosCredentialKeychain = FixtureKeychain(),
        defaultsDomain: String? = null,
    ) : this(IosSettingsKv(defaults, file, fs, keychain, defaultsDomain))

    actual fun getString(key: String): String? = settings.getString(key)
    actual fun setString(key: String, value: String?) = settings.setString(key, value)
    internal fun verifyServerCredentials() = settings.verifyServerCredentials()
}

private class FixtureKeychain : IosCredentialKeychain {
    private var value: String? = null
    override fun load(): String? = value
    override fun add(payload: String): Boolean {
        if (value != null) return false
        value = payload
        return true
    }
    override fun update(payload: String) { value = payload }
}

private class IosSettingsKv(
    private val defaults: NSUserDefaults,
    private val file: Path,
    private val fs: FileSystem,
    private val keychain: IosCredentialKeychain,
    private val defaultsDomain: String?,
) {
    private val lock = PlatformLock()
    private val parent = checkNotNull(file.parent)
    private val staged = parent / "${file.name}.tmp"
    private var snapshot: Map<String, String?>? = null
    private var storagePrepared = false
    private var credentials: IosCredentialRecord? = null

    private fun committed(): Map<String, String?> = snapshot ?: try {
        if (fs.metadataOrNull(file) == null) emptyMap()
        else {
            val json = fs.read(file) { readByteArray() }.decodeToString(throwOnInvalidSequence = true)
            Json.decodeFromString<Map<String, String?>>(json)
        }
    } catch (_: CharacterCodingException) {
        throw IOException("Invalid settings KV encoding")
    } catch (_: IllegalArgumentException) {
        throw IOException("Invalid settings KV snapshot")
    }

    fun getString(key: String): String? = lock.withLock {
        when (key) {
            IOS_COOKIE_KEY -> (credentials ?: throw IOException("Credential deployment not verified")).sessionCookies
            IOS_TOKEN_KEY -> credentials?.downloadToken
            else -> getSetting(key)
        }
    }

    private fun getSetting(key: String): String? {
        val values = committed()
        // An explicit null must shadow the legacy value, including after restart.
        return if (key in values) values[key] else defaults.stringForKey(key)
    }

    fun setString(key: String, value: String?): Unit = lock.withLock {
        if (key != IOS_COOKIE_KEY && key != IOS_TOKEN_KEY) {
            if (!storagePrepared) prepareStorage()
            val changesDeployment = key == IOS_SERVER_URL_KEY && credentials?.deploymentKey != serverSwitchKey(value?.trim())
            publish(committed() + (key to value))
            if (changesDeployment) credentials = null
            return@withLock
        }
        val current = credentials
        if (current == null) {
            if (value != null) throw IOException("Credential deployment not verified")
            // Pending recovery can revoke, but cannot edit part of an unverified record.
            if (prepareStorage().hasCredentials) keychain.update(IosCredentialRecord.empty.encode())
            return@withLock
        }
        if (value != null && current.deploymentKey == null) throw IOException("No credential deployment")
        val next = if (key == IOS_COOKIE_KEY) {
            IosCredentialRecord(current.version, value, current.downloadToken, current.deploymentKey)
        } else IosCredentialRecord(current.version, current.sessionCookies, value, current.deploymentKey)
        keychain.update(next.encode())
        credentials = next
    }

    fun verifyServerCredentials(): Unit = lock.withLock {
        credentials = null
        val current = prepareStorage()
        val deployment = serverSwitchKey(getSetting(IOS_SERVER_URL_KEY)?.trim())
        credentials = if (current.deploymentKey != deployment || (deployment == null && current.hasCredentials)) {
            IosCredentialRecord(current.version, null, null, deployment).also { keychain.update(it.encode()) }
        } else current
    }

    private fun prepareStorage(): IosCredentialRecord {
        val existing = keychain.load()?.let(IosCredentialRecord::decode)
        if (storagePrepared) return existing ?: throw IOException("Missing initialized Keychain record")
        val values = committed()
        val marker = IosCredentialRecord.empty.version.toString()
        if (KEYCHAIN_MARKER in values && values[KEYCHAIN_MARKER] != marker) {
            throw IOException("Unknown Keychain migration version")
        }
        val record = existing ?: run {
            if (KEYCHAIN_MARKER in values) throw IOException("Missing initialized Keychain record")
            val empty = IosCredentialRecord.empty
            if (keychain.add(empty.encode())) empty
            else keychain.load()?.let(IosCredentialRecord::decode)
                ?: throw IOException("Keychain record missing after duplicate add")
        }
        // Commit revocation before the marker can make an orphaned record look paired after a restart.
        val authoritative = if (KEYCHAIN_MARKER !in values && record.hasCredentials) {
            IosCredentialRecord.empty.also { keychain.update(it.encode()) }
        } else record
        // Legacy values are never inputs to the credential record, even on retry.
        fs.delete(staged, mustExist = false)
        val cleaned = (values - IOS_COOKIE_KEY - IOS_TOKEN_KEY) + (KEYCHAIN_MARKER to marker)
        if (values != cleaned) publish(cleaned)
        for (key in listOf(IOS_COOKIE_KEY, IOS_TOKEN_KEY)) defaults.removeObjectForKey(key)
        val domain = defaultsDomain?.let(defaults::persistentDomainForName)
        if (domain?.containsKey(IOS_COOKIE_KEY) == true || domain?.containsKey(IOS_TOKEN_KEY) == true) {
            throw IOException("Legacy credential defaults cleanup failed")
        }
        snapshot = cleaned
        storagePrepared = true
        return authoritative
    }

    fun prepareDataStorePath(): Path = lock.withLock {
        prepareStorage()
        val path = parent / "settings.preferences_pb"
        deleteLegacySettingsStage(fs, path)
        path
    }

    private fun publish(next: Map<String, String?>) {
        try {
            fs.write(staged) { writeUtf8(Json.encodeToString(next)) }
            fs.openReadWrite(staged, mustExist = true).use { it.flush() }
            fs.atomicMove(staged, file)
        } catch (e: Exception) {
            runCatching { fs.delete(staged) }
            throw e
        }
        snapshot = next
    }
}

internal fun deleteLegacySettingsStage(fs: FileSystem, path: Path) {
    // DataStore 1.1.7 OkioStorage stages to the sibling named <filename>.tmp.
    fs.delete(checkNotNull(path.parent) / "${path.name}.tmp", mustExist = false)
}

/**
 * `NSDocumentDirectory` 路径串——下载工件根（`DownloadLayout` filesDir）
 * 的唯一消费点。`UIFileSharingEnabled` 开共享后本目录整棵在
 * Files.app/iTunes 可见可拷——Phase-4 D2 定案：暴露面只收
 * `Documents/downloads` 工件，db/prefs 迁 [applicationSupportDirectoryPath]。
 */
internal fun documentDirectoryPath(): String {
    val documentDirectory = NSFileManager.defaultManager.URLForDirectory(
        directory = NSDocumentDirectory,
        inDomain = NSUserDomainMask,
        appropriateForURL = null,
        create = false,
        error = null,
    )
    return requireNotNull(documentDirectory?.path) { "NSDocumentDirectory 不可解析" }
}

/**
 * `NSApplicationSupportDirectory` 路径串——DB 文件与 settings DataStore
 * 文件的共同落点。存储根选择 = Files.app 可见性隔离（Phase-4 D2）：
 * `UIFileSharingEnabled` 开共享后 NSDocumentDirectory 整棵暴露，db 若留
 * Documents 会被用户删/拷（Room 静默重建空库 = 歌单/队列/下载行全丢 +
 * 工件孤儿泄漏），prefs 丢 `serverUrl` 会打回 onboarding——均收进
 * 不可见的 Application Support。存量数据不迁移（dev 期无线上用户，重置即可）。
 *
 * 与 Documents 不同，Application Support 在 app container 内**不预建**——
 * 先 `createDirectory`（含中间层，已存在幂等）再返回，保 Room fopen /
 * DataStore 写前根已就位。
 */
internal fun applicationSupportDirectoryPath(): String {
    val supportDirectory = NSFileManager.defaultManager.URLForDirectory(
        directory = NSApplicationSupportDirectory,
        inDomain = NSUserDomainMask,
        appropriateForURL = null,
        create = false,
        error = null,
    )
    val path = requireNotNull(supportDirectory?.path) {
        "NSApplicationSupportDirectory 不可解析"
    }
    NSFileManager.defaultManager.createDirectoryAtPath(
        path = path,
        withIntermediateDirectories = true,
        attributes = null,
        error = null,
    )
    // Align with Android backup_rules.xml: exclude Room DB, DataStore prefs, and settings-kv.json
    // from iCloud/iTunes backup so restoring onto a new device without ThisDeviceOnly Keychain
    // credentials cannot brick startup (`Missing initialized Keychain record`) or leak stale DB rows.
    runCatching {
        NSURL.fileURLWithPath(path)
            .setResourceValue(true, forKey = NSURLIsExcludedFromBackupKey, error = null)
    }
    return path
}

// The settings DataStore is a single production instance. Never sweep its active writer's stage.
private val productionDataStorePath by lazy { productionSettings.prepareDataStorePath() }

internal actual fun settingsDataStorePath(context: Any?): Path = productionDataStorePath

internal actual fun isHttpUrl(raw: String): Boolean = normalizeHttpUrlOrNull(raw) != null

internal actual fun normalizeHttpUrlOrNull(raw: String): String? {
    // 与上方 isHttpUrl 同判据集；拒绝携带 query/fragment/userinfo 的地址，
    // 序列化形对齐 okhttp `HttpUrl.toString()`
    val url = runCatching { Url(raw) }.getOrNull() ?: return null
    val schemeOk = url.protocolOrNull == URLProtocol.HTTP || url.protocolOrNull == URLProtocol.HTTPS
    if (!schemeOk || url.host.isBlank()) return null
    if (url.encodedQuery.isNotEmpty() || '?' in raw ||
        url.fragment.isNotEmpty() || '#' in raw ||
        url.encodedUser != null || url.encodedPassword != null
    ) {
        return null
    }
    val rebuilt = runCatching {
        URLBuilder(url).apply { host = url.host.lowercase() }.buildString()
    }.getOrNull() ?: return null
    return if (url.encodedPath.isEmpty()) "$rebuilt/" else rebuilt
}
