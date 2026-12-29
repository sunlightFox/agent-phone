package dev.agentphone.offscreen

import dev.agentphone.bridge.*
import dev.agentphone.contracts.AppId
import java.util.concurrent.atomic.AtomicLong

/** Small platform-free ownership state machine, shared by production and JVM tests. */
class LeaseStateMachine {
    private val epochs = AtomicLong()
    var current: SessionInfo? = null; private set
    @Synchronized fun begin(appId: AppId): SessionInfo {
        check(current == null || current?.state == SessionState.CLOSED || current?.state == SessionState.FAILED) { "Single writer already active" }
        val lease = SessionLease(SessionId.create(), epochs.incrementAndGet())
        return SessionInfo(lease, appId, SessionState.STARTING, null, null).also { current = it }
    }
    @Synchronized fun ready(lease: SessionLease, windowId: String, displayId: Int) = update(lease, SessionState.READY, windowId, displayId)
    @Synchronized fun takeover(lease: SessionLease) = update(lease, SessionState.USER_TAKEOVER)
    @Synchronized fun fail(lease: SessionLease) = update(lease, SessionState.FAILED)
    @Synchronized fun close(lease: SessionLease) = update(lease, SessionState.CLOSED)
    @Synchronized fun valid(lease: SessionLease) = current?.lease == lease && current?.state == SessionState.READY
    @Synchronized fun matches(lease: SessionLease, state: SessionState) = current?.lease == lease && current?.state == state
    @Synchronized private fun update(lease: SessionLease, to: SessionState, window: String? = null, display: Int? = null) {
        val c = current ?: throw IllegalStateException("No session")
        require(c.lease == lease) { "Expired lease" }
        SessionTransitions.requireAllowed(c.state, to)
        current = c.copy(state = to, windowId = window ?: c.windowId, displayId = display ?: c.displayId)
    }
}

fun interface DisplayBackendFactory { fun create(): DisplayBackend }
fun interface GuestLaunchIntentProvider { fun intentFor(appId: AppId): android.content.Intent? }

/** Android coordinator fails closed. It never retries an offscreen launch on the default display. */
class AndroidOffscreenSessionManager(
    private val context: android.content.Context,
    private val factory: DisplayBackendFactory,
    private val intents: GuestLaunchIntentProvider,
    private val windowProbe: TargetWindowProbe,
) : OffscreenSessionManager {
    private val machine = LeaseStateMachine()
    private var backend: DisplayBackend? = null
    private val lock = Any()
    override fun open(request: OpenSessionRequest): PortResult<SessionInfo> {
        var starting: SessionInfo? = null
        var launchedDisplay: DisplayBackend? = null
        synchronized(lock) {
        if (machine.current?.state == SessionState.USER_TAKEOVER || machine.current?.state == SessionState.READY || machine.current?.state == SessionState.STARTING) return PortResult(code = ErrorCode.USER_ACTIVE, message = "One guest writer is already active")
        if (!context.packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_ACTIVITIES_ON_SECONDARY_DISPLAYS)) return PortResult(code = ErrorCode.DISPLAY_REJECTED, message = "Secondary Activity displays are unavailable")
        val target = intents.intentFor(request.appId) ?: return PortResult(code = ErrorCode.NOT_READY, message = "No guest launch adapter for appId")
        val session = machine.begin(request.appId)
        starting = session
        val display = try { factory.create() } catch (e: RuntimeException) { machine.fail(session.lease); machine.close(session.lease); return PortResult(code = ErrorCode.DISPLAY_REJECTED, message = e.message ?: "Display creation failed") }
        backend = display
        launchedDisplay = display
        display.setOnStopped { synchronized(lock) { revoke(session.lease) } }
        if (!display.launch(target)) { revoke(session.lease); return PortResult(code = ErrorCode.DISPLAY_REJECTED, message = "Offscreen Activity launch rejected") }
        }
        val session = starting ?: return PortResult(code = ErrorCode.SESSION_EXPIRED, message = "Session was revoked")
        val display = launchedDisplay ?: return PortResult(code = ErrorCode.SESSION_EXPIRED, message = "Display was released")
        val observed = try { windowProbe.awaitTargetWindow(request.appId, session.lease, display.displayId, request.timeoutMillis) } catch (_: RuntimeException) { null }
        synchronized(lock) {
            if (!machine.matches(session.lease, SessionState.STARTING) || backend !== display) return PortResult(code = ErrorCode.SESSION_EXPIRED, message = "Session was revoked or taken over while waiting")
            if (observed == null) { revoke(session.lease); return PortResult(code = ErrorCode.TIMEOUT, message = "Target window did not become ready on requested display") }
            if (observed.displayId != display.displayId) { revoke(session.lease); return PortResult(code = ErrorCode.DISPLAY_REJECTED, message = "Target Activity landed on a different display") }
            machine.ready(session.lease, observed.windowId, observed.displayId)
            return PortResult(machine.current!!)
        }
    }
    override fun status(lease: SessionLease, timeoutMillis: Long): PortResult<SessionInfo> = synchronized(lock) {
        if (timeoutMillis <= 0) return PortResult(code = ErrorCode.TIMEOUT, message = "Invalid timeout")
        val info = machine.current?.takeIf { it.lease == lease } ?: return PortResult(code = ErrorCode.SESSION_EXPIRED, message = "Lease expired")
        PortResult(info)
    }
    override fun close(lease: SessionLease, timeoutMillis: Long): PortResult<Unit> = synchronized(lock) {
        if (timeoutMillis <= 0) return PortResult(code = ErrorCode.TIMEOUT, message = "Invalid timeout")
        if (machine.current?.lease != lease) return PortResult(code = ErrorCode.SESSION_EXPIRED, message = "Lease expired")
        revoke(lease); PortResult(Unit)
    }
    fun onTransportDied(lease: SessionLease) = synchronized(lock) { revoke(lease) }
    fun onDisplayRevoked(lease: SessionLease) = synchronized(lock) { revoke(lease) }
    fun onSessionTimedOut(lease: SessionLease) = synchronized(lock) { revoke(lease) }
    fun userTookOver(lease: SessionLease) = synchronized(lock) { if (machine.matches(lease, SessionState.STARTING) || machine.valid(lease)) {
        machine.takeover(lease)
        cleanupTargets(lease)
        machine.close(lease)
    } }
    private fun revoke(lease: SessionLease) {
        val info = machine.current ?: return
        if (info.lease != lease || info.state == SessionState.CLOSED) return
        // Stop input first, detach bridge/listeners second, close the target window, then release output.
        cleanupTargets(lease)
        if (machine.current?.state == SessionState.STARTING || machine.current?.state == SessionState.READY) machine.fail(lease)
        if (machine.current?.state != SessionState.CLOSED) machine.close(lease)
    }
    private fun cleanupTargets(lease: SessionLease) {
        runCatching { windowProbe.blockInput(lease) }
        runCatching { windowProbe.detachBridge(lease) }
        runCatching { windowProbe.closeTargetWindow(lease) }
        val old = backend; backend = null
        runCatching { old?.release() }
    }
}

data class TargetWindow(val windowId: String, val displayId: Int)
interface TargetWindowProbe {
    /** Waits off the main thread, then confirms the target Activity decor display and window identity. */
    fun awaitTargetWindow(appId: AppId, lease: SessionLease, expectedDisplay: Int, timeoutMillis: Long): TargetWindow?
    fun blockInput(lease: SessionLease)
    fun detachBridge(lease: SessionLease)
    fun closeTargetWindow(lease: SessionLease)
}

/** Verifies target-window ownership after launch. There is intentionally no foreground fallback. */
object DisplayLaunchPolicy {
    fun verify(expectedDisplayId: Int, actualDisplayId: Int?): ErrorCode? =
        if (actualDisplayId == null || actualDisplayId != expectedDisplayId) ErrorCode.DISPLAY_REJECTED else null
}

enum class CleanupStep { BLOCK_INPUT, DETACH_LISTENERS, CLOSE_WINDOW, RELEASE_DISPLAY }
object CleanupPolicy {
    val requiredOrder = listOf(CleanupStep.BLOCK_INPUT, CleanupStep.DETACH_LISTENERS, CleanupStep.CLOSE_WINDOW, CleanupStep.RELEASE_DISPLAY)
    fun validate(actual: List<CleanupStep>) { require(actual == requiredOrder) { "Unsafe session cleanup order" } }
}
