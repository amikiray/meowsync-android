package app.meowsync.feature.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import app.meowsync.BuildConfig

/** §14 关于面板的源码仓库链接 */
private const val REPO_URL = "https://github.com/aimkiray/meowsync"

/**
 * §14 关于面板（ModalBottomSheet）：版本号 + 构建号 + 当前服务器 +
 * /ping 连通性结果 + 源码链接。打开时自动触发一次 ping（onRefreshPing）。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AboutSheet(
    serverUrl: String,
    pingResult: String?,
    onRefreshPing: () -> Unit,
    onDismiss: () -> Unit,
) {
    val uriHandler = LocalUriHandler.current

    LaunchedEffect(Unit) { onRefreshPing() }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(modifier = Modifier.padding(bottom = 32.dp)) {
            Text(
                text = "MeowSync",
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
            Text(
                text = "自托管 MeowSync 服务的 Android 客户端",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp),
            )
            HorizontalDivider(modifier = Modifier.padding(vertical = 12.dp))

            ListItem(
                headlineContent = { Text("版本") },
                supportingContent = {
                    Text("${BuildConfig.VERSION_NAME}（构建 ${BuildConfig.VERSION_CODE}）")
                },
            )
            ListItem(
                headlineContent = { Text("服务器") },
                supportingContent = { Text(serverUrl.ifBlank { "未配置" }) },
            )
            ListItem(
                headlineContent = { Text("连通性（/ping）") },
                supportingContent = { Text(pingResult ?: "检测中…") },
                modifier = Modifier.clickable { onRefreshPing() },
            )
            ListItem(
                headlineContent = { Text("源码") },
                supportingContent = { Text(REPO_URL) },
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { runCatching { uriHandler.openUri(REPO_URL) } },
            )
        }
    }
}
