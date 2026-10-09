package app.meowsync.feature.login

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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.contentType
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavController
import app.meowsync.feature.onboarding.navigateTo
import app.meowsync.ui.pixel.PixelButton
import app.meowsync.ui.pixel.PixelButtonSize
import app.meowsync.ui.pixel.PixelButtonVariant
import app.meowsync.ui.pixel.PixelColors
import app.meowsync.ui.pixel.PixelIcons
import app.meowsync.ui.pixel.PixelLoader
import app.meowsync.ui.pixel.PixelLoaderStyle
import app.meowsync.ui.pixel.PixelText
import app.meowsync.ui.pixel.PixelTextField
import app.meowsync.ui.pixel.PixelTypography

/**
 * §13.1 login 屏——`login?setup=true` 双模（setup 首建管理员 / login 登录）。
 *
 * 导航契约（U5 NavHost）：`composable("login?setup={setup}")` 挂本屏；
 * 成功后 `home` 清栈跳转由 [NavTarget]/[navigateTo] 收口。
 *
 * W2 像素换皮（§6.2，同 §6.1 框架）：`PixelTextField` × 3（setup 含确认
 * 密码框）+ `PixelButton(Huge, Filled)` CTA + `PixelLoader` +
 * `SquareAlert` 行内错误；`imePadding`/`verticalScroll`/`contentType`
 * autofill 语义原样保留（D-8）。屏底色沿用 AppScaffold `pxBg`+扫描线底衬。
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
    // §6.1/6.2 小屏（372×428 外屏）：横 padding 28→16（D-8）；hero 固定
    // title 档——display 档在 API26–28 无链式字体回退，CJK 会落系统字体。
    // 视口高取 LocalWindowInfo.containerSize（跟随窗口，同 OnboardingScreen）
    val viewportHeightDp = with(LocalDensity.current) {
        LocalWindowInfo.current.containerSize.height.toDp()
    }
    val compact = viewportHeightDp < 500.dp
    Column(
        modifier = Modifier
            .fillMaxSize()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = if (compact) 16.dp else 28.dp, vertical = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(
            imageVector = PixelIcons.Lock,
            contentDescription = null,
            tint = PixelColors.pxPrimary,
            modifier = Modifier.size(if (compact) 28.dp else 40.dp),
        )
        Spacer(Modifier.height(if (compact) 8.dp else 12.dp))
        PixelText(
            text = if (isSetup) "创建管理员账号" else "登录 MeowSync",
            // 标题含 CJK，固定 title 档（PixelBody=Fusion Pixel，全 API 像素安全）
            style = PixelTypography.title,
            color = PixelColors.pxPrimary,
        )
        Spacer(Modifier.height(8.dp))
        PixelText(
            text = if (isSetup) "该部署尚未初始化，请创建首个（管理员）账号"
            else "使用服务器账号登录",
            style = PixelTypography.bodySm,
            color = PixelColors.pxTextDim,
        )
        Spacer(Modifier.height(if (compact) 20.dp else 28.dp))

        PixelTextField(
            value = uiState.username,
            onValueChange = onUsernameChange,
            // autofill 提示挂 Modifier.contentType（KeyboardOptions.contentType 已从
            // foundation 移除，改走 semantics 承载）；mergeDescendants 把内层
            // BasicTextField 语义并入同一节点，保住 autofill 关联
            modifier = Modifier
                .fillMaxWidth()
                .semantics(mergeDescendants = true) {
                    contentType = ContentType.Username
                },
            label = "用户名",
            singleLine = true,
            enabled = !uiState.submitting,
            keyboardOptions = KeyboardOptions(
                autoCorrectEnabled = false,
                keyboardType = KeyboardType.Text,
                imeAction = ImeAction.Next,
            ),
        )
        Spacer(Modifier.height(12.dp))
        PixelTextField(
            value = uiState.password,
            onValueChange = onPasswordChange,
            modifier = Modifier
                .fillMaxWidth()
                .semantics(mergeDescendants = true) {
                    contentType =
                        if (isSetup) ContentType.NewPassword else ContentType.Password
                },
            label = "密码",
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
            PixelTextField(
                value = uiState.confirm,
                onValueChange = onConfirmChange,
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics(mergeDescendants = true) {
                        contentType = ContentType.NewPassword
                    },
                label = "确认密码",
                singleLine = true,
                enabled = !uiState.submitting,
                visualTransformation = PasswordVisualTransformation(),
                isError = uiState.confirm.isNotEmpty() &&
                    uiState.confirm != uiState.password,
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
            // 行内错误：像素图标 + bodySm（§6.2 pixel error inline）
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = PixelIcons.SquareAlert,
                    contentDescription = null,
                    tint = PixelColors.pxError,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(Modifier.width(8.dp))
                PixelText(
                    text = uiState.error!!,
                    style = PixelTypography.bodySm,
                    color = PixelColors.pxError,
                )
            }
        }

        Spacer(Modifier.height(if (compact) 16.dp else 28.dp))
        PixelButton(
            label = if (isSetup) "创建并登录" else "登录",
            onClick = onSubmit,
            enabled = !uiState.submitting &&
                uiState.username.isNotBlank() && uiState.password.isNotEmpty(),
            size = PixelButtonSize.Huge,
            variant = PixelButtonVariant.Filled,
            icon = PixelIcons.Login,
            modifier = Modifier.fillMaxWidth(),
        )
        // 提交中行内菊花（原按钮内 CircularProgressIndicator 语义平移至此）
        if (uiState.submitting) {
            Spacer(Modifier.height(12.dp))
            PixelLoader(style = PixelLoaderStyle.Spin, label = null)
        }
    }
}
