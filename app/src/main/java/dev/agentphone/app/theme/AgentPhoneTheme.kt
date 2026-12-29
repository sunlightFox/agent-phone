package dev.agentphone.app.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density

/** 跟随系统深浅色和可用的动态配色，不用硬编码品牌色覆盖宿主主题。 */
@Composable
fun AgentPhoneTheme(
    isDarkTheme: Boolean? = null,
    fontScale: Float = LocalDensity.current.fontScale,
    content: @Composable () -> Unit,
) {
    val dark = isDarkTheme ?: isSystemInDarkTheme()
    val colors = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        val context = LocalContext.current
        if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
    } else {
        if (dark) darkColorScheme() else lightColorScheme()
    }
    val density = Density(LocalDensity.current.density, fontScale)
    CompositionLocalProvider(LocalDensity provides density) {
        MaterialTheme(colorScheme = colors, content = content)
    }
}
