package dev.agentphone.contracts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class DesktopAppearanceTest {
    @Test
    fun defaultsToFourColumnsAndAdaptiveRows() {
        val appearance = DesktopAppearance()
        assertEquals(4, appearance.columns)
        assertNull(appearance.rows)
        assertEquals(48, appearance.iconSizeDp)
        assertNull(appearance.isDarkTheme)
        assertEquals(1f, appearance.fontScale, 0f)
        assertEquals(WallpaperMode.SYSTEM_WALLPAPER, appearance.wallpaperMode)
        assertTrue(appearance.degradations.isEmpty())
    }

    @Test
    fun missingIconSizeKeepsReadableHostSettings() {
        val missing = AppearanceDegradation(AppearanceField.ICON_SIZE, AppearanceSource.DEFAULT, "unreadable")
        for (columns in listOf(1, 5, 6, 12)) {
            val appearance = DesktopAppearance(
                columns = columns,
                rows = 1,
                fontScale = 1.5f,
                degradations = listOf(missing),
            )
            assertEquals(columns, appearance.columns)
            assertEquals(1, appearance.rows)
            assertEquals(1.5f, appearance.fontScale, 0f)
            assertEquals(48, appearance.iconSizeDp)
            assertEquals(listOf(missing), appearance.degradations)
        }
    }

    @Test
    fun rejectsInvalidDimensionsAndFontScale() {
        assertThrows(IllegalArgumentException::class.java) { DesktopAppearance(columns = 0) }
        assertThrows(IllegalArgumentException::class.java) { DesktopAppearance(columns = 13) }
        assertThrows(IllegalArgumentException::class.java) { DesktopAppearance(rows = 0) }
        assertThrows(IllegalArgumentException::class.java) { DesktopAppearance(iconSizeDp = 0) }
        for (scale in listOf(-1f, 0f, Float.NaN, Float.POSITIVE_INFINITY)) {
            assertThrows(IllegalArgumentException::class.java) { DesktopAppearance(fontScale = scale) }
        }
    }

    @Test
    fun iconSourcePreservesPackageAndArchivePath() {
        val archive = IconSource.forRecord(BootstrapSource.PREINSTALLED_PACKAGE, "com.android.chrome", "/files/chrome.apk", IconSource.Placeholder)
        assertEquals(IconSource.PackageIcon("com.android.chrome", "/files/chrome.apk"), archive)
        assertEquals(IconSource.PackageIcon("com.android.chrome", "/host/base.apk"), IconSource.forRecord(BootstrapSource.HOST_REFERENCE, "com.android.chrome", "/host/base.apk", IconSource.Placeholder))
        assertEquals(IconSource.PackageIcon("com.android.chrome"), IconSource.forRecord(BootstrapSource.PREINSTALLED_PACKAGE, "com.android.chrome", "assets://chrome.apk", IconSource.Placeholder))
        assertEquals(IconSource.BuiltIn("dsh"), IconSource.forRecord(BootstrapSource.LOCAL_RUNTIME, null, null, IconSource.BuiltIn("dsh")))
    }
}
