package app.meowsync.feature.login

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.semantics.contentType
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavController
import app.meowsync.feature.onboarding.navigateTo

/**
 * §13.1 login 屏——`login?setup=true` 双模（setup 首建管理员 / login 登录）。
 *
 * 导航契约（U5 NavHost）：`composable("login?setup={setup}")` 挂本屏；
 * 成功后 `home` 清栈跳转由 [NavTarget]/[navigateTo] 收口。
 */
@Composable
fun LoginScreen(
    navController: NavController,
    viewModel: LoginViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsState()

    LaunchedEffect(navController) {
        viewModel.navEvents.collect { navController.navigateTo(it) }
    }

    LoginContent(
        isSetup = viewModel.isSetup,
        uiState = uiState,
        onUsernameChange = viewModel::onUsernameChange,
        onPasswordChange = viewModel::onPasswordChange,
        onConfirmChange = viewModel::onConfirmChange,
        onSubmit = viewModel::submit,
    )
}

@Composable
private fun LoginContent(
    isSetup: Boolean,
    uiState: LoginViewModel.UiState,
    onUsernameChange: (String) -> Unit,
    onPasswordChange: (String) -> Unit,
    onConfirmChange: (String) -> Unit,
    onSubmit: () -> Unit,
) {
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
            text = if (isSetup) "创建管理员账号" else "登录 MeowSync",
            style = MaterialTheme.typography.headlineMedium,
            color = MaterialTheme.colorScheme.primary,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = if (isSetup) "该部署尚未初始化，请创建首个（管理员）账号"
            else "使用服务器账号登录",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(28.dp))

        OutlinedTextField(
            value = uiState.username,
            onValueChange = onUsernameChange,
            // autofill 提示挂 Modifier.contentType（KeyboardOptions.contentType 已从
            // foundation 移除，改走 semantics 承载）
            modifier = Modifier
                .fillMaxWidth()
                .semantics { contentType = ContentType.Username },
            label = { Text("用户名") },
            singleLine = true,
            enabled = !uiState.submitting,
            keyboardOptions = KeyboardOptions(
                autoCorrectEnabled = false,
                keyboardType = KeyboardType.Text,
                imeAction = ImeAction.Next,
            ),
        )
        Spacer(Modifier.height(12.dp))
        OutlinedTextField(
            value = uiState.password,
            onValueChange = onPasswordChange,
            modifier = Modifier
                .fillMaxWidth()
                .semantics {
                    contentType =
                        if (isSetup) ContentType.NewPassword else ContentType.Password
                },
            label = { Text("密码") },
            singleLine = true,
            enabled = !uiState.submitting,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(
                autoCorrectEnabled = false,
                keyboardType = KeyboardType.Password,
                imeAction = if (isSetup) ImeAction.Next else ImeAction.Done,
            ),
            // setup 模式下 IME 上是 Next（跳确认框）——onNext 交给系统焦点流转即可
            keyboardActions = if (isSetup) {
                KeyboardActions(onNext = { defaultKeyboardAction(ImeAction.Next) })
            } else {
                KeyboardActions(onDone = { onSubmit() })
            },
        )
        if (isSetup) {
            Spacer(Modifier.height(12.dp))
            OutlinedTextField(
                value = uiState.confirm,
                onValueChange = onConfirmChange,
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics { contentType = ContentType.NewPassword },
                label = { Text("确认密码") },
                singleLine = true,
                enabled = !uiState.submitting,
                visualTransformation = PasswordVisualTransformation(),
                isError = uiState.confirm.isNotEmpty() && uiState.confirm != uiState.password,
                keyboardOptions = KeyboardOptions(
                    autoCorrectEnabled = false,
                    keyboardType = KeyboardType.Password,
                    imeAction = ImeAction.Done,
                ),
                keyboardActions = KeyboardActions(onDone = { onSubmit() }),
            )
        }

        if (uiState.error != null) {
            Spacer(Modifier.height(12.dp))
            Text(
                text = uiState.error!!,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }

        Spacer(Modifier.height(28.dp))
        Button(
            onClick = onSubmit,
            enabled = !uiState.submitting &&
                uiState.username.isNotBlank() && uiState.password.isNotEmpty(),
            modifier = Modifier.fillMaxWidth(),
        ) {
            if (uiState.submitting) {
                CircularProgressIndicator(
                    modifier = Modifier.size(20.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.onPrimary,
                )
                Spacer(Modifier.size(10.dp))
            }
            Text(if (isSetup) "创建并登录" else "登录")
        }
    }
}
