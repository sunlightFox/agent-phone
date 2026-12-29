package dev.agentphone.offscreen

import android.os.IBinder
import android.os.RemoteException
import dev.agentphone.bridge.*
import dev.agentphone.contracts.AppId
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.TimeUnit

class BinderGuestUiChannelTest {
    private val lease = SessionLease(SessionId("binder-channel"), 2)
    private val info = SessionInfo(lease, AppId("guest.example"), SessionState.READY, "window", 31)

    @Test fun deadTransportReportsDeathOnceAndSubsequentCallsFailClosed() {
        val transport = FakeTransport().apply { failure = RemoteException("dead") }
        var callbackCount = 0
        var listenerCount = 0
        val channel = BinderGuestUiChannel(transport, { info }) { callbackCount++ }
        channel.setDeathListener(object : GuestUiChannelDeathListener {
            override fun onTransportDied(lease: SessionLease) { listenerCount++ }
        })

        val first = channel.inspect(InspectRequest(lease), 500)
        assertEquals(ErrorCode.TRANSPORT_DIED, first.code)
        transport.die()
        transport.die()
        assertEquals(1, callbackCount)
        assertEquals(1, listenerCount)
        assertEquals(ErrorCode.TRANSPORT_DIED, channel.inspect(InspectRequest(lease), 500).code)
        assertEquals(1, callbackCount)
        assertEquals(1, listenerCount)
    }

    @Test fun callTimeoutReturnsWithinDeadline() {
        val transport = FakeTransport()
        val channel = BinderGuestUiChannel(transport, { info })
        assertTrue(channel.declareWindow(GuestWindowDeclaration(info.appId, lease, 31, "window", "guest")).isSuccess)
        transport.hang = true
        val started = System.nanoTime()
        val result = channel.perform(action("timeout-op", 80))
        val elapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)

        assertTrue(result is ActionResult.UnknownOutcome)
        assertTrue("call exceeded bounded deadline: ${elapsedMillis}ms", elapsedMillis < 1000)
        assertEquals(1, transport.actionCalls)
    }

    @Test fun deathKeepsActionOutcomeUnknownAndNeverReplaysSameOperation() {
        val transport = FakeTransport()
        val channel = BinderGuestUiChannel(transport, { info })
        assertTrue(channel.declareWindow(GuestWindowDeclaration(info.appId, lease, 31, "window", "guest")).isSuccess)
        transport.failure = RemoteException("binder died")

        val first = channel.perform(action("same-op", 500))
        assertTrue(first is ActionResult.UnknownOutcome)
        assertEquals(ErrorCode.TRANSPORT_DIED, channel.inspect(InspectRequest(lease), 500).code)
        val afterDeath = channel.perform(action("same-op", 500))
        assertTrue(afterDeath is ActionResult.UnknownOutcome)
        assertEquals(ErrorCode.TRANSPORT_DIED, (afterDeath as ActionResult.UnknownOutcome).code)
        assertEquals(1, transport.actionCalls)
    }

    @Test fun replacingDeadHostChannelAroundLiveBinderRestoresReads() {
        val transport = FakeTransport().apply { failure = RemoteException("transient transact failure") }
        val firstChannel = BinderGuestUiChannel(transport, { info })
        assertEquals(ErrorCode.TRANSPORT_DIED, firstChannel.inspect(InspectRequest(lease), 500).code)
        assertTrue(firstChannel.isDead())

        // BinderWindowProbe obtains this same still-live Binder again and wraps a fresh channel.
        transport.failure = null
        transport.successorWindow = "window-2"
        val replacement = BinderGuestUiChannel(transport, { info })
        val restored = replacement.inspect(InspectRequest(lease), 500)
        assertTrue(restored.message.orEmpty(), restored.isSuccess)
        assertEquals("window-2", restored.value?.windowId)
        assertFalse(replacement.isDead())
    }

    @Test fun successorWindowInspectFollowsAndStaleActionCarriesCurrentWindowId() {
        val transport = FakeTransport()
        val channel = BinderGuestUiChannel(transport, { info })
        assertTrue(channel.declareWindow(GuestWindowDeclaration(info.appId, lease, 31, "window", "guest")).isSuccess)
        // Guest moved Splash -> Main: host cache still says "window".
        transport.successorWindow = "window-2"
        val followed = channel.inspect(InspectRequest(lease, "window"), 500)
        assertTrue(followed.isSuccess)
        assertEquals("window-2", followed.value!!.windowId)
        val rejected = channel.perform(action("stale-op", 500)) as ActionResult.Rejected
        assertEquals(ErrorCode.STALE_TREE, rejected.code)
        assertEquals("window-2", rejected.currentWindowId)
    }

    @Test fun probeInspectAllowsStartingWhileOrdinaryInspectRemainsReadyGated() {
        var current = info.copy(state = SessionState.STARTING)
        val transport = FakeTransport()
        val channel = BinderGuestUiChannel(transport, { current })

        val probeResult = channel.probeInspect(InspectRequest(lease), 500)
        assertTrue(probeResult.isSuccess)
        assertEquals(1, transport.inspectCalls)

        assertEquals(ErrorCode.SESSION_EXPIRED, channel.inspect(InspectRequest(lease), 500).code)
        assertEquals(1, transport.inspectCalls)

        current = info
        assertTrue(channel.inspect(InspectRequest(lease), 500).isSuccess)
        assertEquals(2, transport.inspectCalls)
    }

    @Test fun probeInspectRejectsLeaseMismatchWithoutCallingTransport() {
        val transport = FakeTransport()
        val channel = BinderGuestUiChannel(transport, { info.copy(state = SessionState.STARTING) })
        val otherLease = SessionLease(lease.sessionId, lease.epoch + 1)

        assertEquals(ErrorCode.SESSION_EXPIRED, channel.probeInspect(InspectRequest(otherLease), 500).code)
        assertEquals(0, transport.inspectCalls)
    }

    private fun action(id: String, timeout: Long) = UiActionRequest(lease, "window", 1, null, id, UiAction.Back, timeout)

    private class FakeTransport : GuestBinderTransport {
        private var recipient: IBinder.DeathRecipient? = null
        @Volatile var failure: Exception? = null
        @Volatile var hang = false
        @Volatile var actionCalls = 0
        @Volatile var inspectCalls = 0
        @Volatile var successorWindow: String? = null
        override fun linkToDeath(recipient: IBinder.DeathRecipient) { this.recipient = recipient }
        fun die() { recipient?.binderDied() }

        override fun transact(code: Int, payload: ByteArray, operationTimeout: Long?): ByteArray {
            if (code == 4) actionCalls++
            if (code == 2) inspectCalls++
            failure?.let { throw it }
            if (hang) Thread.sleep(10_000)
            val successor = successorWindow
            return when {
                code == 2 && successor != null -> GuestWireCodec.encodeTreeResult(
                    PortResult(TreeSnapshot(SessionId("binder-channel"), 2, successor, 5, emptyList(), false, null)))
                code == 2 -> GuestWireCodec.encodeTreeResult(
                    PortResult(TreeSnapshot(SessionId("binder-channel"), 2, "window", 5, emptyList(), false, null)))
                code == 4 && successor != null -> GuestWireCodec.encodeActionResult(
                    ActionResult.Rejected(ErrorCode.STALE_TREE, "Window changed", successor))
                code == 4 -> GuestWireCodec.encodeActionResult(ActionResult.DispatchedUnverified("sent"))
                else -> GuestWireCodec.encodeUnitResult(PortResult(Unit))
            }
        }
    }
}
