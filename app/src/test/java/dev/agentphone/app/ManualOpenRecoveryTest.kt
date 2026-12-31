package dev.agentphone.app

import org.junit.Assert.assertEquals
import org.junit.Test

class ManualOpenRecoveryTest {
    private val alive = ManualOpenRecovery.Evidence(processAlive = true, windowVisible = true)

    @Test fun boundedWatcherDistinguishesCrashTimeoutReadyAndUserLeft() {
        assertEquals(ManualOpenRecovery.Outcome.GUEST_CRASHED,
            ManualOpenRecovery.evaluate(alive.copy(processAlive = false, mainProcessCrash = true), 100))
        assertEquals(ManualOpenRecovery.Outcome.WINDOW_TIMEOUT,
            ManualOpenRecovery.evaluate(
                ManualOpenRecovery.Evidence(processAlive = false, windowVisible = false),
                ManualOpenRecovery.DEFAULT_TIMEOUT_MS))
        assertEquals(ManualOpenRecovery.Outcome.READY, ManualOpenRecovery.evaluate(alive, 100))
        assertEquals(ManualOpenRecovery.Outcome.USER_LEFT,
            ManualOpenRecovery.evaluate(alive.copy(userLeft = true), 6_000))
    }

    @Test fun liveGuestWindowWinsOverCrashEvidence() {
        // Crash line from a previous instance must not fail a guest whose
        // window is already up: the failure dialog would sit above it
        // intercepting touch input.
        assertEquals(ManualOpenRecovery.Outcome.READY,
            ManualOpenRecovery.evaluate(alive.copy(mainProcessCrash = true), 100))
        assertEquals(ManualOpenRecovery.Outcome.READY,
            ManualOpenRecovery.evaluate(alive.copy(crashFuseOpen = true), 100))
    }

    @Test fun aliveProcessStillLoadingIsNotWindowTimeout() {
        // Clean-profile first runs exceed the plain timeout while the
        // guest process is alive and its window has not been seen yet.
        // Failing then presents a host dialog that remains above the
        // guest when it fronts moments later (tap dead, keys alive).
        val loading = ManualOpenRecovery.Evidence(processAlive = true, windowVisible = false)
        assertEquals(ManualOpenRecovery.Outcome.WAIT,
            ManualOpenRecovery.evaluate(loading, ManualOpenRecovery.DEFAULT_TIMEOUT_MS))
        assertEquals(ManualOpenRecovery.Outcome.WAIT,
            ManualOpenRecovery.evaluate(loading, ManualOpenRecovery.PROCESS_ALIVE_TIMEOUT_MS - 1))
        assertEquals(ManualOpenRecovery.Outcome.WINDOW_TIMEOUT,
            ManualOpenRecovery.evaluate(loading, ManualOpenRecovery.PROCESS_ALIVE_TIMEOUT_MS))
    }

    @Test fun failureDialogOnlyExistsWhileHostIsForegroundAndGuestNotAlive() {
        val dead = ManualOpenRecovery.Evidence(processAlive = false, windowVisible = false)
        val loading = ManualOpenRecovery.Evidence(processAlive = true, windowVisible = false)
        // Guest window alive: stale failure, drop presented/pending dialog.
        assertEquals(ManualOpenRecovery.DialogAction.DISMISS_ALIVE,
            ManualOpenRecovery.dialogAction(alive, hostVisible = true))
        assertEquals(ManualOpenRecovery.DialogAction.DISMISS_ALIVE,
            ManualOpenRecovery.dialogAction(alive, hostVisible = false))
        // Host desktop foreground and guest not up: dialog may present.
        assertEquals(ManualOpenRecovery.DialogAction.PRESENT,
            ManualOpenRecovery.dialogAction(dead, hostVisible = true))
        assertEquals(ManualOpenRecovery.DialogAction.PRESENT,
            ManualOpenRecovery.dialogAction(loading, hostVisible = true))
        // Guest/another app in front: never add a host window above it.
        assertEquals(ManualOpenRecovery.DialogAction.DEFER,
            ManualOpenRecovery.dialogAction(dead, hostVisible = false))
        assertEquals(ManualOpenRecovery.DialogAction.DEFER,
            ManualOpenRecovery.dialogAction(loading, hostVisible = false))
    }

    @Test fun fuseIsActionableAndPollingIsBounded() {
        assertEquals(ManualOpenRecovery.Outcome.CRASH_FUSE_OPEN,
            ManualOpenRecovery.evaluate(ManualOpenRecovery.Evidence(false, false, crashFuseOpen = true), 200))
        assertEquals(100, ManualOpenRecovery.nextPollDelay(1))
        assertEquals(200, ManualOpenRecovery.nextPollDelay(100))
        assertEquals(500, ManualOpenRecovery.nextPollDelay(500))
    }
}
