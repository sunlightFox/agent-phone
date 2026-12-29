package dev.agentphone.engine.blackbox

import dev.agentphone.contracts.AppId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProxySlotPlanTest {
    @Test
    fun allocationReleaseAndBindingAreDeterministic() {
        val plan = ProxySlotPlan()
        val app = AppId("chrome")
        val slot = plan.allocate(app, 1)
        assertNotNull(slot)
        assertEquals(slot, plan.find(app))
        assertEquals(slot, plan.allocate(app, 1))
        assertNull(plan.allocate(app, 2))
        assertTrue(plan.release(slot!!))
        assertFalse(plan.release(slot))
        assertNull(plan.find(app))
    }

    @Test
    fun constantsKeepManifestComponentCountsAligned() {
        assertEquals(ProxySlotPlan.PROCESS_COUNT, ProxySlotPlan.ACTIVITY_COUNT)
        assertEquals(ProxySlotPlan.PROCESS_COUNT, ProxySlotPlan.SERVICE_COUNT)
        assertEquals(ProxySlotPlan.PROCESS_COUNT, ProxySlotPlan.PROVIDER_COUNT)
        assertEquals(ProxySlotPlan.PROCESS_COUNT, ProxySlotPlan.RECEIVER_COUNT)
    }
}
