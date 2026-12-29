package dev.agentphone.offscreen

import android.app.Service
import android.content.*
import android.os.*
import dev.agentphone.bridge.*
import dev.agentphone.contracts.AppId
import java.util.concurrent.*
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

private const val DESCRIPTOR = "dev.agentphone.offscreen.GuestUi"
private const val DECLARE=1; private const val INSPECT=2; private const val WAIT=3; private const val PERFORM=4; private const val GONE=5; private const val REVOKE=6; private const val WINDOW_INFO=7
private val rpcExecutor=Executors.newCachedThreadPool { r -> Thread(r,"guest-ui-binder-rpc").apply{isDaemon=true} }

/** Small boundary around Binder operations so host failure behavior can be tested without a device. */
internal interface GuestBinderTransport {
    @Throws(RemoteException::class) fun linkToDeath(recipient: IBinder.DeathRecipient)
    @Throws(RemoteException::class) fun transact(code: Int, payload: ByteArray, operationTimeout: Long? = null): ByteArray
}

private class PlatformGuestBinderTransport(private val binder: IBinder) : GuestBinderTransport {
    override fun linkToDeath(recipient: IBinder.DeathRecipient) = binder.linkToDeath(recipient, 0)
    override fun transact(code: Int, payload: ByteArray, operationTimeout: Long?): ByteArray {
        val data=Parcel.obtain(); val reply=Parcel.obtain()
        try {
            data.writeInterfaceToken(DESCRIPTOR); data.writeByteArray(payload); operationTimeout?.let { data.writeLong(it) }
            if(!binder.transact(code,data,reply,0)) throw RemoteException("Unknown transaction")
            reply.readException()
            return reply.createByteArray() ?: throw RemoteException("Empty reply")
        } finally { data.recycle(); reply.recycle() }
    }
}

/** The guest process registers this dispatcher after it has a lease and an Activity-backed bridge. */
class GuestEndpoint(
    private val appId: AppId,
    val lease: SessionLease,
    private val displayId: Int,
    private val processId: String,
    private val guest: GuestBridge,
    private val activeWindow: () -> String?,
    private val isLeaseValid: (SessionLease) -> Boolean,
    private val infoProvider: () -> GuestWindowInfo? = { null },
) {
    fun windowInfo(): GuestWindowInfo? = infoProvider()?.takeIf { it.declaration.lease == lease }
    private val lock=Any(); private var window: String?=null
    fun declare(d: GuestWindowDeclaration): PortResult<Unit> = synchronized(lock) {
        if(!isLeaseValid(lease)||d.lease!=lease) return PortResult(code=ErrorCode.SESSION_EXPIRED,message="Lease expired")
        if(d.appId!=appId) return PortResult(code=ErrorCode.SESSION_EXPIRED,message="App mismatch")
        if(d.displayId<=0||d.displayId!=displayId) return PortResult(code=ErrorCode.DISPLAY_REJECTED,message="Display mismatch")
        if(d.windowId.isBlank()||d.processId.isBlank()||d.processId!=processId) return PortResult(code=ErrorCode.NOT_READY,message="Process identity mismatch")
        window=d.windowId; PortResult(Unit)
    }
    fun inspect(r:InspectRequest,t:Long):PortResult<TreeSnapshot> = when { !isLeaseValid(r.lease)||r.lease!=lease||currentWindow()==null->PortResult(code=ErrorCode.SESSION_EXPIRED,message="Lease/window expired"); r.windowId!=null&&r.windowId!=currentWindow()->PortResult(code=ErrorCode.STALE_TREE,message="Window changed; read current tree"); else->try{checkTree(r.lease,r.windowId,bounded(t){guest.inspect(r,t)})}catch(_:TimeoutException){PortResult(code=ErrorCode.TIMEOUT,message="Guest inspect timed out")}catch(e:Exception){PortResult(code=ErrorCode.UNSUPPORTED_SEMANTICS,message=e.message?:"Guest inspect failed")} }
    fun waitFor(r:WaitRequest):PortResult<TreeSnapshot> = if(!valid(r.lease,null)) PortResult(code=ErrorCode.SESSION_EXPIRED,message="Lease/window expired") else try{checkTree(r.lease,null,bounded(r.timeoutMillis){guest.waitFor(r)})}catch(_:TimeoutException){PortResult(code=ErrorCode.TIMEOUT,message="Guest wait timed out")}catch(e:Exception){PortResult(code=ErrorCode.UNSUPPORTED_SEMANTICS,message=e.message?:"Guest wait failed")}
    fun perform(r:UiActionRequest):ActionResult {
        if(!isLeaseValid(r.lease)||r.lease!=lease) return ActionResult.Rejected(ErrorCode.SESSION_EXPIRED,"Lease expired")
        if(currentWindow()==null) return ActionResult.Rejected(ErrorCode.SESSION_EXPIRED,"Window expired")
        if(!valid(r.lease,r.windowId)) return ActionResult.Rejected(ErrorCode.STALE_TREE,"Window changed")
        val future=rpcExecutor.submit<ActionResult>{guest.perform(r)}
        return try { future.get(r.timeoutMillis,TimeUnit.MILLISECONDS) }
        catch(_:TimeoutException){future.cancel(true);ActionResult.UnknownOutcome("Guest dispatch timed out; do not replay",ErrorCode.UNKNOWN_OUTCOME)}
        catch(_:Exception){ActionResult.UnknownOutcome("Guest dispatch failed; outcome unknown",ErrorCode.TRANSPORT_DIED)}
    }
    fun gone(l:SessionLease,id:String,proc:String):PortResult<Unit> = synchronized(lock) {
        if(l!=lease||window!=id||proc!=processId) return PortResult(code=ErrorCode.STALE_TREE,message="Window/process mismatch")
        window=null; PortResult(Unit)
    }
    fun revoke(l:SessionLease):PortResult<Unit> = synchronized(lock) { if(l!=lease) PortResult(code=ErrorCode.SESSION_EXPIRED) else {window=null;PortResult(Unit)} }
    private fun currentWindow()=synchronized(lock){window?.takeIf { activeWindow()==it }}
    private fun valid(l:SessionLease,w:String?)=isLeaseValid(l)&&l==lease&&currentWindow()!=null&&(w==null||w==currentWindow())
    private fun checkTree(l:SessionLease,requested:String?,result:PortResult<TreeSnapshot>):PortResult<TreeSnapshot> {
        val tree=result.value?:return result
        if(tree.sessionId!=l.sessionId||tree.epoch!=l.epoch)return PortResult(code=ErrorCode.SESSION_EXPIRED,message="Snapshot lease mismatch")
        if(tree.windowId!=currentWindow()||(requested!=null&&tree.windowId!=requested))return PortResult(code=ErrorCode.STALE_TREE,message="Snapshot window mismatch")
        return result
    }
    private fun <T> bounded(t:Long,block:()->T):T { if(t<=0) throw TimeoutException(); val f=rpcExecutor.submit<T>(block); return try{f.get(t,TimeUnit.MILLISECONDS)}catch(e:Exception){f.cancel(true);throw e} }
}

/** Service is declared by the offscreen library and lives in whichever process hosts it. */
class GuestUiBinderService : Service() {
    override fun onBind(intent:Intent?):IBinder? = GuestBinder { registered }
    companion object { @Volatile private var registered:GuestEndpoint?=null
        fun register(endpoint:GuestEndpoint){registered=endpoint}
        fun unregister(lease:SessionLease){if(registered?.lease==lease) registered=null}
    }
}

internal class GuestBinder(private val endpoint:()->GuestEndpoint?):Binder() {
    override fun onTransact(code:Int,data:Parcel,reply:Parcel?,flags:Int):Boolean {
        reply ?: return false
        if(code==INTERFACE_TRANSACTION){reply.writeString(DESCRIPTOR);return true}
        data.enforceInterface(DESCRIPTOR); val e=endpoint() ?: return false
        val bytes=data.createByteArray() ?: byteArrayOf(); val out=when(code){
            DECLARE->GuestWireCodec.encodeUnitResult(e.declare(GuestWireCodec.decodeDeclaration(bytes)))
            INSPECT->{val r=GuestWireCodec.decodeInspect(bytes);GuestWireCodec.encodeTreeResult(e.inspect(r,data.readLong()))}
            WAIT->{val r=GuestWireCodec.decodeWait(bytes);GuestWireCodec.encodeTreeResult(e.waitFor(r))}
            PERFORM->GuestWireCodec.encodeActionResult(e.perform(GuestWireCodec.decodeAction(bytes)))
            GONE->{val (l,id,proc)=GuestWireCodec.decodeGone(bytes);GuestWireCodec.encodeUnitResult(e.gone(l,id,proc))}
            REVOKE->GuestWireCodec.encodeUnitResult(e.revoke(GuestWireCodec.decodeLease(bytes)))
            WINDOW_INFO->GuestWireCodec.encodeWindowInfo(e.windowInfo())
            else->return false }
        reply.writeNoException();reply.writeByteArray(out);return true
    }
}

/** Host adapter. Pass the connected Binder from a bindService connection. Calls execute off-thread and are deadline bounded. */
class BinderGuestUiChannel internal constructor(private val transport:GuestBinderTransport, private val session:()->SessionInfo?, private val onTransportDied:(SessionLease)->Unit={}) : GuestUiChannel {
    constructor(binder:IBinder, session:()->SessionInfo?, onTransportDied:(SessionLease)->Unit={}) : this(PlatformGuestBinderTransport(binder),session,onTransportDied)
    private val dead=AtomicBoolean(false); private val deathSent=AtomicBoolean(false); private val lastLease=AtomicReference<SessionLease?>(null); @Volatile private var listener:GuestUiChannelDeathListener?=null
    private val actions=LinkedHashMap<Pair<SessionLease,String>,ActionResult>(); private val windows=mutableMapOf<SessionLease,String>()
    init { try { transport.linkToDeath { lastLease.get()?.let(::died) ?: dead.set(true) } } catch(_:RemoteException){dead.set(true)} }
    override fun setDeathListener(listener:GuestUiChannelDeathListener?){this.listener=listener}
    override fun declareWindow(declaration:GuestWindowDeclaration):PortResult<Unit> {
        val result=unit(declaration.lease,DECLARE,GuestWireCodec.encodeDeclaration(declaration),1000)
        if(result.isSuccess) synchronized(windows){windows[declaration.lease]=declaration.windowId}
        return result
    }
    override fun windowGone(lease:SessionLease,windowId:String,processId:String):PortResult<Unit> {
        return try {GuestWireCodec.decodeUnitResult(rpc(lease,GONE,GuestWireCodec.encodeGone(lease,windowId,processId),1000)).also{if(it.isSuccess)synchronized(windows){windows.remove(lease)}}}catch(e:Exception){died(lease);PortResult(code=ErrorCode.TRANSPORT_DIED,message=e.message)}
    }
    override fun revoke(lease:SessionLease,timeoutMillis:Long)=unit(lease,REVOKE,GuestWireCodec.encodeLease(lease),timeoutMillis)
    /** Valid during STARTING too: host polls this for window readiness. */
    fun queryWindowInfo(lease:SessionLease,timeoutMillis:Long):GuestWindowInfo? =
        try { GuestWireCodec.decodeWindowInfo(rpc(lease,WINDOW_INFO,GuestWireCodec.encodeLease(lease),timeoutMillis)) }
        catch(e:Exception){ if(e !is TimeoutException) died(lease); null }
    override fun inspect(request:InspectRequest,timeoutMillis:Long):PortResult<TreeSnapshot> { if(!ready(request.lease))return PortResult(code=ErrorCode.SESSION_EXPIRED);if(request.windowId!=null&&synchronized(windows){windows[request.lease]!=request.windowId})return PortResult(code=ErrorCode.STALE_TREE,message="Window changed; read current tree");return try{validateTree(request.lease,request.windowId,GuestWireCodec.decodeTreeResult(rpc(request.lease,INSPECT,GuestWireCodec.encodeInspect(request),timeoutMillis,timeoutMillis)))}catch(e:TimeoutException){PortResult(code=ErrorCode.TIMEOUT,message="Binder inspect timed out")}catch(e:Exception){died(request.lease);PortResult(code=ErrorCode.TRANSPORT_DIED,message=e.message)} }
    override fun waitFor(request:WaitRequest):PortResult<TreeSnapshot> {
        if(!ready(request.lease)) return PortResult(code=ErrorCode.SESSION_EXPIRED)
        return try { validateTree(request.lease,null,GuestWireCodec.decodeTreeResult(rpc(request.lease,WAIT,GuestWireCodec.encodeWait(request),request.timeoutMillis))) }
        catch(e:TimeoutException){PortResult(code=ErrorCode.TIMEOUT)}
        catch(e:Exception){died(request.lease);PortResult(code=ErrorCode.TRANSPORT_DIED,message=e.message)}
    }
    override fun perform(request:UiActionRequest):ActionResult {
        if(!ready(request.lease))return ActionResult.Rejected(ErrorCode.SESSION_EXPIRED,"Lease expired")
        if(synchronized(windows){windows[request.lease]!=request.windowId})return ActionResult.Rejected(ErrorCode.STALE_TREE,"Window changed")
        synchronized(actions){actions[request.lease to request.operationId]?.let{return it}}
        val out=try{GuestWireCodec.decodeActionResult(rpc(request.lease,PERFORM,GuestWireCodec.encodeAction(request),request.timeoutMillis))}
            catch(_:TimeoutException){ActionResult.UnknownOutcome("Binder action timed out; do not replay")}
            catch(e:Exception){died(request.lease);ActionResult.UnknownOutcome("Binder died; do not replay",ErrorCode.TRANSPORT_DIED)}
        synchronized(actions){actions[request.lease to request.operationId]=out;while(actions.size>512)actions.remove(actions.entries.first().key)}
        return out
    }
    private fun ready(l:SessionLease):Boolean {lastLease.set(l);return !dead.get()&&session()?.let{it.lease==l&&it.state==SessionState.READY}==true}
    private fun validateTree(l:SessionLease,w:String?,r:PortResult<TreeSnapshot>):PortResult<TreeSnapshot>{val tree=r.value?:return r;if(tree.sessionId!=l.sessionId||tree.epoch!=l.epoch)return PortResult(code=ErrorCode.SESSION_EXPIRED,message="Snapshot lease mismatch");if(w!=null&&tree.windowId!=w)return PortResult(code=ErrorCode.STALE_TREE,message="Snapshot window mismatch");return r}
    private fun unit(l:SessionLease,c:Int,b:ByteArray,t:Long):PortResult<Unit> = try{GuestWireCodec.decodeUnitResult(rpc(l,c,b,t))}catch(e:Exception){if(e !is TimeoutException)died(l);PortResult(code=if(e is TimeoutException)ErrorCode.TIMEOUT else ErrorCode.TRANSPORT_DIED,message=e.message)}
    private fun rpc(l:SessionLease,c:Int,b:ByteArray,t:Long,operationTimeout:Long?=null):ByteArray {lastLease.set(l);if(t<=0)throw TimeoutException();if(dead.get())throw DeadObjectException();val f=rpcExecutor.submit<ByteArray>{transport.transact(c,b,operationTimeout)};return try{f.get(t,TimeUnit.MILLISECONDS)}catch(e:ExecutionException){throw (e.cause?:e)}catch(e:TimeoutException){f.cancel(true);throw e} }
    private fun died(l:SessionLease){dead.set(true);if(deathSent.compareAndSet(false,true)){onTransportDied(l);listener?.onTransportDied(l)}}
}

/** Convenience binding owner for host app assembly. Keeps service lifetime explicit. */
class BinderGuestUiConnector(
    private val context:Context,
    private val session:()->SessionInfo?,
    private val onTransportDied:(SessionLease)->Unit,
    private val onConnected:(BinderGuestUiChannel)->Unit,
) {
    private var bound=false
    private val connection=object:ServiceConnection {
        override fun onServiceConnected(name:ComponentName,service:IBinder) {
            onConnected(BinderGuestUiChannel(service,session))
        }
        override fun onServiceDisconnected(name:ComponentName) { session()?.lease?.let(onTransportDied) }
        override fun onBindingDied(name:ComponentName) { session()?.lease?.let(onTransportDied); disconnect() }
        override fun onNullBinding(name:ComponentName) { session()?.lease?.let(onTransportDied); disconnect() }
    }
    @Synchronized fun connect():Boolean {
        if(bound)return true
        bound=context.bindService(Intent(context,GuestUiBinderService::class.java),connection,Context.BIND_AUTO_CREATE)
        return bound
    }
    @Synchronized fun disconnect() { if(bound){bound=false;context.unbindService(connection)} }
}
