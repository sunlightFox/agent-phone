package dev.agentphone.desktop

import dev.agentphone.contracts.AppearanceField
import dev.agentphone.contracts.AppearanceSource
import dev.agentphone.contracts.DesktopAppearance
import dev.agentphone.contracts.WallpaperMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HostAppearanceTest {
    private val readable = HostSettings(
        cells = Result.success("5x7"),
        iconScale = Result.success("1.25"),
        darkTheme = true,
        configurationScale = 1.3f,
        systemScale = Result.success(1.3f),
        wallpaperSupported = Result.success(true),
    )

    private fun DesktopAppearance.degradedFields(): Set<AppearanceField> {
        assertTrue(degradations.all { it.reason.isNotBlank() })
        return degradations.map { it.field }.toSet().also { assertEquals(it.size, degradations.size) }
    }

    @Test
    fun validSettingsFollowHostWithSystemTheme() {
        val appearance = resolveAppearance(readable)
        assertEquals(5, appearance.columns)
        assertEquals(7, appearance.rows)
        assertEquals(60, appearance.iconSizeDp)
        assertEquals(true, appearance.isDarkTheme)
        assertEquals(1.3f, appearance.fontScale, 0f)
        assertEquals(WallpaperMode.SYSTEM_WALLPAPER, appearance.wallpaperMode)
        assertEquals(setOf(AppearanceField.THEME), appearance.degradedFields())
        assertEquals(AppearanceSource.SYSTEM, appearance.degradations.single().source)
    }

    @Test
    fun firstFrameAndResolvedGridUseFourThenFiveColumnsAtThePageBoundary() {
        val initial = DesktopAppearance(isDarkTheme = true, fontScale = 1f)
        val missing = resolveAppearance(readable.copy(cells = Result.success(null)))
        val host = resolveAppearance(readable)
        for ((appearance, columns) in listOf(initial to 4, missing to 4, host to 5)) {
            val rows = rowsForHeight(239, 80, appearance.rows)
            val layout = PageLayout(appearance.columns, rows)
            assertEquals(columns * 2, layout.capacity)
            assertEquals(1, layout.pageCount(columns * 2))
            assertEquals(2, layout.pageCount(columns * 2 + 1))
        }
        assertEquals(7, rowsForHeight(800, 80, host.rows))
    }

    @Test
    fun gridRequiresAnExplicitPairAndChecksBoundsSeparately() {
        assertEquals(HostGrid(1, 12), parseCellsSize("1x12"))
        assertEquals(HostGrid(12, 1), parseCellsSize(" 12 × 1 "))
        assertEquals(HostGrid(6, null), parseCellsSize("6X13"))
        assertEquals(HostGrid(null, 6), parseCellsSize("0x6"))
        for (raw in listOf(null, "", "5", "4,5", "4x6x8", "4.5x6", "4x5dp", "size=4x5")) {
            assertEquals(raw, HostGrid(null, null), parseCellsSize(raw))
        }
    }

    @Test
    fun invalidDimensionsFallBackIndependently() {
        val badRows = resolveAppearance(readable.copy(cells = Result.success("6x0")))
        assertEquals(6, badRows.columns)
        assertNull(badRows.rows)
        assertEquals(60, badRows.iconSizeDp)
        assertEquals(setOf(AppearanceField.THEME, AppearanceField.ROWS), badRows.degradedFields())

        val badColumns = resolveAppearance(readable.copy(cells = Result.success("13x8")))
        assertEquals(4, badColumns.columns)
        assertEquals(8, badColumns.rows)
        assertEquals(setOf(AppearanceField.THEME, AppearanceField.COLUMNS), badColumns.degradedFields())
    }

    @Test
    fun explicitDpOrDecimalMultiplierOnly() {
        assertEquals(24, parseIconSizeDp("24"))
        assertEquals(96, parseIconSizeDp("96dp"))
        assertEquals(24, parseIconSizeDp("0.25"))
        assertEquals(48, parseIconSizeDp("1"))
        assertEquals(53, parseIconSizeDp("1.1"))
        assertEquals(96, parseIconSizeDp("2.5"))
        for (raw in listOf(null, "", "0", "-1", "NaN", "Infinity", "1e0", "23", "97", "2dp", "50%")) {
            assertNull(raw, parseIconSizeDp(raw))
        }
    }

    @Test
    fun deniedGridAndMalformedIconDoNotAffectEachOther() {
        val denied = resolveAppearance(readable.copy(cells = Result.failure(SecurityException())))
        assertEquals(4, denied.columns)
        assertNull(denied.rows)
        assertEquals(60, denied.iconSizeDp)
        assertEquals(
            setOf(AppearanceField.COLUMNS, AppearanceField.ROWS, AppearanceField.THEME),
            denied.degradedFields(),
        )
        assertTrue(denied.degradations.filter { it.field != AppearanceField.THEME }.all {
            it.source == AppearanceSource.DEFAULT && "SecurityException" in it.reason
        })

        val malformed = resolveAppearance(readable.copy(iconScale = Result.success("1.2x")))
        assertEquals(48, malformed.iconSizeDp)
        assertEquals(5, malformed.columns)
        assertEquals(7, malformed.rows)
        assertEquals(setOf(AppearanceField.ICON_SIZE, AppearanceField.THEME), malformed.degradedFields())
    }

    @Test
    fun missingSettingsKeepConfigurationScaleAndSystemWallpaper() {
        val result = resolveAppearance(
            readable.copy(
                cells = Result.success(null),
                iconScale = Result.failure(SecurityException()),
                darkTheme = null,
                systemScale = Result.failure(SecurityException()),
                wallpaperSupported = Result.failure(SecurityException()),
            ),
        )
        assertEquals(4, result.columns)
        assertNull(result.rows)
        assertEquals(48, result.iconSizeDp)
        assertNull(result.isDarkTheme)
        assertEquals(1.3f, result.fontScale, 0f)
        assertEquals(WallpaperMode.SYSTEM_WALLPAPER, result.wallpaperMode)
        assertEquals(AppearanceField.entries.toSet(), result.degradedFields())
    }

    @Test
    fun mismatchedFontScaleUsesConfigurationAndUnsupportedWallpaperUsesTheme() {
        val result = resolveAppearance(
            readable.copy(
                darkTheme = false,
                systemScale = Result.success(1.1f),
                wallpaperSupported = Result.success(false),
            ),
        )
        assertFalse(requireNotNull(result.isDarkTheme))
        assertEquals(1.3f, result.fontScale, 0f)
        assertEquals(WallpaperMode.THEME_BACKGROUND, result.wallpaperMode)
        assertEquals(
            setOf(AppearanceField.THEME, AppearanceField.FONT_SCALE, AppearanceField.WALLPAPER),
            result.degradedFields(),
        )
    }

    @Test
    fun invalidConfigurationUsesValidSystemScaleThenDefault() {
        val settings = readable.copy(configurationScale = Float.NaN)
        assertEquals(1.3f, resolveAppearance(settings).fontScale, 0f)
        val result = resolveAppearance(settings.copy(systemScale = Result.success(0f)))
        assertEquals(1f, result.fontScale, 0f)
        assertEquals(AppearanceSource.DEFAULT, result.degradations.single {
            it.field == AppearanceField.FONT_SCALE
        }.source)
    }
}
