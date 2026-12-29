package dev.agentphone.desktop

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class IconSourceResolutionTest {
    @Test fun packageIconPrefersHostThenArchiveAndFallsBackOnlyIfBothMissing() {
        assertEquals(PackageIconChoice.HOST, choosePackageIconSource(true, true))
        assertEquals(PackageIconChoice.HOST, choosePackageIconSource(true, false))
        assertEquals(PackageIconChoice.APK_ARCHIVE, choosePackageIconSource(false, true))
        assertEquals(PackageIconChoice.PLACEHOLDER, choosePackageIconSource(false, false))
    }

    @Test fun loadingReservesSpaceBeforeEitherSourceHasFailed() {
        assertEquals(PackageIconChoice.LOADING, PackageIconState().choice)
        assertNotEquals(choosePackageIconSource(false, false), PackageIconState().choice)
    }

    @Test fun cacheSeparatesHostUpdatesArchiveReplacementAndPixelSizes() {
        val host = IconCacheKey.Host("example", "/host/base.apk", 48, 10L, 1L)
        assertEquals(host, host.copy())
        assertNotEquals(host, host.copy(updatedAt = 2L))
        assertNotEquals(host, host.copy(versionCode = 11L))
        assertNotEquals(host, host.copy(pixels = 60))
        val archive = IconCacheKey.Archive("example", "/private/base.apk", 48, 1L, 123L, 5L)
        assertNotEquals(archive, archive.copy(modified = 2L))
        assertNotEquals(archive, archive.copy(length = 124L))
        assertNotEquals(archive, archive.copy(inode = 6L))
        assertNotEquals(archive, archive.copy(pixels = 60))
    }

    @Test fun iconFitsSquareBoundsWithoutStretchingOrClipping() {
        assertEquals(60 to 60, fittedIconSize(108, 108, 60))
        assertEquals(60 to 60, fittedIconSize(-1, -1, 60))
        assertEquals(60 to 30, fittedIconSize(128, 64, 60))
        assertEquals(30 to 60, fittedIconSize(24, 48, 60))
    }

    @Test fun onlyDshBuiltinMapsToCustomCanvasIcon() {
        assertEquals(BuiltInIconKind.DSH, builtInIconKind("dsh"))
        assertEquals(BuiltInIconKind.UNKNOWN, builtInIconKind("other"))
    }
}
