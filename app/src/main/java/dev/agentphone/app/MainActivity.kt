package dev.agentphone.app

import android.content.Context
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import dev.agentphone.app.theme.AgentPhoneTheme
import dev.agentphone.catalog.CatalogBootstrap
import dev.agentphone.desktop.DesktopScreen
import dev.agentphone.desktop.rememberHostAppearance

class MainActivity : ComponentActivity() {
    private companion object {
        private var catalogInstance: CatalogBootstrap? = null

        @Synchronized
        fun catalogFor(applicationContext: Context): CatalogBootstrap =
            catalogInstance ?: CatalogBootstrap.create(applicationContext).also {
                it.coordinator.start()
                catalogInstance = it
            }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WALLPAPER)
        val catalog = catalogFor(applicationContext)
        setContent {
            val appearance = rememberHostAppearance()
            val router = remember { AndroidDesktopEntryRouter() }
            var snapshot by remember { mutableStateOf(catalog.store.snapshot()) }
            DisposableEffect(catalog) {
                val subscription = catalog.store.subscribe { value -> runOnUiThread { snapshot = value } }
                onDispose { subscription.close() }
            }
            AgentPhoneTheme(isDarkTheme = appearance.isDarkTheme, fontScale = appearance.fontScale) {
                DesktopScreen(
                    snapshot = snapshot,
                    appearance = appearance,
                    onLaunch = { request -> router.route(request) },
                    onRetry = { request -> catalog.coordinator.retry(request.appId) },
                )
            }
        }
    }
}
