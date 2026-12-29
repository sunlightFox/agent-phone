package dev.agentphone.engine

import dev.agentphone.contracts.AppId
import dev.agentphone.engine.api.ApkArtifact
import dev.agentphone.engine.api.ApkRole
import dev.agentphone.engine.api.EngineResult
import dev.agentphone.engine.api.InstallErrorCode
import dev.agentphone.engine.api.InstalledPackage
import dev.agentphone.engine.api.OpenMode
import dev.agentphone.engine.api.OpenResult
import dev.agentphone.engine.api.PackageIdentity
import dev.agentphone.engine.api.PackageSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class UnavailableKernelTest {
    @Test
    fun allKernelOperationsFailAndCapabilitiesMakeNoGuestClaims() {
        val appId = AppId("probe")
        val installed = InstalledPackage(
            appId, PackageIdentity("dev.agentphone.probe", 1, null, setOf("a".repeat(64))),
            ApkArtifact(ApkRole.BASE, null, "/host/base.apk", 10), emptyList(),
            PackageSource.HOST_REFERENCE, 1, 1, "probe-data",
        )
        val kernel = UnavailableKernel
        for (result in listOf(kernel.register(installed), kernel.close(appId), kernel.revoke(appId))) {
            assertEquals(InstallErrorCode.ENGINE_UNAVAILABLE, (result as EngineResult.Failed).code)
        }
        for (mode in OpenMode.entries) {
            val result = kernel.open(installed, mode) as OpenResult.Failed
            assertEquals(appId, result.appId)
            assertEquals(InstallErrorCode.ENGINE_UNAVAILABLE, result.code)
        }
        val caps = kernel.capabilities()
        assertFalse(caps.verifiedOnDevice)
        assertFalse(caps.supportsHostReference)
        assertFalse(caps.supportsSplit)
        assertFalse(caps.supportsOffscreen)
        assertFalse(caps.supportsMultiProcess)
        assertNull(caps.upstreamRevision)
    }
}
