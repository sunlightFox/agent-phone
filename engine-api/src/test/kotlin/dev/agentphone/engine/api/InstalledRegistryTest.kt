package dev.agentphone.engine.api

import dev.agentphone.contracts.AppId
import java.util.concurrent.Executors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class InstalledRegistryTest {
    private val registry = InstalledRegistry()
    private val appId = AppId("probe")
    private val signer = "0".repeat(64)

    @Test
    fun rejectsDowngradeSignatureChangeAndPackageReplacementWithoutMutatingEntry() {
        val first = pkg(generation = 1, version = 3)
        registry.register(first)

        reject(InstallErrorCode.VERSION_DOWNGRADE, pkg(generation = 2, version = 2))
        reject(InstallErrorCode.SIGNING_MISMATCH, pkg(generation = 2, version = 3, signer = "1".repeat(64)))
        reject(InstallErrorCode.INVALID_PACKAGE, pkg(generation = 2, version = 3, name = "different.package"))
        reject(InstallErrorCode.INVALID_PACKAGE, pkg(generation = 2, version = 3, dataSpace = "replacement-data"))
        assertSame(first, registry.lookup(appId)?.installed)
        assertEquals(2L, registry.nextGeneration(appId))
    }

    @Test
    fun sameVersionSameSignerCanReinstallAndUpgradePublishesWholeGeneration() {
        val first = pkg(generation = 1, version = 3)
        registry.register(first)
        val snapshot = registry.snapshot()
        assertThrows(UnsupportedOperationException::class.java) { (snapshot as MutableMap<AppId, RegistryEntry>).clear() }

        val reinstall = pkg(generation = 2, version = 3)
        assertEquals(InstallResult.Installed(reinstall), registry.register(reinstall))
        val upgraded = pkg(generation = 3, version = 4)
        assertEquals(InstallResult.Installed(upgraded), registry.register(upgraded))
        assertSame(first, snapshot[appId]?.installed)
        assertSame(upgraded, registry.lookup(appId)?.installed)
        reject(InstallErrorCode.STALE_GENERATION, pkg(generation = 3, version = 5))
    }

    @Test
    fun hostInvalidationKeepsDataAndRequiresSameSignerToRestore() {
        val first = pkg(generation = 1, version = 1)
        registry.register(first)
        assertTrue(registry.markHostUnavailable(appId, 1))
        assertEquals(RegistryState.UNAVAILABLE, registry.lookup(appId)?.state)
        assertSame(first, registry.lookup(appId)?.installed)

        reject(InstallErrorCode.SIGNING_MISMATCH, pkg(generation = 2, version = 2, signer = "2".repeat(64)))
        assertEquals(RegistryState.UNAVAILABLE, registry.lookup(appId)?.state)
        val restored = pkg(generation = 2, version = 2)
        assertEquals(InstallResult.Installed(restored), registry.register(restored))
        assertEquals(first.dataSpaceId, restored.dataSpaceId)
        assertFalse(registry.markHostUnavailable(appId, 1))
        assertEquals(RegistryState.AVAILABLE, registry.lookup(appId)?.state)
    }

    @Test
    fun revokeBlocksUpdatesUntilRemovalAndGenerationStaysMonotonic() {
        val first = pkg(generation = 1, version = 3)
        registry.register(first)
        registry.beginRevoke(appId)
        reject(InstallErrorCode.REVOKE_IN_PROGRESS, pkg(generation = 2, version = 3))
        assertFalse(registry.markHostUnavailable(appId, 1))

        assertSame(first, registry.revoke(appId))
        assertNull(registry.lookup(appId))
        assertEquals(2L, registry.nextGeneration(appId))
        reject(InstallErrorCode.STALE_GENERATION, first)
        val replacement = pkg(generation = 2, version = 1, dataSpace = "fresh-data")
        assertEquals(InstallResult.Installed(replacement), registry.register(replacement))
    }

    @Test
    fun concurrentWritersCannotCommitTheSameGeneration() {
        val executor = Executors.newFixedThreadPool(2)
        try {
            val results = executor.invokeAll(List(2) {
                java.util.concurrent.Callable { registry.register(pkg(generation = 1, version = 1)) }
            }).map { it.get() }
            assertEquals(1, results.count { it is InstallResult.Installed })
            assertEquals(
                InstallErrorCode.STALE_GENERATION,
                results.filterIsInstance<InstallResult.Rejected>().single().code,
            )
        } finally {
            executor.shutdownNow()
        }
    }

    private fun reject(code: InstallErrorCode, candidate: InstalledPackage) {
        assertEquals(code, (registry.register(candidate) as InstallResult.Rejected).code)
    }

    private fun pkg(
        generation: Long,
        version: Long,
        signer: String = this.signer,
        name: String = "dev.agentphone.probe",
        dataSpace: String = "probe-data",
    ) = InstalledPackage(
        appId, PackageIdentity(name, version, null, setOf(signer)),
        ApkArtifact(ApkRole.BASE, null, "/host/$generation/base.apk", 100), emptyList(),
        PackageSource.HOST_REFERENCE, generation, 1, dataSpace,
    )
}
