package io.github.aimkiray.meowsync.feature.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import io.github.aimkiray.meowsync.ui.pixel.PixelBottomSheet
import io.github.aimkiray.meowsync.ui.pixel.PixelColors
import io.github.aimkiray.meowsync.ui.pixel.PixelDivider
import io.github.aimkiray.meowsync.ui.pixel.PixelSettingTile
import io.github.aimkiray.meowsync.ui.pixel.PixelText
import io.github.aimkiray.meowsync.ui.pixel.PixelTypography

/** §14 关于面板的源码仓库链接 */
private const val REPO_URL = "https://github.com/aimkiray/meowsync"

/**
 * §14/§6.16 关于面板（`PixelBottomSheet`）：版本号 + 构建号 + 当前服务器 +
 * /ping 连通性结果 + 源码链接 + 开源许可区（§7.4：字体 OFL×2 + 图标 MIT，
 * 静态文案，全文见 `assets/licenses/`）。打开时自动触发一次 ping。
 */
@OptIn(ExperimentalMaterial3Api::class) // PixelBottomSheet 签名含 SheetState（行为壳仍 M3）
@Composable
fun AboutSheet(
    serverUrl: String,
    pingResult: String?,
    onRefreshPing: () -> Unit,
    onDismiss: () -> Unit,
) {
    val uriHandler = LocalUriHandler.current

    LaunchedEffect(Unit) { onRefreshPing() }

    PixelBottomSheet(onDismiss = onDismiss) {
        Column(
            modifier = Modifier
                .verticalScroll(rememberScrollState())
                .padding(bottom = 16.dp),
        ) {
            PixelText(
                text = "MeowSync",
                style = PixelTypography.title,
                color = PixelColors.pxPrimary,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            )
            PixelText(
                text = "自托管 MeowSync 音乐服务客户端",
                style = PixelTypography.bodySm,
                color = PixelColors.pxTextDim,
                modifier = Modifier.padding(horizontal = 12.dp),
            )
            PixelDivider(modifier = Modifier.padding(vertical = 12.dp))

            PixelSettingTile(
                headline = "版本",
                supporting = "$appVersionName（构建 $appVersionCode）",
            )
            PixelSettingTile(
                headline = "服务器",
                supporting = serverUrl.ifBlank { "未配置" },
            )
            PixelSettingTile(
                headline = "连通性（/ping）",
                supporting = pingResult ?: "检测中…",
                // ping 失败文案较长——3 行截断而非单行省略号掐尾（S2-5）
                supportingMaxLines = 3,
                onClick = onRefreshPing,
            )
            PixelSettingTile(
                headline = "源码",
                supporting = REPO_URL,
                onClick = { runCatching { uriHandler.openUri(REPO_URL) } },
            )

            // §7.4 开源许可区——三行静态文本（OFL×2 + MIT）
            PixelDivider(modifier = Modifier.padding(vertical = 12.dp))
            PixelText(
                text = "开源许可",
                style = PixelTypography.caption,
                color = PixelColors.pxPrimary,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            )
            PixelSettingTile(
                headline = "pixelarticons",
                supporting = "MIT License · © Gerrit Halfmann",
            )
            PixelSettingTile(
                headline = "Fusion Pixel",
                supporting = "SIL Open Font License 1.1 · © TakWolf",
            )
            PixelSettingTile(
                headline = "Silkscreen",
                supporting = "SIL Open Font License 1.1 · © The Silkscreen Project Authors",
            )
        }
    }
}
