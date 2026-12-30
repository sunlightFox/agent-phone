package dev.agentphone.catalog

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Generic split/ABI/linker gate. Fixtures use a trichrome-style shape
 * (base + config splits + shared-library APK) because that is the hardest
 * acceptance sample, but no fixture or assertion keys on a package name.
 */
class SplitAbiLaunchValidatorTest {
    private val existing = mutableSetOf(
        "/data/app/pkg/base.apk",
        "/data/app/pkg/split_config.arm64_v8a.apk",
        "/data/app/pkg/split_config.armeabi_v7a.apk",
        "/data/app/pkg/split_config.x86_64.apk",
        "/data/app/pkg/split_config.en.apk",
        "/data/app/lib/base.apk",
    )
    private val dirs = mutableSetOf("/data/app/pkg/lib/arm64")

    private fun facts(
        splitPaths: List<String> = listOf(
            "/data/app/pkg/split_config.arm64_v8a.apk", "/data/app/pkg/split_config.en.apk"),
        splitNames: List<String> = listOf("config.arm64_v8a", "config.en"),
        nativeAbis: Set<String> = setOf("arm64-v8a"),
        primaryCpuAbi: String? = "arm64-v8a",
        nativeLibraryDir: String? = "/data/app/pkg/lib/arm64",
        sharedLibraryPaths: List<String> = listOf("/data/app/lib/base.apk"),
        linkerNamespace: LinkerNamespaceFacts? = LinkerNamespaceFacts(
            name = "guest", searchPaths = listOf("/data/app/pkg/lib/arm64"),
            permittedPaths = listOf("/data/app/pkg"), bitness = "64"),
        recordedGeneration: Long? = 2,
        currentGeneration: Long? = 2,
        recordedSplitApkPaths: List<String>? = splitPaths,
        recordedVersionCode: Long? = 100,
        currentVersionCode: Long? = 100,
        requiredSplitNames: Set<String> = emptySet(),
        deviceAbis: List<String> = listOf("arm64-v8a", "armeabi-v7a"),
    ) = SplitAbiLaunchFacts(
        baseApkPath = "/data/app/pkg/base.apk",
        splitApkPaths = splitPaths, splitNames = splitNames,
        requiredSplitNames = requiredSplitNames,
        nativeAbis = nativeAbis, deviceAbis = deviceAbis,
        primaryCpuAbi = primaryCpuAbi, nativeLibraryDir = nativeLibraryDir,
        sharedLibraryPaths = sharedLibraryPaths, linkerNamespace = linkerNamespace,
        recordedGeneration = recordedGeneration, currentGeneration = currentGeneration,
        recordedSplitApkPaths = recordedSplitApkPaths,
        recordedVersionCode = recordedVersionCode, currentVersionCode = currentVersionCode,
        pathExists = { it in existing }, dirExists = { it in dirs },
    )

    private fun code(facts: SplitAbiLaunchFacts): String =
        (SplitAbiLaunchValidator.validate(facts) as SplitAbiVerdict.Rejected).failure.code

    @Test fun trichromeShapedSetPassesWithChosenAbi() {
        val verdict = SplitAbiLaunchValidator.validate(facts())
        assertTrue(verdict is SplitAbiVerdict.Valid)
        assertEquals("arm64-v8a", (verdict as SplitAbiVerdict.Valid).chosenAbi)
    }

    @Test fun noNativeCodeNeedsNoAbi() {
        val verdict = SplitAbiLaunchValidator.validate(facts(
            splitPaths = emptyList(), splitNames = emptyList(), nativeAbis = emptySet(),
            primaryCpuAbi = null, nativeLibraryDir = null, sharedLibraryPaths = emptyList(),
            linkerNamespace = null, recordedSplitApkPaths = emptyList()))
        assertTrue(verdict is SplitAbiVerdict.Valid)
        assertNull((verdict as SplitAbiVerdict.Valid).chosenAbi)
    }

    @Test fun staleGenerationAndSameVersionSplitChangeAreRejected() {
        assertEquals("SPLIT_GENERATION_STALE", code(facts(currentGeneration = 1)))
        assertEquals("SPLIT_GENERATION_STALE", code(facts(
            recordedSplitApkPaths = listOf("/data/app/pkg/split_config.arm64_v8a.apk"))))
        // A split change explained by a version + generation bump passes.
        assertTrue(SplitAbiLaunchValidator.validate(facts(
            recordedSplitApkPaths = listOf("/data/app/pkg/split_config.arm64_v8a.apk"),
            currentGeneration = 3, currentVersionCode = 101)) is SplitAbiVerdict.Valid)
    }

    @Test fun splitShapeFailuresAreExplicit() {
        assertEquals("SPLIT_NAME_PATH_MISMATCH", code(facts(splitNames = listOf("config.arm64_v8a"))))
        assertEquals("DUPLICATE_SPLIT", code(facts(splitNames = listOf("config.en", "config.en"))))
        assertEquals("MISSING_REQUIRED_SPLIT", code(facts(requiredSplitNames = setOf("config.xxhdpi"))))
        existing -= "/data/app/pkg/split_config.en.apk"
        assertEquals("SPLIT_APK_MISSING", code(facts()))
    }

    @Test fun abiFailuresAreExplicit() {
        assertEquals("ONLY_32BIT", code(facts(
            nativeAbis = setOf("armeabi-v7a"), primaryCpuAbi = "armeabi-v7a",
            splitPaths = listOf("/data/app/pkg/split_config.armeabi_v7a.apk", "/data/app/pkg/split_config.en.apk"),
            splitNames = listOf("config.armeabi_v7a", "config.en"))))
        assertEquals("ABI_MISMATCH", code(facts(
            nativeAbis = setOf("x86_64"), primaryCpuAbi = "x86_64",
            splitPaths = listOf("/data/app/pkg/split_config.x86_64.apk", "/data/app/pkg/split_config.en.apk"),
            splitNames = listOf("config.x86_64", "config.en"))))
        assertEquals("PRIMARY_ABI_MISMATCH", code(facts(primaryCpuAbi = "x86_64")))
    }

    @Test fun nativeLibraryDirFailuresAreExplicit() {
        assertEquals("NATIVE_LIBRARY_DIR_MISSING", code(facts(nativeLibraryDir = "/data/app/pkg/lib/arm64/gone")))
        dirs += "/data/app/pkg/lib/arm"
        assertEquals("NATIVE_LIBRARY_DIR_ABI_MISMATCH", code(facts(
            nativeLibraryDir = "/data/app/pkg/lib/arm",
            linkerNamespace = LinkerNamespaceFacts(searchPaths = listOf("/data/app/pkg/lib/arm")))))
        // No claimed lib dir (libs loaded from APK) is not a failure.
        assertTrue(SplitAbiLaunchValidator.validate(facts(nativeLibraryDir = null)) is SplitAbiVerdict.Valid)
    }

    @Test fun linkerNamespaceFailuresAreExplicit() {
        assertEquals("LINKER_NAMESPACE_BITNESS_MISMATCH", code(facts(
            linkerNamespace = LinkerNamespaceFacts(bitness = "32"))))
        assertEquals("LINKER_NAMESPACE_PATH_NOT_PERMITTED", code(facts(
            linkerNamespace = LinkerNamespaceFacts(
                name = "guest", searchPaths = listOf("/system/lib64"),
                permittedPaths = listOf("/system/lib64"), bitness = "64"))))
        assertEquals("SHARED_LIBRARY_MISSING", code(facts(
            sharedLibraryPaths = listOf("/data/app/lib/missing.apk"))))
    }
}
