package dev.agentphone.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeContentPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import dev.agentphone.contracts.WallpaperMode

@Composable
internal fun SystemWallpaperHost(mode: WallpaperMode, content: @Composable () -> Unit) {
    val background = when (mode) {
        WallpaperMode.SYSTEM_WALLPAPER -> Color.Transparent
        WallpaperMode.THEME_BACKGROUND -> MaterialTheme.colorScheme.background
    }
    Box(Modifier.fillMaxSize().background(background).safeContentPadding()) {
        content()
    }
}
