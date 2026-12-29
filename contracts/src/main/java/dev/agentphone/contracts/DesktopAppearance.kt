package dev.agentphone.contracts

/** desktop 分别读取和降级的宿主外观字段。 */
enum class AppearanceField {
    COLUMNS, ROWS, ICON_SIZE, DARK_THEME, FONT_SCALE, WALLPAPER, THEME,
}

/** desktop 对单个字段采用的来源，无法取得任何值时记为 UNAVAILABLE。 */
enum class AppearanceSource {
    HOST, SYSTEM, DEFAULT, UNAVAILABLE,
}

/** desktop 向 app 报告单项外观降级，保留实际来源和原因。 */
data class AppearanceDegradation(
    val field: AppearanceField,
    val source: AppearanceSource,
    val reason: String,
)

/** app 和 desktop 优先让系统合成壁纸，无法显示时采用主题底色。 */
enum class WallpaperMode {
    SYSTEM_WALLPAPER, THEME_BACKGROUND,
}

/**
 * desktop 读取、app 组装的外观快照。每个可读字段独立跟随宿主，并在 [degradations]
 * 中逐项记录降级。仅列数不可读或无效时回退到 4 列，图标尺寸缺失时回退到 48 dp。
 * [rows] 为 null 时由 desktop 按可用高度计算行数。[isDarkTheme] 为 null 时跟随系统。
 */
data class DesktopAppearance(
    val columns: Int = 4,
    val rows: Int? = null,
    val iconSizeDp: Int = 48,
    val isDarkTheme: Boolean? = null,
    val fontScale: Float = 1f,
    val wallpaperMode: WallpaperMode = WallpaperMode.SYSTEM_WALLPAPER,
    val degradations: List<AppearanceDegradation> = emptyList(),
) {
    init {
        require(columns in 1..12) { "columns must be in 1..12" }
        require(rows == null || rows >= 1) { "rows must be positive when specified" }
        require(iconSizeDp > 0) { "iconSizeDp must be positive" }
        require(fontScale.isFinite() && fontScale > 0f) { "fontScale must be finite and positive" }
    }
}
