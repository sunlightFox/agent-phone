package dev.agentphone.offscreen

import dev.agentphone.bridge.*
import dev.agentphone.contracts.AppId
import org.junit.Assert.*
import org.junit.Test

class SessionPolicyTest {
    @Test fun stateMachineAndTakeoverInvalidateOldLease() {
        val state = LeaseStateMachine(); val starting = state.begin(AppId("probe")); assertFalse(state.valid(starting.lease))
        state.ready(starting.lease, "w", 17); assertTrue(state.valid(starting.lease))
        state.takeover(starting.lease); assertFalse(state.valid(starting.lease))
        state.close(starting.lease)
        try { state.ready(starting.lease, "w2", 17); fail() } catch (_: IllegalArgumentException) {}
    }
    @Test fun takeoverBlocksBeginAndClosedSessionAllowsNextBegin() {
        val state = LeaseStateMachine(); val first = state.begin(AppId("probe"))
        state.ready(first.lease, "w", 17); state.takeover(first.lease)
        try { state.begin(AppId("second")); fail() } catch (_: IllegalStateException) {}
        state.close(first.lease)
        assertEquals(SessionState.STARTING, state.begin(AppId("second")).state)
    }
    @Test fun displayMismatchFailsClosedAndNeverOffersFallback() {
        assertNull(DisplayLaunchPolicy.verify(8, 8))
        assertEquals(ErrorCode.DISPLAY_REJECTED, DisplayLaunchPolicy.verify(8, 0))
        assertEquals(ErrorCode.DISPLAY_REJECTED, DisplayLaunchPolicy.verify(8, null))
    }
    @Test fun cleanupOrderBlocksInputBeforeWindowAndDisplayRelease() {
        CleanupPolicy.validate(listOf(CleanupStep.BLOCK_INPUT, CleanupStep.DETACH_LISTENERS, CleanupStep.CLOSE_WINDOW, CleanupStep.RELEASE_DISPLAY))
        try { CleanupPolicy.validate(listOf(CleanupStep.RELEASE_DISPLAY, CleanupStep.BLOCK_INPUT)); fail() } catch (_: IllegalArgumentException) {}
    }
}
