package io.github.aimkiray.meowsync.core.util

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers

/** Android actual：`Dispatchers.IO` 逐字透传。 */
internal actual val platformIoDispatcher: CoroutineDispatcher = Dispatchers.IO
