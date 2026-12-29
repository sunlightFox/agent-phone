package dev.agentphone.app

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import dev.agentphone.app.theme.AgentPhoneTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WALLPAPER)
        setContent {
            AgentPhoneTheme {
                // TODO: desktop lane 合入后在此订阅目录、外观和装入快照，渲染 DesktopScreen。
                // 空目录保持透明空白，不发布尚未装好的可点击图标。
                Box(Modifier.fillMaxSize())
            }
        }
    }
}
