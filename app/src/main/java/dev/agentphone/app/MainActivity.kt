package dev.agentphone.app

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.remember
import dev.agentphone.app.theme.AgentPhoneTheme
import dev.agentphone.contracts.BootstrapSnapshot
import dev.agentphone.contracts.DesktopCatalogSnapshot
import dev.agentphone.desktop.DesktopScreen
import dev.agentphone.desktop.rememberHostAppearance

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WALLPAPER)
        setContent {
            val appearance = rememberHostAppearance()
            val router = remember { AndroidDesktopEntryRouter() }
            val snapshot = remember {
                DesktopCatalogSnapshot(0, emptyList(), BootstrapSnapshot(emptyList()))
            }
            AgentPhoneTheme(isDarkTheme = appearance.isDarkTheme, fontScale = appearance.fontScale) {
                DesktopScreen(
                    snapshot = snapshot,
                    appearance = appearance,
                    onLaunch = { request -> router.route(request) },
                    onRetry = { /* TODO: 接入 bootstrap 单项重试。 */ },
                )
            }
        }
    }
}
