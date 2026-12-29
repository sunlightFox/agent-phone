package dev.agentphone.engine

import java.io.File
import java.nio.file.Paths
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ZeroCopyVerifierTest {
    @get:Rule val temp = TemporaryFolder()
    private val originals = listOf(Paths.get("/host/base.apk"), Paths.get("/host/split.apk"))
    private val privateDir = Paths.get("/container")

    @Test
    fun verifiesUnmodifiedOriginalPathsAndNoNewFiles() {
        val existing = setOf(Paths.get("/container/existing.apk"))
        assertTrue(
            ZeroCopyVerifier.verifyPaths(
                originals, originals, privateDir, ZeroCopyVerifier.Evidence(existing, existing),
            ).valid
        )
    }

    @Test
    fun rejectsReplacementPathPrivatePathDuplicateAndCopyEvidence() {
        val privateApk = privateDir.resolve("base.apk")
        assertFalse(ZeroCopyVerifier.verifyPaths(originals, listOf(privateApk, originals[1]), privateDir).valid)
        assertFalse(ZeroCopyVerifier.verifyPaths(listOf(privateApk), listOf(privateApk), privateDir).valid)
        assertFalse(ZeroCopyVerifier.verifyPaths(originals, originals.reversed(), privateDir).valid)
        val duplicate = listOf(originals[0], originals[0])
        assertFalse(ZeroCopyVerifier.verifyPaths(duplicate, duplicate, privateDir).valid)
        assertFalse(
            ZeroCopyVerifier.verifyPaths(
                originals, originals, privateDir, ZeroCopyVerifier.Evidence(emptySet(), setOf(privateApk)),
            ).valid
        )
    }

    @Test
    fun opensOriginalAndRejectsMissingFile() {
        val dir = temp.newFolder("container")
        val base = temp.newFile("base.apk").apply { writeText("host file") }
        assertTrue(ZeroCopyVerifier.verifyFiles(listOf(base), listOf(base), dir).valid)
        val missing = File(base.parentFile, "missing.apk")
        assertFalse(ZeroCopyVerifier.verifyFiles(listOf(missing), listOf(missing), dir).valid)
    }
}
