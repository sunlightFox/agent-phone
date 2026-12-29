package dev.agentphone.offscreen

import org.junit.Assert.*
import org.junit.Test

class WindowRecoveryStateTest {
    @Test fun allFailureSignalsHaveSameRetryContractForMultipleApps() {
        listOf("app-a", "app-b").forEach { _ ->
            listOf(
                WindowRecoveryState.Signal.MIGRATION_TIMEOUT,
                WindowRecoveryState.Signal.APPLIED_MISMATCH,
                WindowRecoveryState.Signal.GUEST_CRASHED,
                WindowRecoveryState.Signal.BINDER_DEAD,
                WindowRecoveryState.Signal.CRASH_FUSE_OPEN,
            ).forEach { signal ->
                val result = WindowRecoveryState.resolve(signal)
                assertEquals(WindowRecoveryState.Status.FAILED, result.status)
                assertTrue(result.retryable)
                assertNotNull(result.code)
                assertTrue(result.suggestedAction.isNotBlank())
            }
            assertEquals(WindowRecoveryState.Status.USER_TAKEOVER,
                WindowRecoveryState.resolve(WindowRecoveryState.Signal.USER_TAKEOVER).status)
            assertFalse(WindowRecoveryState.resolve(WindowRecoveryState.Signal.USER_TAKEOVER).retryable)
            assertEquals(WindowRecoveryState.Status.READY,
                WindowRecoveryState.resolve(WindowRecoveryState.Signal.READY).status)
        }
    }
}
