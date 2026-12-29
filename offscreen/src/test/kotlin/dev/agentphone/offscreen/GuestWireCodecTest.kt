package dev.agentphone.offscreen

import dev.agentphone.bridge.*
import dev.agentphone.contracts.AppId
import org.junit.Assert.*
import org.junit.Test

class GuestWireCodecTest {
    private val lease=SessionLease(SessionId("s-1"),7)
    private val tree=TreeSnapshot(lease.sessionId,lease.epoch,"window",19,listOf(
        UiNode("root",null,UiRole.OTHER,"Root",null,"root desc","id/root",UiBounds(1,2,30,40),true,true,false,null,false,false,emptySet()),
        UiNode("edit","root",UiRole.TEXT_FIELD,"Edit",null,"secret field","id/pass",UiBounds(3,4,20,10),true,true,true,false,true,true,setOf(UiActionKind.SET_TEXT),true)
    ),true,"19:2")
    @Test fun leaseDeclarationAndFullTreeRoundTripRedactsPassword() {
        assertEquals(lease,GuestWireCodec.decodeLease(GuestWireCodec.encodeLease(lease)))
        val d=GuestWindowDeclaration(AppId("app"),lease,42,"window","pid-9")
        assertEquals(d,GuestWireCodec.decodeDeclaration(GuestWireCodec.encodeDeclaration(d)))
        val result=GuestWireCodec.decodeTreeResult(GuestWireCodec.encodeTreeResult(PortResult(tree)))
        assertEquals(tree.copy(nodes=tree.nodes.map{if(it.password)it.copy(text=null)else it}),result.value)
        assertNull(result.value!!.nodes[1].text)
    }
    @Test fun actionVariantsAndStructuredErrorsRoundTrip() {
        val actions=listOf(UiAction.Click,UiAction.Scroll(true),UiAction.Scroll(false),UiAction.SetText("hello"),UiAction.Back)
        actions.forEachIndexed { i,a ->
            val request=UiActionRequest(lease,"w",19,if(a==UiAction.Back)null else "h","op$i",a,321)
            assertEquals(request,GuestWireCodec.decodeAction(GuestWireCodec.encodeAction(request)))
        }
        val results=listOf<ActionResult>(ActionResult.Verified("changed",20),ActionResult.DispatchedUnverified("sent"),ActionResult.Rejected(ErrorCode.STALE_TREE,"old","window-2"),ActionResult.Rejected(ErrorCode.PAUSED_USER_TAKEOVER,"user owns window"),ActionResult.UnknownOutcome("maybe",ErrorCode.TRANSPORT_DIED))
        results.forEach { assertEquals(it,GuestWireCodec.decodeActionResult(GuestWireCodec.encodeActionResult(it))) }
        val error=PortResult<TreeSnapshot>(code=ErrorCode.STALE_TREE,message="changed",currentWindowId="window-2")
        assertEquals(error,GuestWireCodec.decodeTreeResult(GuestWireCodec.encodeTreeResult(error)))
        assertEquals(PortResult<Unit>(code=ErrorCode.TRANSPORT_DIED,message="gone"),GuestWireCodec.decodeUnitResult(GuestWireCodec.encodeUnitResult(PortResult(code=ErrorCode.TRANSPORT_DIED,message="gone"))))
    }
}
