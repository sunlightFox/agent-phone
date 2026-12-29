package dev.agentphone.desktop

import org.junit.Assert.assertEquals
import org.junit.Test

class IconSourceResolutionTest {
    @Test fun packageIconPrefersHostThenArchiveAndFallsBackOnlyIfBothMissing() {
        assertEquals(PackageIconChoice.HOST, choosePackageIconSource(true, true))
        assertEquals(PackageIconChoice.HOST, choosePackageIconSource(true, false))
        assertEquals(PackageIconChoice.APK_ARCHIVE, choosePackageIconSource(false, true))
        assertEquals(PackageIconChoice.PLACEHOLDER, choosePackageIconSource(false, false))
    }

    @Test fun onlyDshBuiltinMapsToCustomCanvasIcon() {
        assertEquals(BuiltInIconKind.DSH, builtInIconKind("dsh"))
        assertEquals(BuiltInIconKind.UNKNOWN, builtInIconKind("other"))
    }
}
