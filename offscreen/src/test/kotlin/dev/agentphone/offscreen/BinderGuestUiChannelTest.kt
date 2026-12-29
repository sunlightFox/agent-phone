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
        assertEquals(ErrorCode.SESSION_EXPIRED, channel.inspect(InspectRequest(lease), 500).code)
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

    @Test fun deathExpiresSessionAndNeverReplaysSameOperation() {
        val transport = FakeTransport()
        val channel = BinderGuestUiChannel(transport, { info })
        assertTrue(channel.declareWindow(GuestWindowDeclaration(info.appId, lease, 31, "window", "guest")).isSuccess)
        transport.failure = RemoteException("binder died")

        val first = channel.perform(action("same-op", 500))
        assertTrue(first is ActionResult.UnknownOutcome)
        assertEquals(ErrorCode.SESSION_EXPIRED, channel.inspect(InspectRequest(lease), 500).code)
        val afterDeath = channel.perform(action("same-op", 500))
        assertTrue(afterDeath is ActionResult.Rejected)
        assertEquals(ErrorCode.SESSION_EXPIRED, (afterDeath as ActionResult.Rejected).code)
        assertEquals(1, transport.actionCalls)
    }

    private fun action(id: String, timeout: Long) = UiActionRequest(lease, "window", 1, null, id, UiAction.Back, timeout)

    private class FakeTransport : GuestBinderTransport {
        private var recipient: IBinder.DeathRecipient? = null
        @Volatile var failure: Exception? = null
        @Volatile var hang = false
        @Volatile var actionCalls = 0
        override fun linkToDeath(recipient: IBinder.DeathRecipient) { this.recipient = recipient }
        fun die() { recipient?.binderDied() }

        override fun transact(code: Int, payload: ByteArray, operationTimeout: Long?): ByteArray {
            if (code == 4) actionCalls++
            failure?.let { throw it }
            if (hang) Thread.sleep(10_000)
            return if (code == 4) GuestWireCodec.encodeActionResult(ActionResult.DispatchedUnverified("sent"))
            else GuestWireCodec.encodeUnitResult(PortResult(Unit))
        }
    }
}
