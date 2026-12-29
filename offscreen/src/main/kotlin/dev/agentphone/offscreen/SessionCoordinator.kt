package dev.agentphone.offscreen

import dev.agentphone.bridge.*
import dev.agentphone.contracts.AppId
import java.util.concurrent.atomic.AtomicLong

/** Small platform-free ownership state machine, shared by production and JVM tests. */
class LeaseStateMachine {
    private val epochs = AtomicLong()
    @Volatile var current: SessionInfo? = null; private set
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

fun interface GuestLauncher {
    fun launch(appId: AppId, lease: SessionLease, displayId: Int): PortResult<Unit>
}

/** Only for explicit, controlled probe activities. */
class IntentGuestLauncher(
    private val context: android.content.Context,
    private val intents: GuestLaunchIntentProvider,
) : GuestLauncher {
    override fun launch(appId: AppId, lease: SessionLease, displayId: Int): PortResult<Unit> {
        val intent = intents.intentFor(appId)
            ?: return PortResult(code = ErrorCode.NOT_READY, message = "No probe intent")
        if (displayId <= 0 || intent.component == null) return PortResult(code = ErrorCode.DISPLAY_REJECTED)
        return try {
            val options = android.app.ActivityOptions.makeBasic().setLaunchDisplayId(displayId)
            context.startActivity(android.content.Intent(intent).addFlags(
                android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_MULTIPLE_TASK
            ), options.toBundle())
            PortResult(Unit)
        } catch (e: RuntimeException) {
            PortResult(code = ErrorCode.DISPLAY_REJECTED, message = e.message)
        }
    }
}

data class OpenStatistics(val launchToWindowReadyMillis: Long? = null, val frames: FrameStatistics? = null)

class AndroidOffscreenSessionManager(
    private val factory: DisplayBackendFactory,
    private val launcher: GuestLauncher,
    private val windowProbe: TargetWindowProbe,
    private val supportsSecondaryDisplay: () -> Boolean = { true },
) : OffscreenSessionManager {
    private val machine = LeaseStateMachine()
    private var backend: DisplayBackend? = null
    private val lock = Any()
    private var last = OpenStatistics()

    fun currentSession(): SessionInfo? = machine.current?.takeUnless { it.state == SessionState.CLOSED }
    fun isLeaseValid(lease: SessionLease) = machine.valid(lease) && windowProbe.acceptsInput(lease)
    fun statistics(): OpenStatistics = synchronized(lock) {
        last.copy(frames = backend?.let { runCatching { it.statistics() }.getOrNull() } ?: last.frames)
    }

    override fun open(request: OpenSessionRequest): PortResult<SessionInfo> {
        val started = System.nanoTime()
        val session = synchronized(lock) {
            if (currentSession() != null) return PortResult(code = ErrorCode.USER_ACTIVE, message = "One guest writer is already active")
            last = OpenStatistics()
            machine.begin(request.appId)
        }
        val lease = session.lease
        fun failed(code: ErrorCode, message: String?): PortResult<SessionInfo> {
            revoke(lease)
            return PortResult(code = code, message = message)
        }
        fun remaining() = request.timeoutMillis - (System.nanoTime() - started) / 1_000_000
        return try {
            val target = synchronized(lock) {
                if (!machine.matches(lease, SessionState.STARTING)) return failed(ErrorCode.SESSION_EXPIRED, "Lease revoked")
                if (!supportsSecondaryDisplay()) return failed(ErrorCode.DISPLAY_REJECTED, "Secondary displays unavailable")
                val display = factory.create()
                backend = display
                val id = display.displayId
                if (id <= 0) return failed(ErrorCode.DISPLAY_REJECTED, "No private display")
                windowProbe.expectWindow(request.appId, lease)
                display.setOnStopped { revoke(lease) }
                id
            }
            if (!machine.matches(lease, SessionState.STARTING)) return failed(ErrorCode.SESSION_EXPIRED, "Display revoked")
            val launchTime = System.nanoTime()
            val launch = launcher.launch(request.appId, lease, target)
            if (!launch.isSuccess) return failed(launch.code ?: ErrorCode.NOT_READY, launch.message)
            val budget = remaining()
            if (budget <= 0) return failed(ErrorCode.TIMEOUT, "Guest launch timed out")
            val observed = windowProbe.awaitTargetWindow(request.appId, lease, target, budget)
            synchronized(lock) {
                when {
                    !machine.matches(lease, SessionState.STARTING) -> failed(ErrorCode.SESSION_EXPIRED, "Lease revoked")
                    observed == null || remaining() <= 0 -> failed(ErrorCode.TIMEOUT, "Target window did not become ready")
                    observed.displayId != target || backend?.displayId != target ->
                        failed(ErrorCode.DISPLAY_REJECTED, "Target Activity landed on a different display")
                    !windowProbe.acceptsInput(lease) ||
                        windowProbe.windowIdFor(lease)?.let { it != observed.windowId } == true ->
                        failed(ErrorCode.SESSION_EXPIRED, "Window detached or replaced")
                    else -> {
                        last = OpenStatistics((System.nanoTime() - launchTime) / 1_000_000)
                        machine.ready(lease, observed.windowId, target)
                        PortResult(requireNotNull(machine.current))
                    }
                }
            }
        } catch (e: Exception) {
            failed(ErrorCode.DISPLAY_REJECTED, e.message ?: "Offscreen launch rejected")
        }
    }

    override fun status(lease: SessionLease, timeoutMillis: Long): PortResult<SessionInfo> {
        if (timeoutMillis <= 0) return PortResult(code = ErrorCode.TIMEOUT)
        val info = currentSession()?.takeIf { it.lease == lease }
            ?: return PortResult(code = ErrorCode.SESSION_EXPIRED, message = "Lease expired")
        if (info.state == SessionState.READY && !isLeaseValid(lease)) {
            return PortResult(code = ErrorCode.SESSION_EXPIRED, message = "Guest window detached")
        }
        return PortResult(info.copy(windowId = windowProbe.windowIdFor(lease) ?: info.windowId))
    }

    override fun close(lease: SessionLease, timeoutMillis: Long): PortResult<Unit> {
        if (timeoutMillis <= 0) return PortResult(code = ErrorCode.TIMEOUT)
        if (!revoke(lease)) return PortResult(code = ErrorCode.SESSION_EXPIRED, message = "Lease expired")
        return PortResult(Unit)
    }

    fun onTransportDied(lease: SessionLease) { revoke(lease) }
    fun onDisplayRevoked(lease: SessionLease) { revoke(lease) }
    fun onSessionTimedOut(lease: SessionLease) { revoke(lease) }
    fun userTookOver(lease: SessionLease) { revoke(lease, takeover = true) }

    private fun revoke(lease: SessionLease, takeover: Boolean = false): Boolean = synchronized(lock) {
        if (!machine.matches(lease, SessionState.STARTING) && !machine.valid(lease)) return false
        // Invalidate before marshaling cleanup to the UI thread. UI reads never acquire this lock.
        if (takeover) machine.takeover(lease) else machine.fail(lease)
        runCatching { windowProbe.blockInput(lease) }
        runCatching { windowProbe.detachBridge(lease) }
        runCatching { windowProbe.closeTargetWindow(lease) }
        val old = backend
        backend = null
        last = last.copy(frames = runCatching { old?.statistics() }.getOrNull())
        runCatching { old?.release() }
        machine.close(lease)
        true
    }
}

data class TargetWindow(val windowId: String, val displayId: Int)
interface TargetWindowProbe {
    fun expectWindow(appId: AppId, lease: SessionLease) {}
    fun acceptsInput(lease: SessionLease): Boolean = true
    fun windowIdFor(lease: SessionLease): String? = null
    /** Waits off the main thread, then confirms the target Activity decor display and window identity. */
    fun awaitTargetWindow(appId: AppId, lease: SessionLease, expectedDisplay: Int, timeoutMillis: Long): TargetWindow?
    fun blockInput(lease: SessionLease)
    fun detachBridge(lease: SessionLease)
    fun closeTargetWindow(lease: SessionLease)
}

/** Verifies target-window ownership after launch. There is intentionally no foreground fallback. */
object DisplayLaunchPolicy {
    fun verify(expectedDisplayId: Int, actualDisplayId: Int?): ErrorCode? =
        if (expectedDisplayId <= 0 || actualDisplayId == null || actualDisplayId != expectedDisplayId) ErrorCode.DISPLAY_REJECTED else null
}

enum class CleanupStep { BLOCK_INPUT, DETACH_LISTENERS, CLOSE_WINDOW, RELEASE_DISPLAY }
object CleanupPolicy {
    val requiredOrder = listOf(CleanupStep.BLOCK_INPUT, CleanupStep.DETACH_LISTENERS, CleanupStep.CLOSE_WINDOW, CleanupStep.RELEASE_DISPLAY)
    fun validate(actual: List<CleanupStep>) { require(actual == requiredOrder) { "Unsafe session cleanup order" } }
}
