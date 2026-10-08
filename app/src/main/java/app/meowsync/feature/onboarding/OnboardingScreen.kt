package app.meowsync.feature.onboarding

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavController

/**
 * §13.1 路由跳转统一收口（U7 各屏共用）：
 * `clearBackStack` 时 `popUpTo(0) inclusive` 清栈——登录/ onboarding 完成
 * 进 home 后不允许返回到鉴权链路。
 */
internal fun NavController.navigateTo(target: NavTarget) {
    navigate(target.route) {
        launchSingleTop = true
        if (target.clearBackStack) {
            popUpTo(0) { inclusive = true }
        }
    }
}

/**
 * §13.1 onboarding 屏：server URL 输入（归一化提示 + http 明文警告）→
 * ping 探活 → 保存 → 按部署三态导航（login?setup=true / login / home）。
 *
 * 导航契约（U5 NavHost）：`onboarding` 路由挂本屏；
 * VM 发出 [NavTarget] 由本屏转 `NavController.navigate`。
 */
@Composable
fun OnboardingScreen(
    navController: NavController,
    viewModel: OnboardingViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsState()

    LaunchedEffect(navController) {
        viewModel.navEvents.collect { navController.navigateTo(it) }
    }

    OnboardingContent(
        uiState = uiState,
        onInputChange = viewModel::onInputChange,
        onSubmit = viewModel::submit,
    )
}

@Composable
private fun OnboardingContent(
    uiState: OnboardingViewModel.UiState,
    onInputChange: (String) -> Unit,
    onSubmit: () -> Unit,
) {
    val normalized = uiState.normalized
    Column(
        modifier = Modifier
            .fillMaxSize()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            text = "MeowSync",
            style = MaterialTheme.typography.displaySmall,
            color = MaterialTheme.colorScheme.primary,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = "连接你的 MeowSync 服务器",
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(32.dp))

        OutlinedTextField(
            value = uiState.input,
            onValueChange = onInputChange,
            modifier = Modifier.fillMaxWidth(),
            label = { Text("服务器地址") },
            placeholder = { Text("http://192.168.1.5:3101") },
            singleLine = true,
            enabled = !uiState.checking,
            isError = uiState.error != null ||
                (uiState.input.isNotBlank() && normalized.error != null),
            supportingText = {
                when {
                    uiState.error != null -> Text(uiState.error!!)
                    normalized.error != null && uiState.input.isNotBlank() ->
                        Text(normalized.error)
                    normalized.url != null ->
                        Text("将保存为 ${normalized.url}")
                    else -> Text("未填协议时默认 http://；支持路径前缀（如 /meowsync）")
                }
            },
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Uri,
                imeAction = ImeAction.Done,
            ),
            keyboardActions = KeyboardActions(onDone = { onSubmit() }),
        )

        if (normalized.cleartext) {
            Spacer(Modifier.height(12.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Filled.Warning,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.tertiary,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.size(8.dp))
                Text(
                    text = "http:// 为明文连接，凭据与流量可被窃听；" +
                        "仅建议在可信局域网使用，公网部署请用 https://",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.tertiary,
                )
            }
        }

        Spacer(Modifier.height(28.dp))
        Button(
            onClick = onSubmit,
            enabled = uiState.submittable,
            modifier = Modifier.fillMaxWidth(),
        ) {
            if (uiState.checking) {
                CircularProgressIndicator(
                    modifier = Modifier.size(20.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.onPrimary,
                )
                Spacer(Modifier.size(10.dp))
                Text("正在连接…")
            } else {
                Text("连接并保存")
            }
        }
    }
}
