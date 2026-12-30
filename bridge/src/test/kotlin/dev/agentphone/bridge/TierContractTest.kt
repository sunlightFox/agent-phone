package dev.agentphone.bridge

import dev.agentphone.contracts.AppId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Hybrid-tier contract: container defaults stay Tier4, host apps advertise Tier1. */
class TierContractTest {
    private val lease = SessionLease(SessionId("s"), 1)

    @Test
    fun containerSessionDefaultsToTier4() {
        val info = SessionInfo(lease, AppId("guest.example"), SessionState.READY, "w", 42)
        assertEquals(ExecutionTier.TIER4_CONTAINER, info.tier)
        assertEquals(ExecutionMode.CONTAINER, info.mode)
        val map = sessionMap(info)
        assertEquals("tier4_container", map["tier"])
        assertEquals("container", map["mode"])
    }

    @Test
    fun hostNativeAppAdvertisesTier1WithContainerFallback() {
        val app = ContainerApp(
            AppId("guest.com.zhihu.android"), "知乎", "com.zhihu.android",
            ready = true, source = "host_reference", versionName = "1", versionCode = 1,
            state = "READY",
            tier = ExecutionTier.TIER1_HOST_NATIVE,
            availableTiers = listOf(ExecutionTier.TIER1_HOST_NATIVE, ExecutionTier.TIER4_CONTAINER),
            hostInstalled = true,
        )
        val map = appMap(app)
        assertEquals("tier1_host_native", map["tier"])
        assertEquals(listOf("tier1_host_native", "tier4_container"), map["availableTiers"])
        assertEquals(true, map["hostInstalled"])
    }

    @Test
    fun tierWireNamesAreStable() {
        assertEquals(
            listOf("tier1_host_native", "tier2_shell_vd", "tier3_work_profile", "tier4_container"),
            ExecutionTier.entries.map { it.wire },
        )
        assertTrue(ExecutionMode.entries.map { it.wire }.contains("background_vd"))
    }
}
