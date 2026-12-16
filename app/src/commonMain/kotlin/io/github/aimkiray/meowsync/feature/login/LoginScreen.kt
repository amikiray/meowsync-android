package io.github.aimkiray.meowsync.feature.login

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import io.github.aimkiray.meowsync.feature.onboarding.LocalNavEntryId
import io.github.aimkiray.meowsync.feature.onboarding.navigateTo
import io.github.aimkiray.meowsync.feature.onboarding.popEntrySafely
import io.github.aimkiray.meowsync.ui.adaptive.AdaptiveWidths
import io.github.aimkiray.meowsync.ui.adaptive.centeredMaxWidth
import io.github.aimkiray.meowsync.ui.components.SuppressSheetChrome
import io.github.aimkiray.meowsync.ui.ipod.authFormAppliesImePadding
import io.github.aimkiray.meowsync.ui.ipod.authFormAppliesStatusBarsPadding
import io.github.aimkiray.meowsync.ui.ipod.authFormCompact
import io.github.aimkiray.meowsync.ui.ipod.authFormVerticalPadding
import io.github.aimkiray.meowsync.ui.ipod.authHeroColor
import io.github.aimkiray.meowsync.ui.ipod.chromeIcon
import io.github.aimkiray.meowsync.ui.ipod.isIpodChrome
import io.github.aimkiray.meowsync.ui.pixel.PixelButton
import io.github.aimkiray.meowsync.ui.pixel.PixelButtonSize
import io.github.aimkiray.meowsync.ui.pixel.PixelButtonVariant
import io.github.aimkiray.meowsync.ui.pixel.PixelColors
import io.github.aimkiray.meowsync.ui.pixel.PixelIconButton
import io.github.aimkiray.meowsync.ui.pixel.PixelIcons
import io.github.aimkiray.meowsync.ui.pixel.PixelText
import io.github.aimkiray.meowsync.ui.pixel.PixelTextField
import io.github.aimkiray.meowsync.ui.pixel.PixelTypography
import io.github.aimkiray.meowsync.ui.pixel.chromeColor
import org.koin.compose.viewmodel.koinViewModel

/**
 * §13.1 login 屏——`login?setup=true` 双模（setup 首建管理员 / login 登录）。
 *
 * 导航契约（U5 NavHost）：`composable("login?setup={setup}")` 挂本屏；
 * 成功后 `home` 清栈跳转由 [NavTarget]/[navigateTo] 收口。
 *
 * W2 像素换皮（§6.2，同 §6.1 框架）：`PixelTextField` × 3（setup 含确认
 * 密码框，显隐 eye 走组件 `trailing` 槽）+ `PixelButton(Huge, Filled)` CTA
 * （busy 反馈=按钮内换文案，外零插槽——S-01）+ `SquareAlert` 行内错误；
 * `imePadding`/`verticalScroll`/`contentType` autofill 语义原样保留（D-8）。
 * 屏底色沿用 AppScaffold `pxBg`+扫描线底衬。
 */
@Composable
fun LoginScreen(
    navController: NavController,
    viewModel: LoginViewModel = koinViewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()

    LaunchedEffect(navController) {
        viewModel.navEvents.collect { navController.navigateTo(it) }
    }

    // 隐藏路由屏：在场（含退场动画）抑制底部 chrome，容器不骤缩
    SuppressSheetChrome()

    // 非 startDestination 再入（settings「去登录」/session 过期跳入）给显式返回
    // 逃生口——复刻 OnboardingScreen canGoBack 范式（S3-1）；login 作
    // startDestination 时 previousBackStackEntry==null 不显示
    val entryId = LocalNavEntryId.current
    val currentBackStackEntry by navController.currentBackStackEntryAsState()
    val canGoBack = remember(navController, currentBackStackEntry) {
        navController.previousBackStackEntry != null
    }
    Box(Modifier.fillMaxSize()) {
        LoginContent(
            isSetup = viewModel.isSetup,
            uiState = uiState,
            onUsernameChange = viewModel::onUsernameChange,
            onPasswordChange = viewModel::onPasswordChange,
            onConfirmChange = viewModel::onConfirmChange,
            onSubmit = viewModel::submit,
            onChangeServer = viewModel::changeServer,
        )
        if (canGoBack) {
            PixelIconButton(
                icon = PixelIcons.ArrowLeft,
                onClick = { navController.popEntrySafely(entryId) },
                contentDescription = "返回",
                boxed = false,
                // C-2：壳层常驻 0-inset，本钮自持 statusBars 内边距
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .statusBarsPadding()
                    .padding(4.dp),
            )
        }
    }
}

@Composable
private fun LoginContent(
    isSetup: Boolean,
    uiState: LoginViewModel.UiState,
    onUsernameChange: (String) -> Unit,
    onPasswordChange: (String) -> Unit,
    onConfirmChange: (String) -> Unit,
    onSubmit: () -> Unit,
    onChangeServer: () -> Unit,
) {
    // Compact vs the form slot (LCD 310), not the window (MIX Flip inner 720).
    BoxWithConstraints(Modifier.fillMaxSize()) {
    val ipod = isIpodChrome()
    val compact = authFormCompact(maxHeight)
    val tight = ipod && compact
    val heroColor = authHeroColor(ipod, PixelColors.pxText, PixelColors.pxPrimary)
    Column(
        modifier = Modifier
            .fillMaxSize()
            // Pixel keeps the inset; iPod frame already consumed system bars.
            .then(
                if (authFormAppliesStatusBarsPadding(ipod)) {
                    Modifier.statusBarsPadding()
                } else {
                    Modifier
                },
            )
            // Pixel keeps full-window IME padding; iPod LCD sits in a fixed top bezel
            // where subtracting window IME insets collapses the form slot to 0 dp.
            .then(
                if (authFormAppliesImePadding(ipod)) {
                    Modifier.imePadding()
                } else {
                    Modifier
                },
            )
            .verticalScroll(rememberScrollState())
            .padding(
                horizontal = if (compact) 16.dp else 28.dp,
                vertical = authFormVerticalPadding(ipod, compact),
            )
            .centeredMaxWidth(AdaptiveWidths.Form),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(
            imageVector = chromeIcon(PixelIcons.Lock),
            contentDescription = null,
            tint = chromeColor(heroColor),
            modifier = Modifier.size(if (compact) 28.dp else 40.dp),
        )
        Spacer(Modifier.height(if (tight) 4.dp else if (compact) 8.dp else 12.dp))
        PixelText(
            text = if (isSetup) "创建管理员账号" else "登录 MeowSync",
            // 标题含 CJK，固定 title 档（PixelBody=Fusion Pixel，全 API 像素安全）
            style = PixelTypography.title,
            color = heroColor,
        )
        Spacer(Modifier.height(if (tight) 4.dp else 8.dp))
        PixelText(
            text = if (isSetup) "该部署尚未初始化，请创建首个（管理员）账号"
            else "使用服务器账号登录",
            style = PixelTypography.bodySm,
            color = PixelColors.pxTextDim,
        )
        Spacer(Modifier.height(if (tight) 12.dp else if (compact) 20.dp else 28.dp))

        PixelTextField(
            value = uiState.username,
            onValueChange = onUsernameChange,
            // autofill 改走组件 contentType 参（落输入语义节点，比外层 merge
            // 更精确）；外层 mergeDescendants 随 F-03 trailing 槽落地撤除——
            // 再套会把 trailing 一并并入输入节点
            modifier = Modifier.fillMaxWidth(),
            label = "用户名",
            contentType = ContentType.Username,
            singleLine = true,
            enabled = !uiState.submitting,
            keyboardOptions = KeyboardOptions(
                autoCorrectEnabled = false,
                keyboardType = KeyboardType.Text,
                imeAction = ImeAction.Next,
            ),
        )
        Spacer(Modifier.height(if (tight) 8.dp else 12.dp))
        var passwordVisible by rememberSaveable { mutableStateOf(false) }
        PixelTextField(
            value = uiState.password,
            onValueChange = onPasswordChange,
            modifier = Modifier.fillMaxWidth(),
            label = "密码",
            singleLine = true,
            enabled = !uiState.submitting,
            visualTransformation = if (passwordVisible) {
                VisualTransformation.None
            } else {
                PasswordVisualTransformation()
            },
            keyboardOptions = KeyboardOptions(
                autoCorrectEnabled = false,
                keyboardType = KeyboardType.Password,
                imeAction = if (isSetup) ImeAction.Next else ImeAction.Done,
            ),
            // setup 模式下 IME 上是 Next（跳确认框）——KeyboardActions.Default
            // 即系统默认焦点流转，行为等价无需自写 defaultKeyboardAction
            keyboardActions = if (isSetup) {
                KeyboardActions.Default
            } else {
                KeyboardActions(onDone = { onSubmit() })
            },
            // 明文切换入组件 trailing 槽：视觉在框内右端、结构在字段 merge
            // 域外——TalkBack 独立可达节点（外层 Box+sibling 叠法废弃，S-01）
            trailing = {
                PixelIconButton(
                    icon = if (passwordVisible) PixelIcons.EyeOff else PixelIcons.Eye,
                    onClick = { passwordVisible = !passwordVisible },
                    contentDescription = if (passwordVisible) "隐藏密码" else "显示密码",
                    boxed = false,
                )
            },
            contentType =
                if (isSetup) ContentType.NewPassword else ContentType.Password,
        )
        if (isSetup) {
            Spacer(Modifier.height(12.dp))
            var confirmVisible by rememberSaveable { mutableStateOf(false) }
            // 失配即时提示：红框 + supporting 红字（与 LoginViewModel 提交侧
            // 「两次输入的密码不一致」逐字一致，S-01）
            val confirmMismatch = uiState.confirm.isNotEmpty() &&
                uiState.confirm != uiState.password
            PixelTextField(
                value = uiState.confirm,
                onValueChange = onConfirmChange,
                modifier = Modifier.fillMaxWidth(),
                label = "确认密码",
                singleLine = true,
                enabled = !uiState.submitting,
                visualTransformation = if (confirmVisible) {
                    VisualTransformation.None
                } else {
                    PasswordVisualTransformation()
                },
                isError = confirmMismatch,
                supporting = if (confirmMismatch) "两次输入的密码不一致" else null,
                keyboardOptions = KeyboardOptions(
                    autoCorrectEnabled = false,
                    keyboardType = KeyboardType.Password,
                    imeAction = ImeAction.Done,
                ),
                keyboardActions = KeyboardActions(onDone = { onSubmit() }),
                trailing = {
                    PixelIconButton(
                        icon = if (confirmVisible) PixelIcons.EyeOff else PixelIcons.Eye,
                        onClick = { confirmVisible = !confirmVisible },
                        contentDescription = if (confirmVisible) "隐藏密码" else "显示密码",
                        boxed = false,
                    )
                },
                contentType = ContentType.NewPassword,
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
                    imageVector = chromeIcon(PixelIcons.SquareAlert),
                    contentDescription = null,
                    tint = chromeColor(PixelColors.pxError),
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

        Spacer(Modifier.height(if (tight) 8.dp else if (compact) 16.dp else 28.dp))
        PixelButton(
            // busy 反馈只在按钮边界内（换文案+置灰）——按钮外零插槽，
            // 表单重心不随 submitting 跳动（S-01 选 A）
            label = if (uiState.submitting) {
                if (isSetup) "创建中…" else "登录中…"
            } else {
                if (isSetup) "创建并登录" else "登录"
            },
            onClick = onSubmit,
            // setup 态确认码失配即拦（confirm==password 且 password 非空
            // ⇒ confirm 必非空，无需另加 isNotEmpty）
            enabled = !uiState.submitting &&
                uiState.username.isNotBlank() && uiState.password.isNotEmpty() &&
                (!isSetup || uiState.confirm == uiState.password),
            size = PixelButtonSize.Huge,
            variant = PixelButtonVariant.Filled,
            icon = PixelIcons.Login,
            modifier = Modifier.fillMaxWidth(),
            fillWidth = true,
        )

        // §14 换服务器入口：未登录态即可达（连接失败/会话过期/部署错配时的
        // 改址出口）；setup 模式同显。submitting 中不禁用——用户可被永久
        // 失败困住，这是逃生口。Small 档不渲染 icon（PixelButton 内部裁剪）
        Spacer(Modifier.height(if (compact) 12.dp else 20.dp))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
            modifier = Modifier.fillMaxWidth(),
        ) {
            // 未加载（null）不渲染文本——消除首帧「未配置服务器」一闪；
            // 按钮始终在位（逃生口不因加载态缺位）
            uiState.serverUrl?.let { url ->
                PixelText(
                    text = url.ifBlank { "未配置服务器" },
                    style = PixelTypography.caption,
                    color = PixelColors.pxTextDim,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    // 只抢必要宽度——地址文本最长顶到按钮前，短地址仍居中成组；
                    // 裸地址对 TalkBack 无语境，补 contentDescription
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .semantics {
                            contentDescription = if (url.isBlank()) {
                                "未配置服务器"
                            } else {
                                "当前服务器：$url"
                            }
                        },
                )
            }
            Spacer(Modifier.width(8.dp))
            PixelButton(
                label = "更换服务器",
                onClick = onChangeServer,
                variant = PixelButtonVariant.Ghost,
                size = PixelButtonSize.Small,
            )
        }
    }
    }
}
