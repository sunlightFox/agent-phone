package dev.agentphone.desktop

import android.app.WallpaperManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.database.ContentObserver
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.agentphone.contracts.DesktopAppearance
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withContext

private const val TAG = "HostAppearance"
private val observedKeys = listOf(CELLS_SIZE, ICON_SCALE, Settings.System.FONT_SCALE)

private fun Configuration.darkTheme(): Boolean? = when (uiMode and Configuration.UI_MODE_NIGHT_MASK) {
    Configuration.UI_MODE_NIGHT_YES -> true
    Configuration.UI_MODE_NIGHT_NO -> false
    else -> null
}

class HostAppearanceReader(private val context: Context) {
    private val resolver = context.contentResolver

    @Suppress("DEPRECATION")
    private fun homeProvider(): String {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        val packages = context.packageManager
        val name = runCatching {
            packages.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName
        }.getOrNull() ?: return "不可见"
        val version = runCatching { packages.getPackageInfo(name, 0).longVersionCode }.getOrNull()
        return "$name@$version"
    }

    fun read(): DesktopAppearance {
        val configuration = context.resources.configuration
        val settings = HostSettings(
            cells = runCatching { Settings.System.getString(resolver, CELLS_SIZE) },
            iconScale = runCatching { Settings.System.getString(resolver, ICON_SCALE) },
            darkTheme = configuration.darkTheme(),
            configurationScale = configuration.fontScale,
            systemScale = runCatching { Settings.System.getFloat(resolver, Settings.System.FONT_SCALE) },
            wallpaperSupported = runCatching {
                context.getSystemService(WallpaperManager::class.java)?.isWallpaperSupported == true
            },
        )
        val appearance = resolveAppearance(settings)
        Log.d(
            TAG,
            "build=${Build.DISPLAY} HOME=${homeProvider()} $CELLS_SIZE=${settings.cells} " +
                "$ICON_SCALE=${settings.iconScale} FONT_SCALE=${settings.systemScale} " +
                "appearance=$appearance",
        )
        return appearance
    }
}

@Composable
fun rememberHostAppearance(): DesktopAppearance {
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val appearance by produceState(
        DesktopAppearance(
            isDarkTheme = configuration.darkTheme(),
            fontScale = configuration.fontScale.takeIf { it.isFinite() && it > 0f } ?: 1f,
        ),
        context,
        lifecycle,
        configuration,
    ) {
        val reader = HostAppearanceReader(context)
        val resolver = context.contentResolver
        val refresh = Channel<Unit>(Channel.CONFLATED)
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                refresh.trySend(Unit)
            }
        }
        val resume = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) refresh.trySend(Unit)
        }

        try {
            // 单个厂商键拒绝订阅时，其他键仍可实时更新。
            for (key in observedKeys) {
                runCatching {
                    resolver.registerContentObserver(Settings.System.getUriFor(key), false, observer)
                }.onFailure { Log.d(TAG, "无法订阅 $key", it) }
            }
            lifecycle.addObserver(resume)
            refresh.trySend(Unit)
            for (event in refresh) {
                value = withContext(Dispatchers.IO) { reader.read() }
            }
        } finally {
            lifecycle.removeObserver(resume)
            runCatching { resolver.unregisterContentObserver(observer) }
            refresh.close()
        }
    }
    return appearance
}
