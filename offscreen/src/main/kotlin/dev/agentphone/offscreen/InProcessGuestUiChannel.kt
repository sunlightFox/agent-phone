package dev.agentphone.offscreen

import android.app.Activity
import dev.agentphone.bridge.*
import java.util.UUID
import java.util.concurrent.TimeoutException

/**
 * Same-process implementation of the transport-neutral guest IPC contract. Production engine
 * processes can implement the same port over Binder or another bounded RPC transport.
 */
class InProcessGuestUiChannel(
    private val windows: ActivityWindowRegistry,
    private val guest: GuestBridge,
    private val session: () -> SessionInfo?,
    private val onTransportDied: (SessionLease) -> Unit = {},
    private val processIdentity: () -> String = { android.os.Process.myPid().toString() },
) : GuestUiChannel {
    private val declarations = mutableMapOf<SessionLease, GuestWindowDeclaration>()
    private val actionResults = LinkedHashMap<Pair<SessionLease, String>, ActionResult>(16, .75f, true)
    @Volatile private var deathListener: GuestUiChannelDeathListener? = null

    /** Registers a local Activity and then emits the same declaration used by a remote guest. */
    fun registerActivity(activity: Activity, appId: dev.agentphone.contracts.AppId, lease: SessionLease): PortResult<GuestWindowDeclaration> {
        val active = session()?.takeIf { it.lease == lease && it.appId == appId }
            ?: return PortResult(code = ErrorCode.SESSION_EXPIRED, message = "Lease expired")
        val display = active.displayId ?: return PortResult(code = ErrorCode.NOT_READY, message = "Display lease is not allocated")
        if (display <= 0) return PortResult(code = ErrorCode.DISPLAY_REJECTED, message = "Invalid private display")
        val actualDisplay = activity.window?.decorView?.display?.displayId
        if (actualDisplay != display) return PortResult(code = ErrorCode.DISPLAY_REJECTED, message = "Guest Activity is on another display")
        val declaration = GuestWindowDeclaration(appId, lease, display, UUID.randomUUID().toString(), processIdentity())
        val registered = windows.registerDeclaration(declaration, activity)
        if (!registered.isSuccess) return PortResult(code = registered.code, message = registered.message)
        val announced = declareWindow(declaration)
        if (!announced.isSuccess) windows.unregisterWindow(lease, declaration.windowId)
        return if (announced.isSuccess) PortResult(declaration) else PortResult(code = announced.code, message = announced.message)
    }

    override fun declareWindow(declaration: GuestWindowDeclaration): PortResult<Unit> {
        val active = session()?.takeIf { it.lease == declaration.lease }
            ?: return PortResult(code = ErrorCode.SESSION_EXPIRED, message = "Lease expired")
        if (active.appId != declaration.appId) return PortResult(code = ErrorCode.SESSION_EXPIRED, message = "App does not match lease")
        if (declaration.windowId.isBlank() || declaration.processId.isBlank()) {
            return PortResult(code = ErrorCode.NOT_READY, message = "Window ID and process identity are required")
        }
        val expectedDisplay = active.displayId
        if (declaration.displayId <= 0 || expectedDisplay == null || declaration.displayId != expectedDisplay) {
            return PortResult(code = ErrorCode.DISPLAY_REJECTED, message = "Window display does not match lease")
        }
        if (windows.windowIdFor(declaration.lease) != declaration.windowId ||
            windows.displayIdFor(declaration.lease) != declaration.displayId) {
            return PortResult(code = ErrorCode.NOT_READY, message = "Window declaration is not registered in the local adapter")
        }
        synchronized(declarations) { declarations[declaration.lease] = declaration }
        return PortResult(Unit)
    }

    override fun windowGone(lease: SessionLease, windowId: String, processId: String): PortResult<Unit> {
        val current = synchronized(declarations) { declarations[lease] }
            ?: return PortResult(code = ErrorCode.SESSION_EXPIRED, message = "Window lease expired")
        if (current.windowId != windowId || current.processId != processId) {
            return PortResult(code = ErrorCode.STALE_TREE, message = "Window declaration has been replaced; currentWindowId=${current.windowId}", currentWindowId = current.windowId)
        }
        windows.unregisterWindow(lease, windowId)
        synchronized(declarations) { if (declarations[lease] == current) declarations.remove(lease) }
        // A window without a successor is no longer a usable guest session. The host callback
        // normally revokes the lease immediately. A later session_status call remains a guard.
        runCatching { onTransportDied(lease) }
        return PortResult(Unit)
    }

    override fun revoke(lease: SessionLease, timeoutMillis: Long): PortResult<Unit> {
        if (timeoutMillis <= 0) return PortResult(code = ErrorCode.TIMEOUT)
        synchronized(declarations) { declarations.remove(lease) }
        // Keep the local Activity binding until SessionCoordinator's ordered cleanup reaches
        // closeTargetWindow. Removing it here would make that close a no-op.
        return PortResult(Unit)
    }

    override fun setDeathListener(listener: GuestUiChannelDeathListener?) { deathListener = listener }

    override fun inspect(request: InspectRequest, timeoutMillis: Long): PortResult<TreeSnapshot> {
        if (timeoutMillis <= 0) return PortResult(code = ErrorCode.TIMEOUT)
        if (!activeReady(request.lease)) return PortResult(code = ErrorCode.SESSION_EXPIRED, message = "Lease expired")
        val result = try { guest.inspect(request, timeoutMillis) }
        catch (_: TimeoutException) { return PortResult(code = ErrorCode.TIMEOUT, message = "Guest snapshot timed out") }
        catch (_: Exception) { return transportDied(request.lease) }
        return if (result.code == ErrorCode.TRANSPORT_DIED || result.sourceCode == ErrorCode.TRANSPORT_DIED.name) {
            transportDied(request.lease)
        } else result
    }

    override fun waitFor(request: WaitRequest): PortResult<TreeSnapshot> {
        if (!activeReady(request.lease)) return PortResult(code = ErrorCode.SESSION_EXPIRED, message = "Lease expired")
        val result = try { guest.waitFor(request) }
        catch (_: TimeoutException) { return PortResult(code = ErrorCode.TIMEOUT, message = "Guest wait timed out") }
        catch (_: Exception) { return transportDied(request.lease) }
        return if (result.code == ErrorCode.TRANSPORT_DIED || result.sourceCode == ErrorCode.TRANSPORT_DIED.name) {
            transportDied(request.lease)
        } else result
    }

    override fun perform(request: UiActionRequest): ActionResult {
        if (!activeReady(request.lease)) return ActionResult.Rejected(ErrorCode.SESSION_EXPIRED, "Lease expired")
        synchronized(actionResults) {
            actionResults[request.lease to request.operationId]?.let { return it }
        }
        val result = try { guest.perform(request) }
        catch (_: TimeoutException) { ActionResult.UnknownOutcome("Guest action timed out; do not replay operation") }
        catch (_: Exception) { actionTransportDied(request.lease) }
        val outcome = when {
            result is ActionResult.Rejected && result.code == ErrorCode.TRANSPORT_DIED -> actionTransportDied(request.lease)
            result is ActionResult.UnknownOutcome && result.code == ErrorCode.TRANSPORT_DIED -> actionTransportDied(request.lease)
            else -> result
        }
        synchronized(actionResults) {
            actionResults[request.lease to request.operationId] = outcome
            while (actionResults.size > 512) actionResults.remove(actionResults.entries.first().key)
        }
        return outcome
    }

    private fun activeReady(lease: SessionLease) = session()?.let { it.lease == lease && it.state == SessionState.READY } == true

    private fun transportDied(lease: SessionLease): PortResult<TreeSnapshot> {
        died(lease)
        return PortResult(code = ErrorCode.TRANSPORT_DIED, message = "Guest IPC transport died; session invalidated")
    }

    private fun actionTransportDied(lease: SessionLease): ActionResult.UnknownOutcome {
        died(lease)
        return ActionResult.UnknownOutcome("Guest IPC transport died after dispatch may have started; do not replay", ErrorCode.TRANSPORT_DIED)
    }

    private fun died(lease: SessionLease) {
        runCatching { onTransportDied(lease) }
        runCatching { deathListener?.onTransportDied(lease) }
    }
}
