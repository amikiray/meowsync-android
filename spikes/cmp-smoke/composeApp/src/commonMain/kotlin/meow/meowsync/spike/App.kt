package meow.meowsync.spike

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch

/**
 * 单屏冒烟 UI：baseUrl/账号/曲目 id 三个输入 + Ping/Login/SongUrl/AuthMe 四个动作
 * + 清除持久化。SPIKE_AUTO（simctl SIMCTL_CHILD_ 注入）可免点按自动跑动作序列，
 * 结果同步写 App 容器 Documents/s1-run.log。
 */
@Composable
fun App(autoSpec: String? = null) {
    MaterialTheme {
        Surface(modifier = Modifier.fillMaxSize()) {
            // S3：屏切换。SPIKE_SCREEN=font 或 SPIKE_FONT_PROBE 注入时冷启动直开字体屏；
            // 切换器本身两行按钮，S1 网络冒烟区在 screen==0 分支内原样可用。
            var screen by remember {
                mutableStateOf(
                    if (SpikePlatform.envValue("SPIKE_FONT_PROBE") != null ||
                        SpikePlatform.envValue("SPIKE_SCREEN") == "font"
                    ) 1 else 0
                )
            }
            val api = remember { ApiClient() }
            var baseUrl by remember { mutableStateOf("http://<LAN_HOST>:<PORT>") }
            var username by remember { mutableStateOf("spike") }
            var password by remember { mutableStateOf("<REDACTED_PASSWORD>") }
            var songId by remember { mutableStateOf("33894312") }
            var log by remember { mutableStateOf("") }
            var busy by remember { mutableStateOf(false) }
            var seq by remember { mutableStateOf(0) }
            val scope = rememberCoroutineScope()

            fun emit(line: String) {
                seq += 1
                val numbered = "#$seq $line"
                log += numbered + "\n"
                SpikePlatform.appendRunLog(numbered)
            }

            suspend fun runAction(action: String) {
                busy = true
                try {
                    when (action) {
                        "ping" -> emit(api.ping(baseUrl))
                        "login" -> emit(api.login(baseUrl, username, password))
                        "songurl" -> emit(api.songUrl(baseUrl, songId))
                        "me" -> emit(api.authMe(baseUrl))
                        "all" -> {
                            emit(api.ping(baseUrl))
                            emit(api.login(baseUrl, username, password))
                            emit(api.songUrl(baseUrl, songId))
                            emit(api.authMe(baseUrl))
                        }
                        else -> emit("未知动作: $action")
                    }
                } finally {
                    busy = false
                }
            }

            fun trigger(action: String) {
                if (busy) return
                scope.launch { runAction(action) }
            }

            LaunchedEffect(Unit) {
                val persisted = SpikePlatform.loadSession()
                emit("=== S1 CMP 冒烟冷启动 ===")
                emit(
                    "启动时持久化 ms_session: " +
                        (persisted?.let { "存在(${it.take(12)}…)" } ?: "无") +
                        " | SPIKE_AUTO=" + (autoSpec ?: "未设置") +
                        " | runLog=" + SpikePlatform.runLogPath()
                )
                autoSpec?.split(",")?.map { it.trim() }?.filter { it.isNotEmpty() }
                    ?.forEach { runAction(it) }
            }

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .safeDrawingPadding()
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(onClick = { screen = 0 }) { Text("S1 网络") }
                    OutlinedButton(onClick = { screen = 1 }) { Text("S3 字体") }
                }
                if (screen == 1) {
                    FontScreen(modifier = Modifier.weight(1f))
                } else {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                Text("S1 CMP 冒烟", style = MaterialTheme.typography.titleMedium)
                OutlinedTextField(
                    value = baseUrl,
                    onValueChange = { baseUrl = it },
                    label = { Text("Base URL") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = username,
                        onValueChange = { username = it },
                        label = { Text("user") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = password,
                        onValueChange = { password = it },
                        label = { Text("pass") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = songId,
                        onValueChange = { songId = it },
                        label = { Text("song id") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { trigger("ping") }, enabled = !busy) { Text("Ping") }
                    Button(onClick = { trigger("login") }, enabled = !busy) { Text("Login") }
                    Button(onClick = { trigger("songurl") }, enabled = !busy) { Text("SongUrl") }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { trigger("me") }, enabled = !busy) { Text("AuthMe 门控") }
                    Button(onClick = { trigger("all") }, enabled = !busy) { Text("Run All") }
                    OutlinedButton(
                        onClick = {
                            api.clearSession()
                            emit("已清除内存缓存+持久化 ms_session")
                        },
                        enabled = !busy
                    ) { Text("Clear Session") }
                }
                Text(
                    text = log,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                    lineHeight = 15.sp,
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .verticalScroll(rememberScrollState())
                )
                }
                }
            }
        }
    }
}
