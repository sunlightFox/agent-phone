package dev.agentphone.offscreen

import dev.agentphone.bridge.*
import dev.agentphone.contracts.AppId
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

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
    private var collapseOnBackground = false
    private var revealCount = 0
    private var frameConsumed = 3L
    private var backgroundStarted: CountDownLatch? = null
    private var releaseBackground: CountDownLatch? = null
    private var resumeAwaitEntered: CountDownLatch? = null
    private var resumeAwaitRelease: CountDownLatch? = null
    @Volatile private var resumeAwaitThread: String? = null
    private var blockResumeAwait = false
    private var clockNanos = 0L
    private val activityTracker = LeaseActivityTracker(LeaseTtlPolicy(idleMillis = 30_000, graceMillis = 5_000)) { clockNanos }
    private fun action(lease: SessionLease, windowId: String, revision: Long, operationId: String, action: UiAction) =
        UiActionRequest(lease, windowId, revision, "search", operationId, action, 1_000)
    private val manager: AndroidOffscreenSessionManager = AndroidOffscreenSessionManager(
        DisplayBackendFactory {
            object : DisplayBackend {
                override val displayId = 42
                override fun setOnStopped(callback: () -> Unit) {}
                override fun statistics() = FrameStatistics(frameConsumed++, 1)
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
            override fun expectWindow(appId: AppId, lease: SessionLease) { blocked = false; events += "expect" }
            override fun awaitTargetWindow(appId: AppId, lease: SessionLease, expectedDisplay: Int, timeoutMillis: Long): TargetWindow? {
                if (blockResumeAwait && machineStatePaused()) {
                    resumeAwaitThread = Thread.currentThread().name
                    resumeAwaitEntered?.countDown()
                    runCatching { resumeAwaitRelease?.await(2, TimeUnit.SECONDS) }
                }
                return TargetWindow("window", actual)
            }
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
            override fun lastFailure(appId: AppId, lease: SessionLease) =
                if (collapseOnBackground) PortResult<Nothing>(code = ErrorCode.NOT_READY, message = "content tree collapsed") else null
            override fun backgroundGuest(lease: SessionLease): Boolean {
                if (recordBackground) events += "background"
                backgroundStarted?.countDown()
                releaseBackground?.await(2, TimeUnit.SECONDS)
                return recordBackground
            }
            override fun blockInput(lease: SessionLease) { blocked = true; events += "block" }
            override fun detachBridge(lease: SessionLease) { events += "detach" }
            override fun closeTargetWindow(lease: SessionLease) { events += "close" }
        },
        leaseActivity = activityTracker,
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
        assertTrue((manager.statistics().frames?.consumed ?: 0) >= 3)
        assertEquals(1L, manager.statistics().frames?.dropped)
        assertEquals(listOf("expect", "launch") + cleanup, events)
    }

    @Test fun closeThenReopenSameAppThreeTimesClearsPriorLeaseState() {
        repeat(3) { index ->
            val opened = manager.open(request)
            assertTrue("open cycle $index", opened.isSuccess)
            val lease = requireNotNull(opened.value).lease
            assertTrue("close cycle $index", manager.close(lease, 1_000).isSuccess)
            assertEquals(SessionState.CLOSED, manager.status(lease, 100).value?.state)
            assertNull(manager.currentSession())
        }
        val fourth = manager.open(request)
        assertTrue(fourth.message.orEmpty(), fourth.isSuccess)
        assertEquals(SessionState.READY, fourth.value?.state)
    }

    @Test fun verifiedSearchPathRenewsOneLeaseAcrossSimulatedSixtySeconds() {
        clockNanos = 0
        val opened = requireNotNull(manager.open(request).value)
        val channel = StableGuestChannel(opened.lease)
        manager.attachGuestUiChannel(channel)
        val first = manager.inspect(InspectRequest(opened.lease), 1_000)
        assertTrue(first.message.orEmpty(), first.isSuccess)
        val firstTree = requireNotNull(first.value)
        clockNanos += TimeUnit.SECONDS.toNanos(20)
        assertTrue(manager.perform(action(opened.lease, firstTree.windowId, firstTree.treeRevision, "tap-search", UiAction.Click)) is ActionResult.Verified)
        val afterTap = manager.inspect(InspectRequest(opened.lease, firstTree.windowId), 1_000)
        assertTrue(afterTap.message.orEmpty(), afterTap.isSuccess)
        val afterTapTree = requireNotNull(afterTap.value)
        clockNanos += TimeUnit.SECONDS.toNanos(20)
        assertTrue(manager.perform(action(opened.lease, afterTapTree.windowId, afterTapTree.treeRevision, "type-coffee", UiAction.SetText("咖啡"))) is ActionResult.Verified)
        val results = manager.inspect(InspectRequest(opened.lease, afterTapTree.windowId), 1_000)
        assertTrue(results.message.orEmpty(), results.isSuccess)
        clockNanos += TimeUnit.SECONDS.toNanos(20)
        assertEquals(SessionState.READY, manager.status(opened.lease, 1_000).value?.state)
        assertEquals(opened.lease, manager.currentSession()?.lease)
        assertEquals(LeaseTtlState.ACTIVE, activityTracker.check(opened.lease))
    }

    @Test fun staleWindowStatusIsRetryableAndDoesNotKillReadyLease() {
        val opened = requireNotNull(manager.open(request).value)
        blocked = true
        val status = manager.status(opened.lease, 100)
        assertEquals(ErrorCode.NOT_READY, status.code)
        assertEquals(SessionState.READY, manager.currentSession()?.state)
    }

    @Test fun launcherFailureRevokes() {
        launch = { PortResult(code = ErrorCode.ENGINE_UNAVAILABLE) }
        assertEquals(ErrorCode.ENGINE_UNAVAILABLE, manager.open(request).code)
        assertEquals(listOf("expect", "launch") + cleanup, events)
        assertNull(manager.statistics().launchToWindowReadyMillis)
    }

    @Test fun contentCollapseAfterBackgroundNeverCommitsReady() {
        recordBackground = true
        collapseOnBackground = true
        val result = manager.open(request)
        assertEquals(ErrorCode.NOT_READY, result.code)
        assertNull(result.value)
        assertNull(manager.currentSession())
        assertTrue("background" in events)
        assertEquals(listOf("block", "detach", "close", "release"), events.takeLast(4))
    }

    @Test fun takeoverCanPauseDuringBackgroundVerificationAndWinsOverContentFailure() {
        recordBackground = true
        collapseOnBackground = true
        backgroundStarted = CountDownLatch(1)
        releaseBackground = CountDownLatch(1)
        val executor = Executors.newFixedThreadPool(2)
        try {
            val opening = executor.submit<PortResult<SessionInfo>> { manager.open(request) }
            assertTrue("background operation did not start", backgroundStarted!!.await(5, TimeUnit.SECONDS))
            val takeover = executor.submit<Boolean> { manager.userTookOver(id) }
            val takeoverCompletedBeforeBackground = try {
                takeover.get(500, TimeUnit.MILLISECONDS)
            } catch (_: Exception) {
                false
            }
            releaseBackground!!.countDown()

            assertTrue("takeover waited for background verification", takeoverCompletedBeforeBackground)
            val result = opening.get(5, TimeUnit.SECONDS)
            assertEquals(SessionState.PAUSED_USER_TAKEOVER, result.value?.state)
            assertNull(result.code)
            assertFalse("paused session must not be revoked", manager.currentSession() == null)
        } finally {
            releaseBackground?.countDown()
            executor.shutdownNow()
        }
    }

    @Test fun failedOpenBestEffortRevokesLiveGuestEndpointBeforeDisplayRelease() {
        val channel = CountingGuestChannel()
        manager.attachGuestUiChannel(channel)
        launch = { PortResult(code = ErrorCode.DISPLAY_REJECTED, message = "test failure") }

        assertEquals(ErrorCode.DISPLAY_REJECTED, manager.open(request).code)
        assertEquals(1, channel.revokes)
        assertEquals(listOf("expect", "launch") + cleanup, events)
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
        val requestStatus = manager.status(session.lease, 1000)
        assertEquals(SessionState.PAUSED_USER_TAKEOVER, requestStatus.value?.state)
        awaitState(SessionState.READY)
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
        awaitCondition { revealCount == 1 }
        assertEquals(1, revealCount)
    }

    @Test fun takeoverMonitorPausesWithoutWaitingForAnAgentToolCall() {
        val session = requireNotNull(manager.open(request).value)
        takeoverSignal = true
        val deadline = System.nanoTime() + 1_000_000_000L
        while (manager.currentSession()?.state == SessionState.READY && System.nanoTime() < deadline) Thread.sleep(10)
        assertEquals(SessionState.PAUSED_USER_TAKEOVER, manager.currentSession()?.state)
        assertEquals(session.lease, manager.currentSession()?.lease)
        awaitCondition { revealCount == 1 }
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
        assertEquals(SessionState.PAUSED_USER_TAKEOVER, status.value?.state)
        awaitState(SessionState.FAILED)
        assertEquals(SessionState.FAILED, manager.status(session.lease, 1000).value?.state)
        assertFalse(manager.isLeaseValid(session.lease))
    }

    @Test fun takeoverResumeWaitingRunsOffCallerThreadAndStatusReturnsWithoutWaiting() {
        val session = requireNotNull(manager.open(request).value)
        assertTrue(manager.userTookOver(session.lease))
        Thread.sleep(550)
        foreground = GuestForegroundState.BACKGROUND
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        resumeAwaitEntered = entered
        resumeAwaitRelease = release
        blockResumeAwait = true

        val callerThread = Thread.currentThread().name
        val started = System.nanoTime()
        val status = manager.status(session.lease, 1000)
        val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)
        assertEquals(SessionState.PAUSED_USER_TAKEOVER, status.value?.state)
        assertTrue("status should only enqueue migration, elapsed=${elapsedMs}ms", elapsedMs < 200)
        assertTrue("resume worker did not reach window wait", entered.await(1, TimeUnit.SECONDS))
        assertNotEquals(callerThread, resumeAwaitThread)
        assertEquals("offscreen-session-migration", resumeAwaitThread)
        release.countDown()
        awaitState(SessionState.READY)
    }

    @Test fun repeatedTakeoverAndReturnConvergesOnOneReadyLease() {
        val session = requireNotNull(manager.open(request).value)
        repeat(3) {
            assertTrue(manager.userTookOver(session.lease))
            assertEquals(SessionState.PAUSED_USER_TAKEOVER, manager.currentSession()?.state)
            Thread.sleep(510)
            foreground = GuestForegroundState.BACKGROUND
            assertEquals(SessionState.PAUSED_USER_TAKEOVER, manager.status(session.lease, 1000).value?.state)
            awaitState(SessionState.READY)
            assertEquals(session.lease, manager.currentSession()?.lease)
            assertEquals(42, manager.currentSession()?.displayId)
        }
        assertEquals(SessionState.READY, manager.currentSession()?.state)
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

    private fun machineStatePaused() = manager.currentSession()?.state == SessionState.PAUSED_USER_TAKEOVER

    private fun awaitState(expected: SessionState) = awaitCondition { manager.currentSession()?.state == expected }

    private fun awaitCondition(condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2)
        while (!condition() && System.nanoTime() < deadline) Thread.sleep(10)
        assertTrue("condition did not become true before the bounded wait", condition())
    }
}

private class StableGuestChannel(private val lease: SessionLease) : GuestUiChannel {
    private var revision = 0L
    override fun declareWindow(declaration: GuestWindowDeclaration) = PortResult(Unit)
    override fun windowGone(lease: SessionLease, windowId: String, processId: String) = PortResult(Unit)
    override fun revoke(lease: SessionLease, timeoutMillis: Long) = PortResult(Unit)
    override fun setDeathListener(listener: GuestUiChannelDeathListener?) {}
    override fun inspect(request: InspectRequest, timeoutMillis: Long): PortResult<TreeSnapshot> {
        revision++
        return PortResult(TreeSnapshot(lease.sessionId, lease.epoch, "window", revision, emptyList(), false, null))
    }
    override fun waitFor(request: WaitRequest) = inspect(InspectRequest(lease), request.timeoutMillis)
    override fun perform(request: UiActionRequest): ActionResult {
        revision++
        return ActionResult.Verified("fake readback", revision)
    }
}

private class CountingGuestChannel : GuestUiChannel {
    var calls = 0
    var revokes = 0
    var onPerform: (() -> Unit)? = null
    var nextAction: ActionResult = ActionResult.Rejected(ErrorCode.NOT_READY, "test")
    override fun declareWindow(declaration: GuestWindowDeclaration) = PortResult(Unit)
    override fun windowGone(lease: SessionLease, windowId: String, processId: String) = PortResult(Unit)
    override fun revoke(lease: SessionLease, timeoutMillis: Long): PortResult<Unit> {
        revokes++
        return PortResult(Unit)
    }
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
