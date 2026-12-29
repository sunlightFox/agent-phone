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
        assertEquals(ErrorCode.STALE_TREE,endpoint.inspect(InspectRequest(lease,"w2"),100).code)
        assertEquals(0,inspected)
        assertEquals("sent",(endpoint.perform(UiActionRequest(lease,"w1",4,"h","op",UiAction.Click,200)) as ActionResult.DispatchedUnverified).detail)
        assertTrue(endpoint.gone(lease,"w1","pid").isSuccess)
        assertEquals(ErrorCode.SESSION_EXPIRED,endpoint.perform(UiActionRequest(lease,"w1",4,"h","op2",UiAction.Click,200)).let{(it as ActionResult.Rejected).code})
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
}
