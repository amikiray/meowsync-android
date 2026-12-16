package io.github.aimkiray.meowsync.core.data

import io.github.aimkiray.meowsync.core.network.SessionCookieJar
import io.github.aimkiray.meowsync.core.util.platformIoDispatcher
import io.github.aimkiray.meowsync.core.util.platformMainDispatcher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.io.IOException

/** Serializes startup, manual recovery, and credential edits across the same deployment switch. */
internal val serverSwitchMigrationMutex = Mutex()

class PendingServerSwitchResumer(
    private val settings: SettingsRepository,
    private val janitor: ServerSwitchJanitor,
    private val cookieJar: SessionCookieJar,
) {
    /** False means a reliably read empty marker, not a failed recovery. */
    suspend fun resumePendingServerSwitch(): Boolean = recoverOrSave(null)

    /** A manually confirmed target may replace a stranded marker, but must replay all cleanup. */
    suspend fun saveServer(target: String) {
        require(isHttpUrl(target.trim()) && serverSwitchKey(target) != null) { "invalid target server url" }
        recoverOrSave(target)
    }

    private suspend fun recoverOrSave(target: String?): Boolean = serverSwitchMigrationMutex.withLock {
        val wasReady = cookieJar.isReady()
        var beganSwitch = false
        var failedNewMark = false
        var enteredDestructivePhase = false
        try {
            val pending = readPending()
            if (pending != null && (!isHttpUrl(pending.trim()) || serverSwitchKey(pending) == null)) {
                throw IOException("invalid pending server switch marker")
            }
            if (pending == null) settings.migrateLegacyServerSettings()
            val previous = withContext(platformIoDispatcher) { settings.serverUrl.first() }
            val next = target ?: pending
            if (next != null && (pending != null ||
                    (previous.isNotBlank() && serverSwitchKey(previous) != serverSwitchKey(next)))) {
                cookieJar.beginServerSwitch()
                beganSwitch = true
                withContext(platformMainDispatcher) {
                    janitor.migrate(
                        mark = {
                            if (next != pending) {
                                try {
                                    settings.setPendingServerSwitch(next)
                                } catch (e: Exception) {
                                    failedNewMark = pending == null && serverSwitchKey(previous) != null
                                    throw e
                                }
                            }
                            enteredDestructivePhase = true
                        },
                        complete = {
                            settings.verifyServerCredentials()
                            settings.setPendingServerSwitch(null)
                            withContext(platformIoDispatcher) { cookieJar.finishServerSwitch() }
                        },
                    ) {
                        withContext(platformIoDispatcher) { cookieJar.clear() }
                        settings.setServerUrl(next)
                    }
                }
                true
            } else {
                if (target != null) {
                    if (previous.isBlank()) {
                        cookieJar.beginServerSwitch()
                        beganSwitch = true
                        enteredDestructivePhase = true
                        settings.clearDownloadTokenForServerSwitch()
                        withContext(platformIoDispatcher) { cookieJar.clear() }
                    }
                    settings.setServerUrl(target)
                }
                if (!wasReady || beganSwitch || target != null) {
                    settings.verifyServerCredentials()
                    withContext(platformIoDispatcher) { cookieJar.finishServerSwitch() }
                }
                janitor.setSyncReady(target != null || previous.isNotBlank())
                false
            }
        } catch (e: Exception) {
            if (failedNewMark || (e is CancellationException && beganSwitch && wasReady && !enteredDestructivePhase)) {
                // No cleanup ran. Reopen the old server only if the marker really did not commit.
                withContext(NonCancellable) {
                    if (runCatching { readPending() == null }.getOrDefault(false)) {
                        settings.verifyServerCredentials()
                        withContext(platformIoDispatcher) { cookieJar.finishServerSwitch() }
                        janitor.setSyncReady(true)
                    }
                }
            } else if (e !is CancellationException && (!wasReady || beganSwitch)) {
                janitor.setSyncReady(false)
            }
            throw e
        }
    }

    private suspend fun readPending(): String? = withContext(platformIoDispatcher) {
        val read = withTimeoutOrNull(READ_TIMEOUT_MS) { settings.pendingServerSwitch.first() to Unit }
            ?: throw IOException("server switch marker read timed out")
        read.first
    }

    private companion object { const val READ_TIMEOUT_MS = 5_000L }
}
