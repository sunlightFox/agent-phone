package dev.agentphone.offscreen

import dev.agentphone.bridge.*
import dev.agentphone.contracts.AppId
import org.junit.Assert.*
import org.junit.Test

class GuestUiChannelTest {
    private val lease = SessionLease(SessionId("channel-session"), 4)
    private val app = AppId("guest.example")
    private val info = SessionInfo(lease, app, SessionState.READY, "window", 27)

    @Test fun malformedOrWrongWindowDeclarationFailsClosed() {
        val channel = InProcessGuestUiChannel(ActivityWindowRegistry(), object : GuestBridge {
            override fun inspect(request: InspectRequest, timeoutMillis: Long) = PortResult<TreeSnapshot>(code = ErrorCode.NOT_READY)
            override fun waitFor(request: WaitRequest) = PortResult<TreeSnapshot>(code = ErrorCode.NOT_READY)
            override fun perform(request: UiActionRequest) = ActionResult.Rejected(ErrorCode.NOT_READY, "unused")
        }, { info })
        val badDisplay = channel.declareWindow(GuestWindowDeclaration(app, lease, 0, "window", "guest-4"))
        assertEquals(ErrorCode.DISPLAY_REJECTED, badDisplay.code)
        val oldEpoch = channel.declareWindow(GuestWindowDeclaration(app, SessionLease(lease.sessionId, 3), 27, "window", "guest-4"))
        assertEquals(ErrorCode.SESSION_EXPIRED, oldEpoch.code)
    }

    @Test fun snapshotAndActionForwardThroughAdapterAndTransportDeathInvalidates() {
        var died = false
        val tree = TreeSnapshot(lease.sessionId, lease.epoch, "window", 9, emptyList(), false, null)
        var failTransport = false
        var actions = 0
        val channel = InProcessGuestUiChannel(ActivityWindowRegistry(), object : GuestBridge {
            override fun inspect(request: InspectRequest, timeoutMillis: Long): PortResult<TreeSnapshot> {
                if (failTransport) error("binder died")
                return PortResult(tree)
            }
            override fun waitFor(request: WaitRequest) = PortResult(tree)
            override fun perform(request: UiActionRequest): ActionResult {
                if (failTransport) error("binder died")
                actions++
                return ActionResult.Verified("readback", 10)
            }
        }, { info }, onTransportDied = { died = true })
        assertEquals(tree, channel.inspect(InspectRequest(lease), 1000).value)
        assertTrue(channel.perform(UiActionRequest(lease, "window", 9, null, "op-1", UiAction.Back, 1000)) is ActionResult.Verified)
        assertTrue(channel.perform(UiActionRequest(lease, "window", 9, null, "op-1", UiAction.Back, 1000)) is ActionResult.Verified)
        assertEquals(1, actions)
        failTransport = true
        val result = channel.inspect(InspectRequest(lease), 1000)
        assertEquals(ErrorCode.TRANSPORT_DIED, result.code)
        assertTrue(died)
    }
}
