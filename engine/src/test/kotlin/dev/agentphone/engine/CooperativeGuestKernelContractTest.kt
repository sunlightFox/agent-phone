package dev.agentphone.engine

import dev.agentphone.contracts.AppId
import dev.agentphone.engine.api.EngineResult
import dev.agentphone.engine.api.InstallErrorCode
import dev.agentphone.engine.api.OpenResult
import dev.agentphone.engine.guest.CooperativeGuestKernelContract
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CooperativeGuestKernelContractTest {
    @Test
    fun capabilitiesAreTruthfullyLimitedAndUnverified() {
        val caps = CooperativeGuestKernelContract.capabilities
        assertFalse(caps.supportsHostReference)
        assertFalse(caps.supportsSplit)
        assertTrue(caps.supportsOffscreen)
        assertFalse(caps.supportsMultiProcess)
        assertFalse(caps.verifiedOnDevice)
        assertTrue(caps.upstreamName.contains("not an upstream kernel"))
        assertEquals(null, caps.upstreamRevision)
    }

    @Test
    fun unregisteredCallsReturnNotRegistered() {
        val appId = AppId("cooperative-probe")
        assertEquals(InstallErrorCode.NOT_REGISTERED, (CooperativeGuestKernelContract.unregisteredResult() as EngineResult.Failed).code)
        assertEquals(InstallErrorCode.NOT_REGISTERED, (CooperativeGuestKernelContract.unregisteredResult() as EngineResult.Failed).code)
        val open = CooperativeGuestKernelContract.unregisteredOpen(appId) as OpenResult.Failed
        assertEquals(appId, open.appId)
        assertEquals(InstallErrorCode.NOT_REGISTERED, open.code)
    }
}
