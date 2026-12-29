package dev.agentphone.offscreen

import dev.agentphone.bridge.*
import dev.agentphone.contracts.AppId
import org.junit.Assert.*
import org.junit.Test

class GuestEndpointTest {
    @Test fun declarationChecksLeaseAppDisplayAndProcessAndDispatchesOnlyCurrentWindow() {
        val lease=SessionLease(SessionId("session"),3); var window:String?=null; var inspected=0
        val bridge=object:GuestBridge {
            override fun inspect(request:InspectRequest,timeoutMillis:Long):PortResult<TreeSnapshot>{inspected++;return PortResult(TreeSnapshot(lease.sessionId,lease.epoch,"w1",4,emptyList(),false,null))}
            override fun waitFor(request:WaitRequest)=PortResult<TreeSnapshot>(code=ErrorCode.TIMEOUT)
            override fun perform(request:UiActionRequest)=ActionResult.DispatchedUnverified("sent")
        }
        val endpoint=GuestEndpoint(AppId("app"),lease,44,"pid",bridge,{window},{it==lease})
        fun declaration(app:AppId=AppId("app"),l:SessionLease=lease,display:Int=44,id:String="w1",pid:String="pid")=GuestWindowDeclaration(app,l,display,id,pid)
        assertEquals(ErrorCode.SESSION_EXPIRED,endpoint.declare(declaration(app=AppId("other"))).code)
        assertEquals(ErrorCode.DISPLAY_REJECTED,endpoint.declare(declaration(display=0)).code)
        assertEquals(ErrorCode.NOT_READY,endpoint.declare(declaration(pid="other")).code)
        window="w1"; assertTrue(endpoint.declare(declaration()).isSuccess)
        assertEquals(ErrorCode.SESSION_EXPIRED,endpoint.inspect(InspectRequest(SessionLease(SessionId("old"),2)),100).code)
        // Cursor-less read with a predecessor windowId follows onto the
        // successor window and returns its tree.
        val followed=endpoint.inspect(InspectRequest(lease,"w2"),100)
        assertTrue(followed.isSuccess); assertEquals("w1",followed.value!!.windowId)
        assertEquals(1,inspected)
        // Paginated read cannot follow: STALE_TREE carries currentWindowId.
        val stale=endpoint.inspect(InspectRequest(lease,"w2",cursor="4:1"),100)
        assertEquals(ErrorCode.STALE_TREE,stale.code); assertEquals("w1",stale.currentWindowId)
        // Stale action never dispatches and carries currentWindowId.
        val rejected=endpoint.perform(UiActionRequest(lease,"w2",4,"h","op-stale",UiAction.Click,200)) as ActionResult.Rejected
        assertEquals(ErrorCode.STALE_TREE,rejected.code); assertEquals("w1",rejected.currentWindowId)
        assertEquals("sent",(endpoint.perform(UiActionRequest(lease,"w1",4,"h","op",UiAction.Click,200)) as ActionResult.DispatchedUnverified).detail)
        assertTrue(endpoint.gone(lease,"w1","pid").isSuccess)
        // Window gone but lease alive: transition (NOT_READY), not expiry.
        assertEquals(ErrorCode.NOT_READY,endpoint.perform(UiActionRequest(lease,"w1",4,"h","op2",UiAction.Click,200)).let{(it as ActionResult.Rejected).code})
    }
    @Test fun guestDispatchTimeoutIsBoundedAndUnknownActionIsNotVerified() {
        val lease=SessionLease(SessionId("session"),1); val bridge=object:GuestBridge {
            override fun inspect(request:InspectRequest,timeoutMillis:Long):PortResult<TreeSnapshot>{Thread.sleep(500);return PortResult(code=ErrorCode.TIMEOUT)}
            override fun waitFor(request:WaitRequest)=PortResult<TreeSnapshot>(code=ErrorCode.TIMEOUT)
            override fun perform(request:UiActionRequest):ActionResult{Thread.sleep(500);return ActionResult.Verified("late",2)}
        }
        val endpoint=GuestEndpoint(AppId("app"),lease,9,"p",bridge,{"w"},{true})
        assertTrue(endpoint.declare(GuestWindowDeclaration(AppId("app"),lease,9,"w","p")).isSuccess)
        val start=System.nanoTime()
        val result=endpoint.perform(UiActionRequest(lease,"w",1,"h","once",UiAction.Click,30))
        assertTrue((System.nanoTime()-start)/1_000_000<300)
        assertTrue(result is ActionResult.UnknownOutcome)
        assertEquals(ErrorCode.TIMEOUT,endpoint.inspect(InspectRequest(lease),20).code)
    }
    @Test fun windowTransitionIsNotReadyNotExpired() {
        val lease=SessionLease(SessionId("session"),1); var window:String?="w1"
        val bridge=object:GuestBridge {
            override fun inspect(request:InspectRequest,timeoutMillis:Long)=PortResult(TreeSnapshot(lease.sessionId,lease.epoch,"w1",1,emptyList(),false,null))
            override fun waitFor(request:WaitRequest)=PortResult<TreeSnapshot>(code=ErrorCode.TIMEOUT)
            override fun perform(request:UiActionRequest)=ActionResult.DispatchedUnverified("sent")
        }
        val endpoint=GuestEndpoint(AppId("app"),lease,9,"p",bridge,{window},{it==lease})
        assertTrue(endpoint.declare(GuestWindowDeclaration(AppId("app"),lease,9,"w1","p")).isSuccess)
        window=null // Splash destroyed, Main not yet resumed
        assertEquals(ErrorCode.NOT_READY,endpoint.inspect(InspectRequest(lease,"w1"),100).code)
        assertEquals(ErrorCode.NOT_READY,(endpoint.perform(UiActionRequest(lease,"w1",1,"h","op",UiAction.Click,100)) as ActionResult.Rejected).code)
    }

    @Test fun revokeClearsWindowAndNotifiesLeaseScopedAppliedStateCleanup() {
        val lease = SessionLease(SessionId("session"), 12)
        val revoked = mutableListOf<SessionLease>()
        val bridge = object : GuestBridge {
            override fun inspect(request: InspectRequest, timeoutMillis: Long) = PortResult<TreeSnapshot>(code = ErrorCode.NOT_READY)
            override fun waitFor(request: WaitRequest) = PortResult<TreeSnapshot>(code = ErrorCode.NOT_READY)
            override fun perform(request: UiActionRequest) = ActionResult.Rejected(ErrorCode.NOT_READY, "transition")
        }
        val endpoint = GuestEndpoint(AppId("app"), lease, 39, "guest:1", bridge,
            { "window" }, { it == lease }, onRevoke = { revoked += it })
        assertTrue(endpoint.declare(GuestWindowDeclaration(AppId("app"), lease, 39, "window", "guest:1")).isSuccess)
        assertTrue(endpoint.revoke(lease).isSuccess)
        assertEquals(listOf(lease), revoked)
        assertEquals(ErrorCode.SESSION_EXPIRED,
            endpoint.revoke(SessionLease(SessionId("older"), 11)).code)
        assertEquals(listOf(lease), revoked)
        assertEquals(ErrorCode.NOT_READY,
            (endpoint.perform(UiActionRequest(lease, "window", 0, null, "after-revoke", UiAction.Back, 100)) as ActionResult.Rejected).code)
    }
}
