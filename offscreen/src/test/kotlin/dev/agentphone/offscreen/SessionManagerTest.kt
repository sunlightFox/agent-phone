package dev.agentphone.offscreen

import dev.agentphone.bridge.*
import dev.agentphone.contracts.AppId
import org.junit.Assert.*
import org.junit.Test

class SessionManagerTest {
    private val id = AppId("probe")
    private val request = OpenSessionRequest(id, 2000)
    private val events = mutableListOf<String>()
    private val cleanup = listOf("block", "detach", "close", "release")
    private var actual = 42
    private var launch: () -> PortResult<Unit> = { PortResult(Unit) }
    private var takeoverSignal = false
    private var foreground = GuestForegroundState.UNKNOWN
    private var blocked = false
    private var resumeAccepted = true
    private var recordBackground = false
    private var revealCount = 0
    private val manager = AndroidOffscreenSessionManager(
        DisplayBackendFactory {
            object : DisplayBackend {
                override val displayId = 42
                override fun setOnStopped(callback: () -> Unit) {}
                override fun statistics() = FrameStatistics(3, 1)
                override fun release() { events += "release" }
            }
        },
        GuestLauncher { app, _, display ->
            assertEquals(id, app)
            assertEquals(42, display)
            events += "launch"
            launch()
        },
        object : TargetWindowProbe {
            override fun expectWindow(appId: AppId, lease: SessionLease) { events += "expect" }
            override fun awaitTargetWindow(appId: AppId, lease: SessionLease, expectedDisplay: Int, timeoutMillis: Long) =
                TargetWindow("window", actual)
            override fun acceptsInput(lease: SessionLease) = !blocked
            override fun windowIdFor(lease: SessionLease) = if (blocked) null else "window"
            override fun displayIdFor(lease: SessionLease) = actual
            override fun takeoverDetected(lease: SessionLease): Boolean = takeoverSignal.also { takeoverSignal = false }
            override fun userTouched(lease: SessionLease): Boolean = takeoverSignal.also { takeoverSignal = false }
            override fun takeOverToForeground(lease: SessionLease): Boolean { revealCount++; return true }
            override fun foregroundState(lease: SessionLease) = foreground
            override fun beginResume(lease: SessionLease): Boolean {
                events += "retarget"
                blocked = false
                return resumeAccepted
            }
            override fun backgroundGuest(lease: SessionLease): Boolean {
                if (recordBackground) events += "background"
                return recordBackground
            }
            override fun blockInput(lease: SessionLease) { blocked = true; events += "block" }
            override fun detachBridge(lease: SessionLease) { events += "detach" }
            override fun closeTargetWindow(lease: SessionLease) { events += "close" }
        },
    )

    @Test fun onlyOneWriterFromStartingUntilClose() {
        launch = {
            assertEquals(ErrorCode.USER_ACTIVE, manager.open(request).code)
            PortResult(Unit)
        }
        val session = requireNotNull(manager.open(request).value)
        assertEquals(SessionState.READY, session.state)
        assertEquals(session, manager.currentSession())
        assertTrue(manager.isLeaseValid(session.lease))
        assertNotNull(manager.statistics().launchToWindowReadyMillis)
        assertEquals(ErrorCode.USER_ACTIVE, manager.open(request).code)
        assertTrue(manager.close(session.lease, 1000).isSuccess)
        assertFalse(manager.isLeaseValid(session.lease))
        assertEquals(FrameStatistics(3, 1), manager.statistics().frames)
        assertEquals(listOf("expect", "launch") + cleanup, events)
    }

    @Test fun launcherFailureRevokes() {
        launch = { PortResult(code = ErrorCode.ENGINE_UNAVAILABLE) }
        assertEquals(ErrorCode.ENGINE_UNAVAILABLE, manager.open(request).code)
        assertEquals(listOf("expect", "launch") + cleanup, events)
        assertNull(manager.statistics().launchToWindowReadyMillis)
    }

    @Test fun wrongDisplayNeverBecomesReady() {
        actual = 0
        assertEquals(ErrorCode.DISPLAY_REJECTED, manager.open(request).code)
        assertNull(manager.currentSession())
        assertEquals(cleanup, events.takeLast(4))
    }

    @Test fun matchingManualLaunchPausesWithoutClosingDisplayAndOtherAppDoesNothing() {
        val session = requireNotNull(manager.open(request).value)
        val countBefore = events.size
        assertFalse(manager.userTookOver(AppId("other")))
        assertEquals(SessionState.READY, manager.currentSession()?.state)
        assertTrue(manager.userTookOver(id))
        assertEquals(SessionState.PAUSED_USER_TAKEOVER, manager.currentSession()?.state)
        assertEquals(session.lease, manager.currentSession()?.lease)
        assertEquals(ErrorCode.USER_ACTIVE, manager.open(OpenSessionRequest(AppId("other"), 1000)).code)
        assertEquals("block", events[countBefore])
        assertFalse("close" in events.drop(countBefore))
        assertFalse("release" in events.drop(countBefore))
        assertEquals(0, revealCount)
        val status = requireNotNull(manager.status(session.lease, 100).value)
        assertEquals(SessionState.PAUSED_USER_TAKEOVER, status.state)
        assertEquals(session.windowId, status.windowId)
    }

    @Test fun takeoverDuringStartingReturnsPausedAndDoesNotBackgroundGuest() {
        launch = {
            assertTrue(manager.userTookOver(id))
            PortResult(Unit)
        }
        val result = manager.open(request)
        assertTrue(result.isSuccess)
        assertEquals(SessionState.PAUSED_USER_TAKEOVER, result.value?.state)
        assertFalse("background" in events)
        assertFalse("release" in events)
    }

    @Test fun guestOperationsAreGatedWhilePausedAndResumeAfterStableBackground() {
        val session = requireNotNull(manager.open(request).value)
        val channel = CountingGuestChannel()
        manager.attachGuestUiChannel(channel)
        assertTrue(manager.userTookOver(session.lease))
        val waitedAt = System.nanoTime()
        assertEquals(ErrorCode.PAUSED_USER_TAKEOVER,
            manager.waitFor(WaitRequest(session.lease, NodePredicate(text = "ready"), 5000)).code)
        assertTrue("paused wait should return immediately", System.nanoTime() - waitedAt < 300_000_000L)
        assertEquals(ErrorCode.PAUSED_USER_TAKEOVER, manager.inspect(InspectRequest(session.lease), 1000).code)
        val rejected = manager.perform(UiActionRequest(session.lease, "window", 1, null, "op", UiAction.Back, 1000))
        assertEquals(ErrorCode.PAUSED_USER_TAKEOVER, (rejected as ActionResult.Rejected).code)
        assertEquals(0, channel.calls)
        val pausedStatus = requireNotNull(manager.status(session.lease, 100).value)
        assertEquals(SessionState.PAUSED_USER_TAKEOVER, pausedStatus.state)
        assertEquals(session.windowId, pausedStatus.windowId)

        Thread.sleep(550)
        foreground = GuestForegroundState.BACKGROUND
        val resumed = manager.status(session.lease, 1000).value
        assertEquals(SessionState.READY, resumed?.state)
        assertEquals(session.lease, resumed?.lease)
        assertEquals("window", resumed?.windowId)
        assertTrue("retarget" in events)
        assertEquals(ErrorCode.NOT_READY, manager.inspect(InspectRequest(session.lease), 1000).code)
        assertEquals(1, channel.calls)
    }

    @Test fun detectedTouchPausesBeforeDispatchingAnyAction() {
        val session = requireNotNull(manager.open(request).value)
        val channel = CountingGuestChannel()
        manager.attachGuestUiChannel(channel)
        takeoverSignal = true
        val result = manager.perform(UiActionRequest(session.lease, "window", 1, null, "op-touch", UiAction.Back, 1000))
        assertEquals(ErrorCode.PAUSED_USER_TAKEOVER, (result as ActionResult.Rejected).code)
        assertEquals(0, channel.calls)
        assertEquals(SessionState.PAUSED_USER_TAKEOVER, manager.currentSession()?.state)
        assertEquals(1, revealCount)
    }

    @Test fun takeoverMonitorPausesWithoutWaitingForAnAgentToolCall() {
        val session = requireNotNull(manager.open(request).value)
        takeoverSignal = true
        val deadline = System.nanoTime() + 1_000_000_000L
        while (manager.currentSession()?.state == SessionState.READY && System.nanoTime() < deadline) Thread.sleep(10)
        assertEquals(SessionState.PAUSED_USER_TAKEOVER, manager.currentSession()?.state)
        assertEquals(session.lease, manager.currentSession()?.lease)
        assertEquals(1, revealCount)
    }

    @Test fun guestSideTouchRaceIsTranslatedToPausedCodeWithoutTreatingItAsExpired() {
        val session = requireNotNull(manager.open(request).value)
        val channel = CountingGuestChannel().apply {
            onPerform = { takeoverSignal = true }
            nextAction = ActionResult.Rejected(ErrorCode.SESSION_EXPIRED, "Guest touch gate")
        }
        manager.attachGuestUiChannel(channel)
        val result = manager.perform(UiActionRequest(session.lease, "window", 1, null, "race", UiAction.Back, 1000))
        assertEquals(ErrorCode.PAUSED_USER_TAKEOVER, (result as ActionResult.Rejected).code)
        assertEquals(SessionState.PAUSED_USER_TAKEOVER, manager.currentSession()?.state)
        assertEquals(1, channel.calls)
    }

    @Test fun closeRemainsAvailableDuringUserTakeoverPause() {
        val session = requireNotNull(manager.open(request).value)
        assertTrue(manager.userTookOver(session.lease))
        assertTrue(manager.close(session.lease, 1000).isSuccess)
        assertNull(manager.currentSession())
        assertFalse(manager.isLeaseValid(session.lease))
        assertEquals(listOf("expect", "launch", "block", "block", "detach", "close", "release"), events)
    }

    @Test fun failedOffscreenRestoreReportsFailedInsteadOfReady() {
        val session = requireNotNull(manager.open(request).value)
        assertTrue(manager.userTookOver(session.lease))
        Thread.sleep(550)
        foreground = GuestForegroundState.BACKGROUND
        resumeAccepted = false
        val status = manager.status(session.lease, 1000)
        assertEquals(SessionState.FAILED, status.value?.state)
        assertFalse(manager.isLeaseValid(session.lease))
    }

    @Test fun onlyExpectedGuestCanRegisterAndOldDestructionDoesNotDetachReplacement() {
        val windows = WindowBinding<Any>()
        val lease = SessionLease(SessionId.create(), 1)
        val first = Any()
        val second = Any()
        assertNull(windows.register(id, first))
        windows.expect(id, lease)
        assertNull(windows.register(AppId("other"), first))
        assertNull(windows.register(id, first, 2))
        val key = requireNotNull(windows.register(id, first, 1))
        assertNotEquals(key, windows.register(id, second))
        assertNull(windows.unregister(first))
        assertSame(second, windows.lookup(lease)?.first)
        assertSame(second, windows.clear(lease))
        assertNull(windows.lookup(lease))
    }

    @Test fun windowDeclarationsReplaceAtomicallyAndRejectWrongDisplayOrEpoch() {
        val windows = WindowBinding<Any>()
        val lease = SessionLease(SessionId.create(), 9)
        val first = Any(); val successor = Any()
        windows.expect(id, lease, 42)
        assertFalse(windows.register(GuestWindowDeclaration(id, lease, 0, "bad", "guest"), first))
        assertFalse(windows.register(GuestWindowDeclaration(id, SessionLease(lease.sessionId, 8), 42, "old", "guest"), first))
        assertTrue(windows.register(GuestWindowDeclaration(id, lease, 42, "window-a", "guest-1"), first))
        assertEquals("window-a", windows.lookup(lease)?.second)
        assertTrue(windows.register(GuestWindowDeclaration(id, lease, 42, "window-b", "guest-1"), successor))
        assertSame(successor, windows.lookup(lease)?.first)
        assertEquals("window-b", windows.lookup(lease)?.second)
    }

    @Test fun missingActivityRejectsReadsWaitsAndActions() {
        val lease = SessionLease(SessionId.create(), 1)
        val bridge = GuestViewBridge({ null }, { lease }, { true }, { "w" })
        assertEquals(ErrorCode.NOT_READY, bridge.inspect(InspectRequest(lease), 1000).code)
        assertEquals(ErrorCode.NOT_READY, bridge.waitFor(WaitRequest(lease, NodePredicate("x"), 1000)).code)
        val result = bridge.perform(UiActionRequest(lease, "w", 1, null, "id", UiAction.Back, 1000))
        assertEquals(ErrorCode.NOT_READY, (result as ActionResult.Rejected).code)
    }

    @Test fun guestCrashDuringOpenFailsFastWithConcreteCode() {
        val crashManager = AndroidOffscreenSessionManager(
            DisplayBackendFactory {
                object : DisplayBackend {
                    override val displayId = 42
                    override fun setOnStopped(callback: () -> Unit) {}
                    override fun statistics() = FrameStatistics(3, 1)
                    override fun release() {}
                }
            },
            GuestLauncher { _, _, _ -> PortResult(Unit) },
            object : TargetWindowProbe {
                override fun awaitTargetWindow(appId: AppId, lease: SessionLease, expectedDisplay: Int, timeoutMillis: Long) = null
                override fun lastFailure(appId: AppId, lease: SessionLease) =
                    PortResult<Nothing>(code = ErrorCode.GUEST_CRASHED, message = "guest main process died")
                override fun blockInput(lease: SessionLease) {}
                override fun detachBridge(lease: SessionLease) {}
                override fun closeTargetWindow(lease: SessionLease) {}
            },
        )
        val result = crashManager.open(OpenSessionRequest(id, 20_000))
        assertEquals(ErrorCode.GUEST_CRASHED, result.code)
        assertNull(crashManager.currentSession())
    }
}

private class CountingGuestChannel : GuestUiChannel {
    var calls = 0
    var onPerform: (() -> Unit)? = null
    var nextAction: ActionResult = ActionResult.Rejected(ErrorCode.NOT_READY, "test")
    override fun declareWindow(declaration: GuestWindowDeclaration) = PortResult(Unit)
    override fun windowGone(lease: SessionLease, windowId: String, processId: String) = PortResult(Unit)
    override fun revoke(lease: SessionLease, timeoutMillis: Long) = PortResult(Unit)
    override fun setDeathListener(listener: GuestUiChannelDeathListener?) {}
    override fun inspect(request: InspectRequest, timeoutMillis: Long): PortResult<TreeSnapshot> {
        calls++
        return PortResult(code = ErrorCode.NOT_READY)
    }
    override fun waitFor(request: WaitRequest): PortResult<TreeSnapshot> {
        calls++
        return PortResult(code = ErrorCode.NOT_READY)
    }
    override fun perform(request: UiActionRequest): ActionResult {
        calls++
        onPerform?.invoke()
        return nextAction
    }
}
