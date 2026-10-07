package app.meowsync

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable

// TODO(U5): replace —— U1 交付的最小临时壳，仅保证工程可编译可安装；
// 正式实现为 @AndroidEntryPoint + MeowSyncTheme + AppScaffold + SessionManager.events 收集（§3.6）。
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { Placeholder() }
    }
}

@Composable
private fun Placeholder() = Text("MeowSync")
