package dev.agentphone.engine.blackbox

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import top.niunaijun.blackbox.utils.SharedLibraryLogic

class SharedLibraryLogicTest {
    @Test
    fun mergePreservesHostOrderAndAddsResolvedLibraries() {
        val merged = SharedLibraryLogic.merge(
            arrayOf<String?>("/trichrome.apk", "/trichrome.apk", "", null),
            listOf("/system/framework/org.apache.http.legacy.jar", "/trichrome.apk"),
        )
        assertEquals(
            listOf("/trichrome.apk", "/system/framework/org.apache.http.legacy.jar"),
            merged.toList(),
        )
    }

    @Test
    fun usesLibraryResolutionKeepsOnlyExistingPathsAndOrder() {
        val existing = setOf("/system/framework/foo.jar", "/system/framework/org.apache.http.legacy.jar")
        val result = SharedLibraryLogic.resolveUsesLibraries(
            35,
            listOf("foo", "org.apache.http.legacy", "missing"),
            mapOf("foo" to "/system/framework/foo.jar", "missing" to "/nope.jar"),
        ) { it in existing }
        assertEquals(
            listOf("/system/framework/foo.jar", "/system/framework/org.apache.http.legacy.jar"),
            result,
        )
    }

    @Test
    fun nativePathsIncludeApplicationAndSharedApkCandidates() {
        val result = SharedLibraryLogic.nativeLibraryPaths(
            "/data/app/chrome/lib/arm64",
            arrayOf("/data/app/trichrome/base.apk", "/data/app/other.jar"),
            "arm64-v8a",
        ) { true }
        assertEquals("/data/app/chrome/lib/arm64", result.first())
        assertTrue(result.contains("/data/app/trichrome/lib/arm64-v8a"))
        assertTrue(result.contains("/data/app/trichrome/base.apk"))
    }
}
