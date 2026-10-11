package meow.meowsync.spike

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import meow.meowsync.spike.generated.resources.Res
import meow.meowsync.spike.generated.resources.fusion_pixel_12
import meow.meowsync.spike.generated.resources.silkfusion_merged_bold
import meow.meowsync.spike.generated.resources.silkfusion_merged_regular
import meow.meowsync.spike.generated.resources.silkscreen_bold
import meow.meowsync.spike.generated.resources.silkscreen_regular
import org.jetbrains.compose.resources.Font

/**
 * S3 字体证伪屏（规格 §6 S3）。
 *
 * 证伪对象：CMP/Skiko 的 `FontFamily(listOf(...))` 在 iOS 上是否做缺字回退，
 * 以及缺字落点（系统字体 vs 列表后续字体 vs tofu）。三选一定案候选：
 *   ① 接受系统回退（Android API<29 等价形态，规格判可接受）
 *   ② CTFontDescriptor cascade（严格 Silkscreen→FusionPixel 链）
 *   ③ 构建期 fontTools 合并单 ttf（tools/merge_font.py 产出探针字体）
 *
 * 渲染组（索引 = SPIKE_FONT_PROBE 取值）：
 *   0 系统默认 / 1 Silkscreen only / 2 FusionPixel only /
 *   3 级联 listOf(Silk,Fusion) / 4 反序级联 listOf(Fusion,Silk) / 5 合并体
 *
 * 探针模式（SIMCTL_CHILD_SPIKE_FONT_PROBE=N 注入）：只渲染该组样本行，
 * 白底黑字、逐行固定高度 → 六张截图同区域直接像素对拍，判定各组实际用字。
 */

private const val PROBE_TOP_PADDING = 50

/** 证伪样本串。第 5/6 行为「ー」U+30FC 缺字用例（fusion/silkscreen cmap 均无）。 */
private val SAMPLES = listOf(
    "MeowSync ABCabc 0123456789",
    "音乐同步·每日推荐",
    "ミュージックー サービスー",
    "abc音乐ミュー123",
    "ーーーーー",
    "AーBーCー12",
)

private const val BOLD_SAMPLE = "Bold MeowSync 0123456789"

private val GROUP_NAMES = listOf(
    "G0 系统默认 FontFamily.Default",
    "G1 Silkscreen only (reg+bold)",
    "G2 FusionPixel only",
    "G3 级联 listOf(Silk, SilkB, Fusion)",
    "G4 反序级联 listOf(Fusion, Silk)",
    "G5 合并体 SilkFusion(reg+bold)",
)

@Composable
fun FontScreen(modifier: Modifier = Modifier) {
    val probeIdx = remember { SpikePlatform.envValue("SPIKE_FONT_PROBE")?.toIntOrNull() }

    val silkReg = Font(Res.font.silkscreen_regular, FontWeight.Normal)
    val silkBold = Font(Res.font.silkscreen_bold, FontWeight.Bold)
    val fusion = Font(Res.font.fusion_pixel_12, FontWeight.Normal)
    val mergedReg = Font(Res.font.silkfusion_merged_regular, FontWeight.Normal)
    val mergedBold = Font(Res.font.silkfusion_merged_bold, FontWeight.Bold)

    val groups = listOf(
        FontFamily.Default,
        FontFamily(silkReg, silkBold),
        FontFamily(fusion),
        FontFamily(silkReg, silkBold, fusion),
        FontFamily(fusion, silkReg),
        FontFamily(mergedReg, mergedBold),
    )

    if (probeIdx != null && probeIdx in groups.indices) {
        ProbeContent(groups[probeIdx], modifier)
    } else {
        FullContent(groups, modifier)
    }
}

/** 探针屏：仅目标组样本行，固定布局供跨组像素对拍。 */
@Composable
private fun ProbeContent(family: FontFamily, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .background(Color.White)
            .padding(start = 12.dp, top = PROBE_TOP_PADDING.dp)
    ) {
        SAMPLES.forEach { s ->
            Box(modifier = Modifier.height(46.dp)) {
                Text(
                    text = s,
                    fontFamily = family,
                    fontWeight = FontWeight.Normal,
                    fontSize = 28.sp,
                    color = Color.Black,
                )
            }
            Spacer(modifier = Modifier.height(8.dp))
        }
        Box(modifier = Modifier.height(46.dp)) {
            Text(
                text = BOLD_SAMPLE,
                fontFamily = family,
                fontWeight = FontWeight.Bold,
                fontSize = 28.sp,
                color = Color.Black,
            )
        }
    }
}

/** 完整屏：全渲染组带标签 + U+30FC 说明 + CJK 输入法候选窗测试位。 */
@Composable
private fun FullContent(groups: List<FontFamily>, modifier: Modifier = Modifier) {
    var imeText by remember { mutableStateOf("") }
    val probeEnv = SpikePlatform.envValue("SPIKE_FONT_PROBE")
    // SPIKE_IME=1：冷启动自动聚焦输入框，供免点按 IME 候选窗验证
    val imeFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        if (SpikePlatform.envValue("SPIKE_IME") != null) imeFocus.requestFocus()
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 14.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text("S3 字体证伪", style = MaterialTheme.typography.titleMedium)
        Text(
            "SPIKE_FONT_PROBE=${probeEnv ?: "未设置(全组模式)"}；cmap 静态查：U+30FC「ー」两字体均无",
            fontSize = 11.sp,
            fontFamily = FontFamily.Monospace,
            color = Color.DarkGray,
        )
        Text(
            "CJK 输入法候选窗测试位：切中文键盘输入，观察候选窗与组字串渲染",
            fontSize = 12.sp,
            color = Color.DarkGray,
        )
        OutlinedTextField(
            value = imeText,
            onValueChange = { imeText = it },
            label = { Text("IME 测试输入框") },
            modifier = Modifier
                .fillMaxWidth()
                .focusRequester(imeFocus),
        )
        HorizontalDivider()

        groups.forEachIndexed { i, family ->
            Text(
                GROUP_NAMES[i],
                fontSize = 12.sp,
                fontFamily = FontFamily.Default,
                color = Color(0xFF0066CC),
            )
            SAMPLES.forEach { s ->
                Text(
                    text = s,
                    fontFamily = family,
                    fontWeight = FontWeight.Normal,
                    fontSize = 28.sp,
                    lineHeight = 32.sp,
                )
            }
            Text(
                text = BOLD_SAMPLE,
                fontFamily = family,
                fontWeight = FontWeight.Bold,
                fontSize = 28.sp,
                lineHeight = 32.sp,
            )
            Spacer(Modifier.height(4.dp))
            HorizontalDivider()
        }
        Spacer(Modifier.height(24.dp))
    }
}
