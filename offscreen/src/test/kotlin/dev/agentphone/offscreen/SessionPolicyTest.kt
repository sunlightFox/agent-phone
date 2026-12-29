package dev.agentphone.offscreen

import dev.agentphone.bridge.*
import dev.agentphone.contracts.AppId
import org.junit.Assert.*
import org.junit.Test

class SessionPolicyTest {
    @Test fun activeCallsRenewTheIdleLeaseAndGraceDoesNotExpireImmediately() {
        var now = 0L
        val lease = SessionLease(SessionId("ttl"), 1)
        val tracker = LeaseActivityTracker(LeaseTtlPolicy(idleMillis = 100, graceMillis = 20)) { now }
        tracker.start(lease)
        now = 90_000_000L
        assertEquals(LeaseTtlState.ACTIVE, tracker.renew(lease))
        now = 180_000_000L
        assertEquals(LeaseTtlState.ACTIVE, tracker.renew(lease))
        now = 285_000_000L
        assertEquals(LeaseTtlState.GRACE, tracker.renew(lease))
        now = 300_000_000L
        assertEquals(LeaseTtlState.ACTIVE, tracker.check(lease))
        now = 421_000_000L
        assertEquals(LeaseTtlState.EXPIRED, tracker.check(lease))
    }

    @Test fun binderReconnectBackoffIsBounded() {
        assertEquals(5, BinderReconnectPolicy.MAX_ATTEMPTS)
        assertEquals(listOf(250L, 500L, 1_000L, 2_000L, 2_000L),
            (1..BinderReconnectPolicy.MAX_ATTEMPTS).map(BinderReconnectPolicy::delayMillis))
    }

    @Test fun readyCanPauseAndResumeWithTheSameLeaseAndWindowCanAdvance() {
        val state = LeaseStateMachine(); val starting = state.begin(AppId("probe")); assertFalse(state.valid(starting.lease))
        state.displayAllocated(starting.lease, 17)
        state.ready(starting.lease, "w", 17); assertTrue(state.valid(starting.lease))
        state.pauseForTakeover(starting.lease)
        assertFalse(state.valid(starting.lease))
        assertTrue(state.owns(starting.lease))
        assertEquals(starting.lease, state.current?.lease)
        assertEquals(SessionState.PAUSED_USER_TAKEOVER, state.current?.state)
        val resumed = state.resume(starting.lease, "w2", 17)
        assertEquals(starting.lease, resumed.lease)
        assertEquals(SessionState.READY, resumed.state)
        assertEquals("w2", resumed.windowId)
        assertTrue(state.valid(starting.lease))
    }
    @Test fun pausedSessionBlocksSecondWriterAndCanCloseButCannotResumeAfterClose() {
        val state = LeaseStateMachine(); val first = state.begin(AppId("probe"))
        state.displayAllocated(first.lease, 17)
        state.ready(first.lease, "w", 17); state.pauseForTakeover(first.lease)
        try { state.begin(AppId("second")); fail() } catch (_: IllegalStateException) {}
        state.close(first.lease)
        assertFalse(state.owns(first.lease))
        assertEquals(SessionState.STARTING, state.begin(AppId("second")).state)
        try { state.resume(first.lease, "w2", 17); fail() } catch (_: IllegalArgumentException) {}
    }
    @Test fun legacyTakeoverStateRemainsTerminalForStatus2Compatibility() {
        SessionTransitions.requireAllowed(SessionState.READY, SessionState.USER_TAKEOVER)
        SessionTransitions.requireAllowed(SessionState.USER_TAKEOVER, SessionState.CLOSED)
        try { SessionTransitions.requireAllowed(SessionState.USER_TAKEOVER, SessionState.READY); fail() }
        catch (_: IllegalArgumentException) {}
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
