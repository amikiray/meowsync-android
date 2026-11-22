package io.github.aimkiray.meowsync.core.download

import okio.BufferedSink
import okio.Path
import platform.Foundation.NSUUID

internal fun closeQuietly(s: BufferedSink?) {
    if (s != null) runCatching { s.close() }
}

internal fun stagedSiblingFileName(partFileName: String): String =
    partFileName.removeSuffix(".part") + ".staged.part"

internal fun stagedPathFor(partFile: PlatformFile): Path {
    // A cancelled URLSession task can finish after its replacement has started.
    val attempt = "${partFile.getName().removeSuffix(".part")}.${NSUUID().UUIDString}.part"
    return requireNotNull(partFile.getParentFile()).path / stagedSiblingFileName(attempt)
}
