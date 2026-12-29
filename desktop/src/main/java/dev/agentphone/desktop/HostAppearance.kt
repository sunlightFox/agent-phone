package dev.agentphone.desktop

import dev.agentphone.contracts.AppearanceDegradation
import dev.agentphone.contracts.AppearanceField
import dev.agentphone.contracts.AppearanceSource
import dev.agentphone.contracts.DesktopAppearance
import dev.agentphone.contracts.WallpaperMode
import kotlin.math.roundToInt

internal const val CELLS_SIZE = "miui_home_screen_cells_size"
internal const val ICON_SCALE = "miui_home_icon_scale"

private val cellsPattern = Regex("""([0-9]+)\s*[xX×]\s*([0-9]+)""")
private val sizePattern = Regex("""([0-9]+)(dp)?""")
private val scalePattern = Regex("""[0-9]+(?:\.[0-9]+)?""")

internal data class HostGrid(val columns: Int?, val rows: Int?)

internal fun parseCellsSize(raw: String?): HostGrid {
    val match = cellsPattern.matchEntire(raw?.trim().orEmpty())
    fun dimension(index: Int) = match?.groupValues?.get(index)?.toIntOrNull()?.takeIf { it in 1..12 }
    return HostGrid(dimension(1), dimension(2))
}

internal fun parseIconSizeDp(raw: String?): Int? {
    val value = raw?.trim() ?: return null
    val size = sizePattern.matchEntire(value)?.groupValues?.get(1)?.toIntOrNull()
    if (size != null && size in 24..96) return size
    if (!scalePattern.matches(value)) return null
    // 只接受有限的普通十进制倍率，避免将未知枚举或越界 dp 值当成倍率。
    val scale = value.toDoubleOrNull()?.takeIf { it in 0.1..4.0 } ?: return null
    return (48 * scale).roundToInt().coerceIn(24, 96)
}

internal data class HostSettings(
    val cells: Result<String?>,
    val iconScale: Result<String?>,
    val darkTheme: Boolean?,
    val configurationScale: Float,
    val systemScale: Result<Float>,
    val wallpaperSupported: Result<Boolean>,
)

internal fun resolveAppearance(settings: HostSettings): DesktopAppearance {
    val degradations = mutableListOf<AppearanceDegradation>()
    fun record(field: AppearanceField, source: AppearanceSource, reason: String) {
        degradations += AppearanceDegradation(field, source, reason)
    }

    fun Result<*>.reason(key: String): String {
        val failure = exceptionOrNull()
        return when {
            failure != null -> "$key 读取失败 (${failure.javaClass.simpleName})"
            getOrNull() == null -> "$key 不可用"
            else -> "$key 值无效"
        }
    }

    val grid = parseCellsSize(settings.cells.getOrNull())
    if (grid.columns == null) {
        record(AppearanceField.COLUMNS, AppearanceSource.DEFAULT, settings.cells.reason(CELLS_SIZE))
    }
    if (grid.rows == null) {
        record(AppearanceField.ROWS, AppearanceSource.DEFAULT, settings.cells.reason(CELLS_SIZE))
    }
    val iconSize = parseIconSizeDp(settings.iconScale.getOrNull())
    if (iconSize == null) {
        record(AppearanceField.ICON_SIZE, AppearanceSource.DEFAULT, settings.iconScale.reason(ICON_SCALE))
    }
    if (settings.darkTheme == null) {
        record(AppearanceField.DARK_THEME, AppearanceSource.SYSTEM, "uiMode 未指定深浅色")
    }

    val configScale = settings.configurationScale.takeIf { it.isFinite() && it > 0f }
    val systemScale = settings.systemScale.getOrNull()?.takeIf { it.isFinite() && it > 0f }
    when {
        configScale == null -> record(
            AppearanceField.FONT_SCALE,
            if (systemScale == null) AppearanceSource.DEFAULT else AppearanceSource.SYSTEM,
            "configuration.fontScale 无效",
        )
        systemScale == null -> record(
            AppearanceField.FONT_SCALE,
            AppearanceSource.SYSTEM,
            settings.systemScale.reason("FONT_SCALE"),
        )
        configScale != systemScale -> record(
            AppearanceField.FONT_SCALE,
            AppearanceSource.SYSTEM,
            "FONT_SCALE 与当前配置不一致，采用 configuration.fontScale",
        )
    }

    val wallpaper = when (settings.wallpaperSupported.getOrNull()) {
        true -> WallpaperMode.SYSTEM_WALLPAPER
        false -> {
            record(AppearanceField.WALLPAPER, AppearanceSource.SYSTEM, "不支持系统壁纸，使用主题底色")
            WallpaperMode.THEME_BACKGROUND
        }
        null -> {
            record(AppearanceField.WALLPAPER, AppearanceSource.SYSTEM, "无法确认壁纸支持，交由系统合成")
            WallpaperMode.SYSTEM_WALLPAPER
        }
    }
    record(AppearanceField.THEME, AppearanceSource.SYSTEM, "无公开桌面主题接口，使用系统字体与可用配色")
    return DesktopAppearance(
        columns = grid.columns ?: 4,
        rows = grid.rows,
        iconSizeDp = iconSize ?: 48,
        isDarkTheme = settings.darkTheme,
        fontScale = configScale ?: systemScale ?: 1f,
        wallpaperMode = wallpaper,
        degradations = degradations,
    )
}
