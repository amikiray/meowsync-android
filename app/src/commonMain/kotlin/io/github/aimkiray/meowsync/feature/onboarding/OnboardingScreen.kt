package io.github.aimkiray.meowsync.feature.onboarding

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
import androidx.compose.runtime.remember
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import io.github.aimkiray.meowsync.core.util.platformLogWarn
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
import io.github.aimkiray.meowsync.ui.pixel.PixelBadge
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
import kotlin.coroutines.cancellation.CancellationException
import org.koin.compose.viewmodel.koinViewModel

// `navigateTo`/`popOrHome` 已随 T6d-S3 迁 commonMain
//（feature/onboarding/OnboardingNav.kt，同包 internal——下方调用零改）。

/**
 * §13.1 onboarding 屏：server URL 输入（归一化提示 + http 明文警告）→
 * ping 探活 → 保存 → 按部署三态导航（login?setup=true / login / home）。
 *
 * 导航契约（U5 NavHost）：`onboarding` 路由挂本屏；
 * VM 发出 [NavTarget] 由本屏转 `NavController.navigate`。
 *
 * W2 像素换皮（§6.1，参照 Finamp `login_screen.dart` 层级 hero→说明→表单
 * →状态→CTA）：`PixelTextField` + `PixelButton(Huge, Filled)` +
 * `PixelBadge` 状态徽标（busy 反馈=按钮内换文案——S-01）；
 * `imePadding`/`verticalScroll`
 * 原样保留（D-7）。屏底色沿用 AppScaffold 的 `pxBg`+CRT 扫描线底衬
 * （本屏保持透明，不叠底色防遮掉扫描线层）。
 */
@Composable
fun OnboardingScreen(
    navController: NavController,
    viewModel: OnboardingViewModel = koinViewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()

    LaunchedEffect(navController) {
        viewModel.navEvents.collect { target ->
            // G3-诊断：navigateTo 抛错在 K/N LaunchedEffect 内即 terminate，
            // 先落 NSLog 留证再重抛（android 同径已有 UncaughtHandler 日志）。
            try {
                navController.navigateTo(target)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                platformLogWarn("G3", "onboarding navigateTo(${target.route}) failed", e)
                throw e
            }
        }
    }

    // 隐藏路由屏：在场（含退场动画）抑制底部 chrome，容器不骤缩
    SuppressSheetChrome()

    // §14 非首装再入（login/settings 跳入）给显式取消逃生口——除系统返回键外
    // 加左上角返回按钮；首装态 onboarding 是 startDestination，
    // previousBackStackEntry==null → 不显示。remember(navController) 包住求值：
    // backStack 变化不经 StateFlow 触发重组，入口帧判定一次即可
    val entryId = LocalNavEntryId.current
    val currentBackStackEntry by navController.currentBackStackEntryAsState()
    val canGoBack = remember(navController, currentBackStackEntry) {
        navController.previousBackStackEntry != null
    }
    Box(Modifier.fillMaxSize()) {
        OnboardingContent(
            uiState = uiState,
            onInputChange = viewModel::onInputChange,
            onSubmit = viewModel::submit,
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
private fun OnboardingContent(
    uiState: OnboardingViewModel.UiState,
    onInputChange: (String) -> Unit,
    onSubmit: () -> Unit,
) {
    val normalized = uiState.normalized
    // Compact vs the form slot (LCD 310), not the window.
    BoxWithConstraints(Modifier.fillMaxSize()) {
    val ipod = isIpodChrome()
    val compact = authFormCompact(maxHeight)
    val tight = ipod && compact
    val heroColor = authHeroColor(ipod, PixelColors.pxText, PixelColors.pxPrimary)
    Column(
        modifier = Modifier
            .fillMaxSize()
            .then(
                if (authFormAppliesStatusBarsPadding(ipod)) {
                    Modifier.statusBarsPadding()
                } else {
                    Modifier
                },
            )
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
        // hero：拉丁短词走 display（Silkscreen 街机字，CJK 落 Fusion Pixel）
        Icon(
            imageVector = chromeIcon(PixelIcons.Server),
            contentDescription = null,
            tint = chromeColor(heroColor),
            modifier = Modifier.size(if (compact) 32.dp else 48.dp),
        )
        Spacer(Modifier.height(if (tight) 4.dp else if (compact) 8.dp else 12.dp))
        PixelText(
            text = "MEOWSYNC",
            style = if (compact) PixelTypography.title else PixelTypography.display,
            color = heroColor,
        )
        Spacer(Modifier.height(if (tight) 4.dp else 8.dp))
        PixelText(
            text = "连接你的 MeowSync 服务器",
            style = PixelTypography.bodySm,
            color = PixelColors.pxTextDim,
        )
        Spacer(Modifier.height(if (tight) 12.dp else if (compact) 20.dp else 32.dp))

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

        Spacer(Modifier.height(if (tight) 8.dp else if (compact) 16.dp else 28.dp))
        PixelButton(
            label = if (uiState.checking) "正在连接…" else "连接并保存",
            onClick = onSubmit,
            enabled = uiState.submittable,
            size = PixelButtonSize.Huge,
            variant = PixelButtonVariant.Filled,
            modifier = Modifier.fillMaxWidth(),
            fillWidth = true,
        )
        // §6.1 CTA 下方 bodySm 提示恒渲染——busy 反馈收进按钮内（label 换
        // 「正在连接…」），本槽不再插/换件（S-01 按钮外零插槽不变量）
        Spacer(Modifier.height(12.dp))
        PixelText(
            text = "连接成功后将保存地址并进入下一步",
            style = PixelTypography.bodySm,
            color = PixelColors.pxTextDim,
        )
    }
    }
}
