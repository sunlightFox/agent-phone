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
    @Test fun sameLeaseWindowReplacementKeepsReadyAndRejectsOldEpochOrWrongDisplay() {
        val state = LeaseStateMachine()
        val first = state.begin(AppId("probe"))
        state.ready(first.lease, "window-a", 17)
        val successor = state.replaceWindow(first.lease, "window-b", 17)
        assertEquals(SessionState.READY, successor.state)
        assertEquals("window-b", successor.windowId)
        assertEquals(17, successor.displayId)
        try { state.replaceWindow(first.lease, "wrong-display", 18); fail() } catch (_: IllegalArgumentException) {}
        val oldEpoch = SessionLease(first.lease.sessionId, first.lease.epoch + 1)
        try { state.replaceWindow(oldEpoch, "old-epoch", 17); fail() } catch (_: IllegalArgumentException) {}
        state.close(first.lease)
        try { state.replaceWindow(first.lease, "after-close", 17); fail() } catch (_: IllegalArgumentException) {}
    }
    @Test fun secondSessionIsUserActiveUntilFirstLeaseCloses() {
        val state = LeaseStateMachine()
        val first = state.begin(AppId("first"))
        state.ready(first.lease, "window", 17)
        try { state.begin(AppId("second")); fail() } catch (_: IllegalStateException) {}
        state.close(first.lease)
        assertEquals(SessionState.STARTING, state.begin(AppId("second")).state)
    }
}
