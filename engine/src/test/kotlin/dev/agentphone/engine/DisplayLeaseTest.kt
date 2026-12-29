package dev.agentphone.engine

import dev.agentphone.contracts.AppId
import dev.agentphone.engine.api.*
import org.junit.Assert.*
import org.junit.Test

class DisplayLeaseTest {
    private val id = AppId("probe")
    private val lease = DisplayLease(id, 1, 7, 2)
    private val registry = InstalledRegistry().apply {
        register(InstalledPackage(id, PackageIdentity("dev.probe", 1, null, setOf("a".repeat(64))),
            ApkArtifact(ApkRole.BASE, null, "probe.apk", 10), emptyList(), PackageSource.IMPORTED_FILES, 1, 0, "probe"))
    }
    private val calls = mutableListOf<DisplayLease?>()
    private val kernel = object : UpstreamKernel by UnavailableKernel {
        override fun capabilities() = EngineCapabilities(false, false, true, false, "fake")
        override fun open(installed: InstalledPackage, mode: OpenMode, displayLease: DisplayLease?): OpenResult {
            calls += displayLease
            return OpenResult.Accepted(installed.appId, installed.generation)
        }
    }

    private fun open(value: DisplayLease?, mode: OpenMode = OpenMode.AGENT_OFFSCREEN) =
        openRegistered(id, mode, value, registry, kernel) { error("Unexpected host check") }

    @Test fun invalidLeasesNeverReachKernel() {
        for (result in listOf(open(null), open(lease.copy(appId = AppId("other"))),
            open(lease.copy(generation = 2)), open(lease, OpenMode.MANUAL_FOREGROUND))) {
            assertEquals(InstallErrorCode.UNSUPPORTED_MODE, (result as OpenResult.Failed).code)
        }
        assertTrue(calls.isEmpty())
    }

    @Test fun validLeasePassesThroughAndFillsDisplay() {
        assertEquals(7, (open(lease) as OpenResult.Accepted).displayId)
        assertSame(lease, calls.single())
        assertNull((open(null, OpenMode.MANUAL_FOREGROUND) as OpenResult.Accepted).displayId)
    }

    @Test fun nonPositiveComponentsAreRejected() {
        for (bad in listOf(0, -1)) {
            assertThrows(IllegalArgumentException::class.java) { lease.copy(displayId = bad) }
            assertThrows(IllegalArgumentException::class.java) { lease.copy(generation = bad.toLong()) }
            assertThrows(IllegalArgumentException::class.java) { lease.copy(leaseEpoch = bad.toLong()) }
        }
    }
}
