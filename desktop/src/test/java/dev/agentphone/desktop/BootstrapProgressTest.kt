package dev.agentphone.desktop

import dev.agentphone.contracts.AppId
import dev.agentphone.contracts.BootstrapError
import dev.agentphone.contracts.BootstrapPhase
import dev.agentphone.contracts.BootstrapSnapshot
import dev.agentphone.contracts.BootstrapState
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BootstrapProgressTest {
    private val ready = BootstrapState(AppId("a"), BootstrapPhase.READY)
    private val removed = BootstrapState(AppId("b"), BootstrapPhase.USER_REMOVED)

    @Test
    fun emptyAndCompletedSnapshotsHaveNoProgressArea() {
        assertFalse(showBootstrapArea(BootstrapSnapshot(emptyList())))
        assertFalse(showBootstrapArea(BootstrapSnapshot(listOf(ready))))
        assertFalse(showBootstrapArea(BootstrapSnapshot(listOf(removed))))
        assertFalse(showBootstrapArea(BootstrapSnapshot(listOf(ready, removed))))
    }

    @Test
    fun unfinishedItemsKeepAreaVisibleEvenWithUnknownProgressOrPermanentFailure() {
        for (phase in BootstrapPhase.entries) {
            if (phase == BootstrapPhase.READY || phase == BootstrapPhase.USER_REMOVED) continue
            val error = when (phase) {
                BootstrapPhase.FAILED, BootstrapPhase.NEEDS_USER, BootstrapPhase.WAITING_NETWORK ->
                    BootstrapError("blocked", "暂不可用", retryable = phase != BootstrapPhase.FAILED)
                else -> null
            }
            val state = BootstrapState(AppId("c"), phase, error = error)
            assertTrue(phase.name, showBootstrapArea(BootstrapSnapshot(listOf(ready, removed, state))))
        }
    }
}
