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
            override fun blockInput(lease: SessionLease) { events += "block" }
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
}
