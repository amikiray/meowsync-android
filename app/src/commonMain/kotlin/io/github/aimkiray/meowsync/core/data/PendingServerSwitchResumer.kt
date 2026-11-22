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
        recoverOrSave(target)
    }

    private suspend fun recoverOrSave(target: String?): Boolean = serverSwitchMigrationMutex.withLock {
        cookieJar.beginServerSwitch()
        var failedNewMark = false
        try {
            val pending = readPending()
            if (pending != null && serverSwitchKey(pending) == null) {
                throw IOException("invalid pending server switch marker")
            }
            if (pending == null) settings.migrateLegacyServerSettings()
            val previous = settings.serverUrl.first()
            val next = target ?: pending
            if (next != null && (pending != null ||
                    (previous.isNotBlank() && serverSwitchKey(previous) != serverSwitchKey(next)))) {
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
                        },
                        complete = {
                            settings.verifyServerCredentials()
                            settings.setPendingServerSwitch(null)
                            cookieJar.finishServerSwitch()
                        },
                    ) {
                        cookieJar.clear()
                        settings.setServerUrl(next)
                    }
                }
                true
            } else {
                if (target != null) {
                    if (previous.isBlank()) {
                        settings.clearDownloadTokenForServerSwitch()
                        cookieJar.clear()
                    }
                    settings.setServerUrl(target)
                }
                settings.verifyServerCredentials()
                cookieJar.finishServerSwitch()
                janitor.setSyncReady(target != null || previous.isNotBlank())
                false
            }
        } catch (e: Exception) {
            if (failedNewMark) {
                // No cleanup ran. Reopen the old server only if the marker really did not commit.
                withContext(NonCancellable) {
                    if (runCatching { readPending() == null }.getOrDefault(false)) {
                        settings.verifyServerCredentials()
                        cookieJar.finishServerSwitch()
                        janitor.setSyncReady(true)
                    }
                }
            } else if (e !is CancellationException) {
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
