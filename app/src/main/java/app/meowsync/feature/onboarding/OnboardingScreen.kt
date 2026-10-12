package app.meowsync.feature.onboarding

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavController
import app.meowsync.ui.adaptive.AdaptiveWidths
import app.meowsync.ui.adaptive.centeredMaxWidth
import app.meowsync.ui.components.SuppressSheetChrome
import app.meowsync.ui.pixel.PixelBadge
import app.meowsync.ui.pixel.PixelButton
import app.meowsync.ui.pixel.PixelButtonSize
import app.meowsync.ui.pixel.PixelButtonVariant
import app.meowsync.ui.pixel.PixelColors
import app.meowsync.ui.pixel.PixelIconButton
import app.meowsync.ui.pixel.PixelIcons
import app.meowsync.ui.pixel.PixelLoader
import app.meowsync.ui.pixel.PixelLoaderStyle
import app.meowsync.ui.pixel.PixelText
import app.meowsync.ui.pixel.PixelTextField
import app.meowsync.ui.pixel.PixelTypography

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
 * 返回兜底（Q5/S2-4）：`popBackStack` 栈空返回 false 时兜底跳 home 清栈——
 * 通知落地单栈（routeFor 只映射 player/downloads，作 startDestination 时
 * 返回栈为空）返回键/关闭钮不会退壳白屏。queue/lyrics 不会真作落地页，
 * 对它们本收口是防御性兜底。player/queue/lyrics/downloads 四屏共用。
 */
internal fun NavController.popOrHome() {
    if (!popBackStack()) {
        navigateTo(NavTarget("home", clearBackStack = true))
    }
}

/**
 * §13.1 onboarding 屏：server URL 输入（归一化提示 + http 明文警告）→
 * ping 探活 → 保存 → 按部署三态导航（login?setup=true / login / home）。
 *
 * 导航契约（U5 NavHost）：`onboarding` 路由挂本屏；
 * VM 发出 [NavTarget] 由本屏转 `NavController.navigate`。
 *
 * W2 像素换皮（§6.1，参照 Finamp `login_screen.dart` 层级 hero→说明→表单
 * →状态→CTA）：`PixelTextField` + `PixelButton(Huge, Filled)` +
 * `PixelBadge` 状态徽标 + `PixelLoader`；`imePadding`/`verticalScroll`
 * 原样保留（D-7）。屏底色沿用 AppScaffold 的 `pxBg`+CRT 扫描线底衬
 * （本屏保持透明，不叠底色防遮掉扫描线层）。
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

    // 隐藏路由屏：在场（含退场动画）抑制底部 chrome，容器不骤缩
    SuppressSheetChrome()

    // §14 非首装再入（login/settings 跳入）给显式取消逃生口——除系统返回键外
    // 加左上角返回按钮；首装态 onboarding 是 startDestination，
    // previousBackStackEntry==null → 不显示。remember(navController) 包住求值：
    // backStack 变化不经 StateFlow 触发重组，入口帧判定一次即可
    val canGoBack = remember(navController) { navController.previousBackStackEntry != null }
    Box(Modifier.fillMaxSize()) {
        OnboardingContent(
            uiState = uiState,
            onInputChange = viewModel::onInputChange,
            onSubmit = viewModel::submit,
        )
        if (canGoBack) {
            PixelIconButton(
                icon = PixelIcons.ArrowLeft,
                onClick = { navController.popBackStack() },
                contentDescription = "返回",
                boxed = false,
                // 无需 statusBarsPadding——AppScaffold 的 Scaffold 已消费系统 inset
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(4.dp),
            )
        }
    }
}

@Composable
private fun OnboardingContent(
    uiState: OnboardingViewModel.UiState,
    onInputChange: (String) -> Unit,
    onSubmit: () -> Unit,
) {
    val normalized = uiState.normalized
    // §6.1 小屏（372×428 外屏）：hero 降 title 档、横 padding 28→16；
    // 竖直滚动 + imePadding 兜底小视口可用性（D-7）。
    // 视口高取 LocalWindowInfo.containerSize（跟随窗口，折叠外屏正确——
    // LocalConfiguration 报的是整屏配置，lint ConfigurationScreenWidthHeight）
    val viewportHeightDp = with(LocalDensity.current) {
        LocalWindowInfo.current.containerSize.height.toDp()
    }
    val compact = viewportHeightDp < 500.dp
    Column(
        modifier = Modifier
            .fillMaxSize()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = if (compact) 16.dp else 28.dp, vertical = 16.dp)
            .centeredMaxWidth(AdaptiveWidths.Form),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        // hero：拉丁短词走 display（Silkscreen 街机字，CJK 落 Fusion Pixel）
        Icon(
            imageVector = PixelIcons.Server,
            contentDescription = null,
            tint = PixelColors.pxPrimary,
            modifier = Modifier.size(if (compact) 32.dp else 48.dp),
        )
        Spacer(Modifier.height(if (compact) 8.dp else 12.dp))
        PixelText(
            text = "MEOWSYNC",
            style = if (compact) PixelTypography.title else PixelTypography.display,
            color = PixelColors.pxPrimary,
        )
        Spacer(Modifier.height(8.dp))
        PixelText(
            text = "连接你的 MeowSync 服务器",
            style = PixelTypography.bodySm,
            color = PixelColors.pxTextDim,
        )
        Spacer(Modifier.height(if (compact) 20.dp else 32.dp))

        PixelTextField(
            value = uiState.input,
            onValueChange = onInputChange,
            modifier = Modifier.fillMaxWidth(),
            label = "服务器地址",
            placeholder = "http://192.168.1.5:3101",
            singleLine = true,
            enabled = !uiState.checking,
            isError = uiState.error != null ||
                (uiState.input.isNotBlank() && normalized.error != null),
            supporting = when {
                uiState.error != null -> uiState.error
                normalized.error != null && uiState.input.isNotBlank() ->
                    normalized.error
                normalized.url != null ->
                    "将保存为 ${normalized.url}"
                else -> "未填协议时默认 http://；支持路径前缀（如 /meowsync）"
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
                // §6.1 状态徽标：HTTP 明文连接走 pxWarn PixelBadge + bodySm
                PixelBadge(label = "HTTP", color = PixelColors.pxWarn)
                Spacer(Modifier.width(8.dp))
                PixelText(
                    text = "http:// 为明文连接，凭据与流量可被窃听；" +
                        "仅建议在可信局域网使用，公网部署请用 https://",
                    style = PixelTypography.bodySm,
                    color = PixelColors.pxWarn,
                )
            }
        }

        Spacer(Modifier.height(if (compact) 16.dp else 28.dp))
        PixelButton(
            label = if (uiState.checking) "正在连接…" else "连接并保存",
            onClick = onSubmit,
            enabled = uiState.submittable,
            size = PixelButtonSize.Huge,
            variant = PixelButtonVariant.Filled,
            modifier = Modifier.fillMaxWidth(),
        )
        // §6.1 CTA 下方 bodySm 提示；checking 时补行内菊花
        // （原按钮内 CircularProgressIndicator 语义平移至此）
        Spacer(Modifier.height(12.dp))
        if (uiState.checking) {
            PixelLoader(style = PixelLoaderStyle.Spin, label = null)
        } else {
            PixelText(
                text = "连接成功后将保存地址并进入下一步",
                style = PixelTypography.bodySm,
                color = PixelColors.pxTextDim,
            )
        }
    }
}
