package dev.agentphone.offscreen

import dev.agentphone.bridge.*
import dev.agentphone.contracts.AppId
import java.io.*

/** Versioned, explicit wire format. Password node text is erased on both encode and decode. */
object GuestWireCodec {
    private const val VERSION = 3
    private fun write(block: DataOutputStream.() -> Unit): ByteArray = ByteArrayOutputStream().use { b ->
        DataOutputStream(b).use { it.writeInt(VERSION); it.block() }; b.toByteArray()
    }
    private fun <T> read(bytes: ByteArray, block: DataInputStream.() -> T): T =
        DataInputStream(ByteArrayInputStream(bytes)).use { require(it.readInt() == VERSION); val result=it.block(); require(it.available() == 0); result }
    private fun DataOutputStream.s(v: String?) { writeBoolean(v != null); if (v != null) writeUTF(v) }
    private fun DataInputStream.s(): String? = if (readBoolean()) readUTF() else null
    private fun DataOutputStream.lease(v: SessionLease) { writeUTF(v.sessionId.value); writeLong(v.epoch) }
    private fun DataInputStream.lease() = SessionLease(SessionId(readUTF()), readLong())
    private fun DataOutputStream.node(n: UiNode) {
        writeUTF(n.handle); s(n.parentHandle); writeInt(n.role.ordinal); s(n.className); s(if (n.password) null else n.text); s(n.contentDescription); s(n.resourceId)
        writeInt(n.bounds.left); writeInt(n.bounds.top); writeInt(n.bounds.right); writeInt(n.bounds.bottom)
        writeBoolean(n.visible); writeBoolean(n.enabled); writeBoolean(n.editable); writeInt(n.checked?.let { if (it) 1 else 0 } ?: -1)
        writeBoolean(n.selected); writeBoolean(n.focused); writeInt(n.availableActions.size); n.availableActions.forEach { writeInt(it.ordinal) }; writeBoolean(n.password)
    }
    private fun DataInputStream.node(): UiNode {
        val h=readUTF(); val p=s(); val role=UiRole.entries[readInt()]; val c=s(); val t=s(); val d=s(); val r=s()
        val b=UiBounds(readInt(),readInt(),readInt(),readInt()); val vis=readBoolean(); val en=readBoolean(); val edit=readBoolean(); val checked=readInt().let { if(it<0)null else it==1 }
        val sel=readBoolean(); val foc=readBoolean(); val actions=buildSet { repeat(readInt()) { add(UiActionKind.entries[readInt()]) } }; val pass=readBoolean()
        return UiNode(h,p,role,c,if(pass)null else t,d,r,b,vis,en,edit,checked,sel,foc,actions,pass)
    }
    fun encodeWindowInfo(v: GuestWindowInfo?)=write {
        writeBoolean(v!=null)
        if(v!=null){
            writeUTF(v.declaration.appId.value);lease(v.declaration.lease);writeInt(v.declaration.displayId)
            writeUTF(v.declaration.windowId);writeUTF(v.declaration.processId);writeInt(v.appliedDisplayId)
            writeInt(v.decorDisplayId);writeBoolean(v.attached);writeUTF(v.activityClass)
            writeInt(v.decorWidth);writeInt(v.decorHeight);writeInt(v.treeNodeCount)
            writeInt(v.visibleChainNodeCount);writeBoolean(v.contentPresent);writeInt(v.contentNodeCount)
        }
    }
    fun decodeWindowInfo(b: ByteArray)=read(b){
        if(!readBoolean()) null else GuestWindowInfo(
            GuestWindowDeclaration(AppId(readUTF()),lease(),readInt(),readUTF(),readUTF()),
            readInt(),readInt(),readBoolean(),readUTF(),readInt(),readInt(),readInt(),readInt(),readBoolean(),readInt())
    }
    fun encodeLease(v: SessionLease)=write { lease(v) }
    fun decodeLease(b: ByteArray)=read(b) { lease() }
    fun encodeGone(sessionLease: SessionLease, windowId: String, processId: String)=write { lease(sessionLease); writeUTF(windowId); writeUTF(processId) }
    fun decodeGone(b: ByteArray)=read(b) { Triple(lease(), readUTF(), readUTF()) }
    fun encodeDeclaration(v: GuestWindowDeclaration)=write { writeUTF(v.appId.value); lease(v.lease); writeInt(v.displayId); writeUTF(v.windowId); writeUTF(v.processId) }
    fun decodeDeclaration(b: ByteArray)=read(b) { GuestWindowDeclaration(AppId(readUTF()),lease(),readInt(),readUTF(),readUTF()) }
    fun encodeInspect(v: InspectRequest)=write { lease(v.lease); s(v.windowId); s(v.cursor); writeInt(v.maxNodes) }
    fun decodeInspect(b: ByteArray)=read(b) { InspectRequest(lease(),s(),s(),readInt()) }
    fun encodeWait(v: WaitRequest)=write { lease(v.lease); s(v.predicate.text); s(v.predicate.resourceId); writeInt(v.predicate.role?.ordinal ?: -1); writeLong(v.timeoutMillis) }
    fun decodeWait(b: ByteArray)=read(b) { WaitRequest(lease(),NodePredicate(s(),s(),readInt().let { if(it<0)null else UiRole.entries[it] }),readLong()) }
    fun encodeAction(v: UiActionRequest)=write { lease(v.lease); writeUTF(v.windowId); writeLong(v.treeRevision); s(v.handle); writeUTF(v.operationId); when(val a=v.action) { UiAction.Click -> writeInt(0); is UiAction.Scroll -> {writeInt(1);writeBoolean(a.forward)}; is UiAction.SetText -> {writeInt(2);writeUTF(a.value)}; UiAction.Back -> writeInt(3) }; writeLong(v.timeoutMillis) }
    fun decodeAction(b: ByteArray)=read(b) { val l=lease(); val w=readUTF(); val rev=readLong(); val h=s(); val op=readUTF(); val a=when(readInt()){0->UiAction.Click;1->UiAction.Scroll(readBoolean());2->UiAction.SetText(readUTF());3->UiAction.Back;else->error("action")}; UiActionRequest(l,w,rev,h,op,a,readLong()) }
    fun encodeTreeResult(v: PortResult<TreeSnapshot>)=write { writeInt(v.code?.ordinal ?: -1); s(v.message); s(v.currentWindowId); val t=v.value; writeBoolean(t!=null); if(t!=null){writeUTF(t.sessionId.value);writeLong(t.epoch);writeUTF(t.windowId);writeLong(t.treeRevision);writeInt(t.nodes.size);t.nodes.forEach{node(it)};writeBoolean(t.truncated);s(t.continuationCursor)} }
    fun decodeTreeResult(b: ByteArray)=read(b) { val code=readInt().let{if(it<0)null else ErrorCode.entries[it]}; val msg=s(); val cur=s(); val tree=if(readBoolean()){val id=SessionId(readUTF());val e=readLong();val w=readUTF();val rev=readLong();val ns=List(readInt()){node()};TreeSnapshot(id,e,w,rev,ns,readBoolean(),s())}else null;PortResult(tree,code,msg,currentWindowId=cur) }
    fun encodeUnitResult(v: PortResult<Unit>)=write {writeInt(v.code?.ordinal ?: -1);s(v.message);s(v.currentWindowId);writeBoolean(v.isSuccess)}
    fun decodeUnitResult(b:ByteArray)=read(b){val c=readInt().let{if(it<0)null else ErrorCode.entries[it]};val m=s();val cur=s();PortResult(if(readBoolean())Unit else null,c,m,currentWindowId=cur)}
    fun encodeActionResult(v: ActionResult)=write { when(v){is ActionResult.Verified->{writeInt(0);writeUTF(v.evidence);writeLong(v.revision)};is ActionResult.DispatchedUnverified->{writeInt(1);writeUTF(v.detail)};is ActionResult.Rejected->{writeInt(2);writeInt(v.code.ordinal);writeUTF(v.detail);s(v.currentWindowId)};is ActionResult.UnknownOutcome->{writeInt(3);writeInt(v.code.ordinal);writeUTF(v.detail)} } }
    fun decodeActionResult(b:ByteArray)=read(b){when(readInt()){0->ActionResult.Verified(readUTF(),readLong());1->ActionResult.DispatchedUnverified(readUTF());2->ActionResult.Rejected(ErrorCode.entries[readInt()],readUTF(),s());3->{val c=ErrorCode.entries[readInt()];ActionResult.UnknownOutcome(readUTF(),c)};else->error("result")}}
}
