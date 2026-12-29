package dev.agentphone.engine.blackbox

import dev.agentphone.contracts.AppId
import dev.agentphone.engine.api.ApkArtifact
import dev.agentphone.engine.api.DisplayLease
import dev.agentphone.engine.api.ApkRole
import dev.agentphone.engine.api.EngineCapabilities
import dev.agentphone.engine.api.EngineResult
import dev.agentphone.engine.api.InstallErrorCode
import dev.agentphone.engine.api.InstalledPackage
import dev.agentphone.engine.api.OpenMode
import dev.agentphone.engine.api.OpenResult
import dev.agentphone.engine.api.PackageIdentity
import dev.agentphone.engine.api.PackageSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NewBlackboxKernelTest {
    @Test
    fun unavailableBridgeFailsClosedAndDoesNotClaimCapabilities() {
        val bridge = FakeBridge(available = false)
        val kernel = NewBlackboxKernel(bridge)
        val installed = installed()
        assertEquals(InstallErrorCode.ENGINE_UNAVAILABLE, (kernel.register(installed) as EngineResult.Failed).code)
        assertEquals(InstallErrorCode.ENGINE_UNAVAILABLE, (kernel.open(installed, OpenMode.MANUAL_FOREGROUND) as OpenResult.Failed).code)
        assertFalse(kernel.capabilities().supportsHostReference)
        assertFalse(kernel.capabilities().supportsSplit)
        assertFalse(kernel.capabilities().supportsOffscreen)
        assertFalse(kernel.capabilities().supportsMultiProcess)
        assertEquals("NewBlackbox", kernel.capabilities().upstreamName)
        assertEquals("89b5983", kernel.capabilities().upstreamRevision)
        assertFalse(kernel.capabilities().verifiedOnDevice)
        assertTrue(bridge.launched.isEmpty())
    }

    @Test
    fun bridgeCapabilitiesAreReportedOnlyWhenAvailable() {
        val bridge = FakeBridge(available = true)
        val kernel = NewBlackboxKernel(bridge)
        val caps = kernel.capabilities()
        assertTrue(caps.supportsHostReference)
        assertTrue(caps.supportsSplit)
        assertTrue(caps.supportsOffscreen)
        assertTrue(caps.supportsMultiProcess)
        assertEquals("NewBlackbox", caps.upstreamName)
        assertEquals("89b5983", caps.upstreamRevision)
        assertFalse(caps.verifiedOnDevice)
    }

    @Test
    fun openBeforeRegisterIsRejected() {
        val bridge = FakeBridge(available = true)
        val kernel = NewBlackboxKernel(bridge)
        val result = kernel.open(installed(), OpenMode.MANUAL_FOREGROUND) as OpenResult.Failed
        assertEquals(InstallErrorCode.NOT_REGISTERED, result.code)
        assertTrue(bridge.launched.isEmpty())
    }

    @Test
    fun offscreenRequiresLeaseAndManualNeverGetsDisplay() {
        val bridge = FakeBridge(available = true)
        val packageInfo = installed()
        val kernel = NewBlackboxKernel(bridge)
        assertEquals(EngineResult.Completed, kernel.register(packageInfo))
        val missing = kernel.open(packageInfo, OpenMode.AGENT_OFFSCREEN) as OpenResult.Failed
        assertEquals(InstallErrorCode.UNSUPPORTED_MODE, missing.code)
        assertTrue(bridge.launched.isEmpty())

        val withLease = NewBlackboxKernel(bridge)
        assertEquals(EngineResult.Completed, withLease.register(packageInfo))
        assertTrue(withLease.open(packageInfo, OpenMode.MANUAL_FOREGROUND) is OpenResult.Accepted)
        assertEquals(null, bridge.launched.last().displayId)
        assertTrue(withLease.open(packageInfo, OpenMode.AGENT_OFFSCREEN, DisplayLease(packageInfo.appId, 1, 9, 3)) is OpenResult.Accepted)
        assertEquals(9, bridge.launched.last().displayId)
    }

    @Test
    fun bridgeLaunchFailureIsTerminalWithoutAnUnavailableFallbackCode() {
        val bridge = FakeBridge(available = true).apply { failLaunch = true }
        val installed = installed()
        val kernel = NewBlackboxKernel(bridge)
        assertEquals(EngineResult.Completed, kernel.register(installed))
        val failed = kernel.open(installed, OpenMode.MANUAL_FOREGROUND) as OpenResult.Failed
        assertEquals(InstallErrorCode.IO_FAILURE, failed.code)
        assertTrue(bridge.launchAttempted)
    }

    @Test
    fun processSlotsBindGenerationAndFailClosedWhenExhausted() {
        val slots = ProxySlotPlan()
        val first = slots.allocate(AppId("one"), 1)
        val second = slots.allocate(AppId("two"), 1)
        assertNotNull(first)
        assertNotNull(second)
        assertEquals(":guest0", first!!.processName)
        assertEquals(":guest1", second!!.processName)
        assertNull(slots.allocate(AppId("three"), 1))
        assertNull(slots.allocate(AppId("one"), 2))
        assertTrue(slots.release(first))
        assertFalse(slots.release(first))
        val replacement = slots.allocate(AppId("three"), 2)
        assertNotNull(replacement)
        assertEquals(2, replacement!!.generation)
        assertEquals(AppId("three"), replacement.appId)
    }

    private fun installed(
        appId: AppId = AppId("probe"),
        generation: Long = 1,
    ) = InstalledPackage(
        appId,
        PackageIdentity("dev.agentphone.probe", 1, null, setOf("a".repeat(64))),
        ApkArtifact(ApkRole.BASE, null, "/tmp/probe.apk", 1),
        emptyList(),
        PackageSource.IMPORTED_FILES,
        generation,
        1,
        "probe-data",
    )

    private class FakeBridge(private val available: Boolean) : BlackBoxBridge {
        data class Launch(val appId: AppId, val mode: OpenMode, val displayId: Int?)
        val launched = mutableListOf<Launch>()
        var failLaunch = false
        var launchAttempted = false

        override fun isAvailable() = available
        override fun bridgeCapabilities() = EngineCapabilities(true, true, true, true, "fake")
        override fun install(installed: InstalledPackage) = EngineResult.Completed
        override fun launch(appId: AppId, mode: OpenMode, displayLease: dev.agentphone.engine.api.DisplayLease?): OpenResult {
            launchAttempted = true
            check(!failLaunch) { "launch failed" }
            launched += Launch(appId, mode, displayLease?.displayId)
            return OpenResult.Accepted(appId, 1)
        }
        override fun stop(appId: AppId) = EngineResult.Completed
        override fun revoke(appId: AppId) = EngineResult.Completed
    }
}
