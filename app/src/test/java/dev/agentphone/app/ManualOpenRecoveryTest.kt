package dev.agentphone.app

import org.junit.Assert.assertEquals
import org.junit.Test

class ManualOpenRecoveryTest {
    private val alive = ManualOpenRecovery.Evidence(processAlive = true, windowVisible = true)

    @Test fun boundedWatcherDistinguishesCrashTimeoutReadyAndUserLeft() {
        assertEquals(ManualOpenRecovery.Outcome.GUEST_CRASHED,
            ManualOpenRecovery.evaluate(alive.copy(processAlive = false, mainProcessCrash = true), 100))
        assertEquals(ManualOpenRecovery.Outcome.WINDOW_TIMEOUT,
            ManualOpenRecovery.evaluate(alive.copy(processAlive = true, windowVisible = false), ManualOpenRecovery.DEFAULT_TIMEOUT_MS))
        assertEquals(ManualOpenRecovery.Outcome.READY, ManualOpenRecovery.evaluate(alive, 100))
        assertEquals(ManualOpenRecovery.Outcome.USER_LEFT,
            ManualOpenRecovery.evaluate(alive.copy(userLeft = true), 6_000))
    }

    @Test fun fuseIsActionableAndPollingIsBounded() {
        assertEquals(ManualOpenRecovery.Outcome.CRASH_FUSE_OPEN,
            ManualOpenRecovery.evaluate(ManualOpenRecovery.Evidence(false, false, crashFuseOpen = true), 200))
        assertEquals(100, ManualOpenRecovery.nextPollDelay(1))
        assertEquals(200, ManualOpenRecovery.nextPollDelay(100))
        assertEquals(500, ManualOpenRecovery.nextPollDelay(500))
    }
}
