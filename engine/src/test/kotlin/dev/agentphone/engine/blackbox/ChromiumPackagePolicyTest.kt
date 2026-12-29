package dev.agentphone.engine.blackbox

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import top.niunaijun.blackbox.utils.ChromiumPackagePolicy

class ChromiumPackagePolicyTest {
    @Test
    fun derivesSplitNamesAndKeepsCompleteExistingNames() {
        assertArrayEquals(
            arrayOf("config.arm64_v8a", "feature"),
            ChromiumPackagePolicy.splitNames(
                arrayOf("/data/app/split_config.arm64_v8a.apk", "/data/app/feature.apk"),
                null,
            ),
        )
        assertArrayEquals(
            arrayOf("one"),
            ChromiumPackagePolicy.splitNames(arrayOf("/data/app/ignored.apk"), arrayOf("one")),
        )
    }

    @Test
    fun cloneKeepsHostAbiAndFileInstallScansSupportedApkAbis() {
        assertEquals(
            "arm64-v8a",
            ChromiumPackagePolicy.choosePrimaryAbi(
                true, "arm64-v8a", listOf("x86_64"), arrayOf("x86_64"), "armeabi-v7a",
            ),
        )
        assertEquals(
            "x86_64",
            ChromiumPackagePolicy.choosePrimaryAbi(
                false, "arm64-v8a", listOf("arm64-v8a", "x86_64"),
                arrayOf("x86_64", "x86"), "armeabi-v7a",
            ),
        )
    }

    @Test
    fun secondaryAbiCannotCross32And64BitWidths() {
        assertNull(ChromiumPackagePolicy.compatibleSecondaryAbi("arm64-v8a", "armeabi-v7a"))
        assertNull(ChromiumPackagePolicy.compatibleSecondaryAbi("x86_64", "x86"))
        assertEquals("x86_64", ChromiumPackagePolicy.compatibleSecondaryAbi("arm64-v8a", "x86_64"))
    }
}
