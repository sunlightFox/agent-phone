package dev.agentphone.offscreen

import dev.agentphone.bridge.*
import dev.agentphone.contracts.AppId
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.TimeUnit

/** Small platform-free ownership state machine, shared by production and JVM tests. */
class LeaseStateMachine {
    private val epochs = AtomicLong()
    @Volatile var current: SessionInfo? = null; private set
    @Synchronized fun begin(appId: AppId): SessionInfo {
        check(current == null || current?.state == SessionState.CLOSED || current?.state == SessionState.FAILED) { "Single writer already active" }
        val lease = SessionLease(SessionId.create(), epochs.incrementAndGet())
        return SessionInfo(lease, appId, SessionState.STARTING, null, null).also { current = it }
    }
    @Synchronized fun displayAllocated(lease: SessionLease, displayId: Int) {
        require(displayId > 0) { "A private display is required" }
        val active = current ?: throw IllegalStateException("No session")
        require(active.lease == lease && active.state == SessionState.STARTING) { "Expired or non-starting lease" }
        current = active.copy(displayId = displayId)
    }
    @Synchronized fun ready(lease: SessionLease, windowId: String, displayId: Int) {
        require(displayId > 0 && windowId.isNotBlank()) { "Invalid guest window" }
        val active = current ?: throw IllegalStateException("No session")
        require(active.lease == lease && active.state == SessionState.STARTING) { "Expired or non-starting lease" }
        require(active.displayId == null || active.displayId == displayId) { "Guest window is on another display" }
        current = active.copy(state = SessionState.READY, windowId = windowId, displayId = displayId)
    }
    /** Atomically advances the active window while preserving the exact display lease. */
    @Synchronized fun replaceWindow(lease: SessionLease, windowId: String, displayId: Int): SessionInfo {
        require(windowId.isNotBlank() && displayId > 0) { "Invalid guest window declaration" }
        val active = current ?: throw IllegalStateException("No session")
        require(active.lease == lease && active.state == SessionState.READY) { "Expired or non-ready lease" }
        require(active.displayId == displayId) { "Successor window moved to another display" }
        return active.copy(windowId = windowId).also { current = it }
    }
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
            // Default display only. launchDisplayId to an untrusted VD
            // is SecurityException on real devices; offscreen placement
            // is the guest window redirect's job, not the launch's.
            context.startActivity(android.content.Intent(intent).addFlags(
                android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_MULTIPLE_TASK
            ))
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
) : OffscreenSessionManager, GuestBridge {
    private val machine = LeaseStateMachine()
    private var backend: DisplayBackend? = null
    @Volatile private var guestChannel: GuestUiChannel? = null
    private val lock = Any()
    private var last = OpenStatistics()

    fun currentSession(): SessionInfo? = machine.current?.takeUnless { it.state == SessionState.CLOSED }

    // Control channel forwarding: inspect/click/input execute in the
    // guest process through the attached Binder channel.
    override fun inspect(request: InspectRequest, timeoutMillis: Long): PortResult<TreeSnapshot> =
        guestChannel?.inspect(request, timeoutMillis)
            ?: PortResult(code = ErrorCode.ENGINE_UNAVAILABLE, message = "Guest control channel not attached; reopen the app")
    override fun waitFor(request: WaitRequest): PortResult<TreeSnapshot> =
        guestChannel?.waitFor(request)
            ?: PortResult(code = ErrorCode.ENGINE_UNAVAILABLE, message = "Guest control channel not attached; reopen the app")
    override fun perform(request: UiActionRequest): ActionResult =
        guestChannel?.perform(request)
            ?: ActionResult.Rejected(ErrorCode.ENGINE_UNAVAILABLE, "Guest control channel not attached; reopen the app")
    fun isLeaseValid(lease: SessionLease) = machine.valid(lease) && windowProbe.acceptsInput(lease)
    /** Connects the transport death signal after the host-side channel has been constructed. */
    fun attachGuestUiChannel(channel: GuestUiChannel) {
        guestChannel = channel
        channel.setDeathListener(GuestUiChannelDeathListener(::onTransportDied))
    }
    fun statistics(): OpenStatistics = synchronized(lock) {
        last.copy(frames = backend?.let { runCatching { it.statistics() }.getOrNull() } ?: last.frames)
    }

    override fun open(request: OpenSessionRequest): PortResult<SessionInfo> {
        val started = System.nanoTime()
        val session = synchronized(lock) {
            if (machine.current?.state !in setOf(null, SessionState.CLOSED, SessionState.FAILED)) {
                return PortResult(code = ErrorCode.USER_ACTIVE, message = "One guest writer is already active")
            }
            last = OpenStatistics()
            machine.begin(request.appId)
        }
        val lease = session.lease
        fun failed(code: ErrorCode, message: String?): PortResult<SessionInfo> {
            OffscreenDiag.log("offscreen", "stage=session_failed app=${request.appId} code=$code message=$message")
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
                machine.displayAllocated(lease, id)
                windowProbe.expectWindow(request.appId, lease, id)
                display.setOnStopped { revoke(lease) }
                id
            }
            if (!machine.matches(lease, SessionState.STARTING)) return failed(ErrorCode.SESSION_EXPIRED, "Display revoked")
            val framesBefore = backend?.statistics()?.consumed ?: 0
            OffscreenDiag.log("offscreen", "stage=launch app=${request.appId} display=$target epoch=${lease.epoch} framesBefore=$framesBefore")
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
                        // True-visibility poll: VD frames prove the
                        // redirected window is rendering offscreen.
                        val frameDeadline = System.nanoTime() +
                            minOf(2_000L, remaining().coerceAtLeast(0)) * 1_000_000L
                        var frames = backend?.statistics()?.consumed ?: framesBefore
                        while (frames <= framesBefore && System.nanoTime() < frameDeadline) {
                            Thread.sleep(50)
                            frames = backend?.statistics()?.consumed ?: frames
                        }
                        OffscreenDiag.log("offscreen", "stage=frame_check app=${request.appId}" +
                            " framesBefore=$framesBefore framesNow=$frames" +
                            if (frames > framesBefore) " ok=true" else " ok=false (window proof only)")
                        last = OpenStatistics((System.nanoTime() - launchTime) / 1_000_000)
                        machine.ready(lease, observed.windowId, target)
                        // Restore the user's screen: guest task goes
                        // behind, window stays on the VD.
                        val backgrounded = runCatching { windowProbe.backgroundGuest(lease) }.getOrDefault(false)
                        OffscreenDiag.log("offscreen", "stage=session_ready app=${request.appId}" +
                            " display=$target window=${observed.windowId} backgrounded=$backgrounded" +
                            " launchToReadyMs=${last.launchToWindowReadyMillis}")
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
        var info = machine.current?.takeIf { it.lease == lease }
            ?: return PortResult(code = ErrorCode.SESSION_EXPIRED, message = "Lease expired")
        if (info.state == SessionState.CLOSED || info.state == SessionState.FAILED || info.state == SessionState.USER_TAKEOVER) {
            return PortResult(info)
        }
        if (info.state == SessionState.READY) {
            val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis)
            var windowId: String? = null
            while (windowId == null && System.nanoTime() < deadline && machine.valid(lease)) {
                windowId = windowProbe.windowIdFor(lease)
                if (windowId == null) {
                    try { Thread.sleep(minOf(25L, TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime()).coerceAtLeast(1))) }
                    catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                        return PortResult(code = ErrorCode.TIMEOUT, message = "Interrupted while waiting for guest window")
                    }
                }
            }
            if (windowId == null || !windowProbe.acceptsInput(lease)) {
                revoke(lease, notifyGuest = false)
                return PortResult(code = ErrorCode.SESSION_EXPIRED, message = "Guest window detached without a successor")
            }
            val displayId = windowProbe.displayIdFor(lease) ?: info.displayId
            if (DisplayLaunchPolicy.verify(info.displayId ?: 0, displayId) != null) {
                revoke(lease, notifyGuest = false)
                return PortResult(code = ErrorCode.DISPLAY_REJECTED, message = "Successor window is not on the leased display")
            }
            if (windowId != info.windowId) {
                info = try { machine.replaceWindow(lease, windowId, requireNotNull(displayId)) }
                catch (_: IllegalArgumentException) {
                    revoke(lease, notifyGuest = false)
                    return PortResult(code = ErrorCode.DISPLAY_REJECTED, message = "Successor window declaration was rejected")
                }
            } else info = machine.current ?: info
        }
        return PortResult(info)
    }

    override fun close(lease: SessionLease, timeoutMillis: Long): PortResult<Unit> {
        if (timeoutMillis <= 0) return PortResult(code = ErrorCode.TIMEOUT)
        if (!revoke(lease, notifyGuest = true, timeoutMillis = timeoutMillis)) return PortResult(code = ErrorCode.SESSION_EXPIRED, message = "Lease expired")
        return PortResult(Unit)
    }

    fun onTransportDied(lease: SessionLease) { revoke(lease, notifyGuest = false) }
    fun onWindowGone(lease: SessionLease) { revoke(lease, notifyGuest = false) }
    fun onDisplayRevoked(lease: SessionLease) { revoke(lease, notifyGuest = false) }
    fun onSessionTimedOut(lease: SessionLease) { revoke(lease, notifyGuest = false) }
    fun userTookOver(lease: SessionLease) { revoke(lease, takeover = true, notifyGuest = true) }

    private fun revoke(lease: SessionLease, takeover: Boolean = false, notifyGuest: Boolean = false, timeoutMillis: Long = 1_000): Boolean = synchronized(lock) {
        if (!machine.matches(lease, SessionState.STARTING) && !machine.valid(lease)) return false
        // Invalidate before marshaling cleanup to the UI thread. UI reads never acquire this lock.
        if (takeover) machine.takeover(lease) else machine.fail(lease)
        runCatching { windowProbe.blockInput(lease) }
        if (notifyGuest) runCatching { guestChannel?.revoke(lease, timeoutMillis.coerceAtLeast(1)) }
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
    fun expectWindow(appId: AppId, lease: SessionLease, expectedDisplayId: Int) = expectWindow(appId, lease)
    fun acceptsInput(lease: SessionLease): Boolean = true
    fun windowIdFor(lease: SessionLease): String? = null
    fun displayIdFor(lease: SessionLease): Int? = null
    /** Waits off the main thread, then confirms the target Activity decor display and window identity. */
    fun awaitTargetWindow(appId: AppId, lease: SessionLease, expectedDisplay: Int, timeoutMillis: Long): TargetWindow?
    fun blockInput(lease: SessionLease)
    fun detachBridge(lease: SessionLease)
    fun closeTargetWindow(lease: SessionLease)
    /** Move the guest task behind the user's task; window stays offscreen. */
    fun backgroundGuest(lease: SessionLease): Boolean = false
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
