package dev.agentphone.engine.api

import dev.agentphone.contracts.AppId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class PackageModelsTest {
    private val digest = "a".repeat(64)
    private val base = ApkArtifact(ApkRole.BASE, null, "/host/base.apk", 1)
    private val split = ApkArtifact(ApkRole.SPLIT, "config.en", "/host/config.en.apk", 1)
    private val identity = PackageIdentity("dev.agentphone.probe", 1, null, setOf(digest))

    @Test
    fun artifactsRequireValidRolesNamesPathsAndSizes() {
        assertThrows(IllegalArgumentException::class.java) { base.copy(path = " ") }
        assertThrows(IllegalArgumentException::class.java) { base.copy(sizeBytes = -1) }
        assertThrows(IllegalArgumentException::class.java) { base.copy(splitName = "base") }
        assertThrows(IllegalArgumentException::class.java) { split.copy(splitName = null) }
        assertThrows(IllegalArgumentException::class.java) { split.copy(splitName = " ") }
        assertThrows(IllegalArgumentException::class.java) { split.copy(sha256 = "ABC") }
        assertNull(base.sha256)
        assertNull(base.abi)
    }

    @Test
    fun installedPackageRequiresExactlyOneBaseAndUniqueSplits() {
        assertThrows(IllegalArgumentException::class.java) { installed(split, emptyList()) }
        assertThrows(IllegalArgumentException::class.java) { installed(base, listOf(base)) }
        assertThrows(IllegalArgumentException::class.java) { installed(base, listOf(split, split.copy(path = "/host/other.apk"))) }
        assertEquals(listOf(base, split), installed(base, listOf(split)).artifacts)
    }

    @Test
    fun modelCopiesCollectionsAndRejectsInvalidIdentity() {
        assertThrows(IllegalArgumentException::class.java) { PackageIdentity("", 1, null, setOf(digest)) }
        assertThrows(IllegalArgumentException::class.java) { PackageIdentity("probe", -1, null, setOf(digest)) }
        assertThrows(IllegalArgumentException::class.java) { PackageIdentity("probe", 1, null, emptySet()) }
        val signers = mutableSetOf(digest)
        val immutableIdentity = PackageIdentity("probe", 1, null, signers)
        signers.clear()
        assertEquals(setOf(digest), immutableIdentity.signingCertSha256)
        assertThrows(UnsupportedOperationException::class.java) { (immutableIdentity.signingCertSha256 as MutableSet<String>).clear() }

        val splits = mutableListOf(split)
        val pkg = installed(base, splits)
        splits.clear()
        assertEquals(listOf(split), pkg.splits)
        assertThrows(UnsupportedOperationException::class.java) { (pkg.splits as MutableList<ApkArtifact>).clear() }
    }

    private fun installed(base: ApkArtifact, splits: List<ApkArtifact>) =
        InstalledPackage(AppId("probe"), identity, base, splits, PackageSource.HOST_REFERENCE, 1, 1, "data")
}
