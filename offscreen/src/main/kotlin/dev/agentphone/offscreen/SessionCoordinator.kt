package dev.agentphone.offscreen

import dev.agentphone.bridge.*
import dev.agentphone.contracts.AppId
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.TimeUnit
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture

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
        require(active.lease == lease && active.state in setOf(SessionState.STARTING, SessionState.PAUSED_USER_TAKEOVER)) { "Expired or non-starting lease" }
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
    @Synchronized fun pauseForTakeover(lease: SessionLease) = update(lease, SessionState.PAUSED_USER_TAKEOVER)
    @Synchronized fun resume(lease: SessionLease, windowId: String, displayId: Int): SessionInfo {
        require(windowId.isNotBlank() && displayId > 0) { "Invalid guest window declaration" }
        val active = current ?: throw IllegalStateException("No session")
        require(active.lease == lease && active.state == SessionState.PAUSED_USER_TAKEOVER) { "Expired or non-paused lease" }
        require(active.displayId == displayId) { "Successor window moved to another display" }
        return active.copy(state = SessionState.READY, windowId = windowId).also { current = it }
    }
    @Synchronized fun rememberPausedWindow(lease: SessionLease, windowId: String, displayId: Int) {
        require(windowId.isNotBlank() && displayId > 0) { "Invalid guest window declaration" }
        val active = current ?: throw IllegalStateException("No session")
        require(active.lease == lease && active.state == SessionState.PAUSED_USER_TAKEOVER) { "Expired or non-paused lease" }
        require(active.displayId == displayId) { "Guest window moved to another display" }
        current = active.copy(windowId = windowId)
    }
    @Synchronized fun fail(lease: SessionLease) = update(lease, SessionState.FAILED)
    @Synchronized fun close(lease: SessionLease) = update(lease, SessionState.CLOSED)
    @Synchronized fun valid(lease: SessionLease) = current?.lease == lease && current?.state == SessionState.READY
    @Synchronized fun owns(lease: SessionLease) = current?.let {
        it.lease == lease && it.state in setOf(SessionState.STARTING, SessionState.READY, SessionState.PAUSED_USER_TAKEOVER)
    } == true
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
    private val takeoverMonitorExecutor = Executors.newSingleThreadScheduledExecutor { task ->
        Thread(task, "offscreen-takeover-monitor").apply { isDaemon = true }
    }
    private var takeoverMonitor: ScheduledFuture<*>? = null
    @Volatile private var pausedAtNanos = 0L
    private val resumeInProgress = java.util.concurrent.atomic.AtomicBoolean(false)
    @Volatile private var resumeRequestedLease: SessionLease? = null
    @Volatile private var resumeMisses = 0
    @Volatile private var resumeStartedNanos = 0L

    fun currentSession(): SessionInfo? = machine.current?.takeUnless { it.state == SessionState.CLOSED }

    // Control channel forwarding: inspect/click/input execute in the
    // guest process through the attached Binder channel.
    override fun inspect(request: InspectRequest, timeoutMillis: Long): PortResult<TreeSnapshot> {
        val gate = prepareGuestOperation(request.lease, timeoutMillis)
        if (gate != null) return PortResult(code = gate, message = gateMessage(gate))
        val result = guestChannel?.inspect(request, timeoutMillis)
            ?: return PortResult(code = ErrorCode.ENGINE_UNAVAILABLE, message = "Guest control channel not attached; reopen the app")
        syncWindow(request.lease, result.value?.windowId ?: result.currentWindowId, "inspect")
        return if (result.code == ErrorCode.SESSION_EXPIRED && interruptedByTakeover(request.lease))
            PortResult(code = ErrorCode.PAUSED_USER_TAKEOVER, message = gateMessage(ErrorCode.PAUSED_USER_TAKEOVER))
        else result
    }
    override fun waitFor(request: WaitRequest): PortResult<TreeSnapshot> {
        val gate = prepareGuestOperation(request.lease, request.timeoutMillis)
        if (gate != null) return PortResult(code = gate, message = gateMessage(gate))
        val result = guestChannel?.waitFor(request)
            ?: return PortResult(code = ErrorCode.ENGINE_UNAVAILABLE, message = "Guest control channel not attached; reopen the app")
        syncWindow(request.lease, result.value?.windowId ?: result.currentWindowId, "wait")
        return if (result.code == ErrorCode.SESSION_EXPIRED && interruptedByTakeover(request.lease))
            PortResult(code = ErrorCode.PAUSED_USER_TAKEOVER, message = gateMessage(ErrorCode.PAUSED_USER_TAKEOVER))
        else result
    }
    override fun perform(request: UiActionRequest): ActionResult {
        val gate = prepareGuestOperation(request.lease, request.timeoutMillis)
        if (gate != null) return ActionResult.Rejected(gate, gateMessage(gate))
        val result = guestChannel?.perform(request)
            ?: return ActionResult.Rejected(ErrorCode.ENGINE_UNAVAILABLE, "Guest control channel not attached; reopen the app")
        if (result is ActionResult.Rejected) syncWindow(request.lease, result.currentWindowId, "perform")
        return if (result is ActionResult.Rejected && result.code == ErrorCode.SESSION_EXPIRED &&
            interruptedByTakeover(request.lease)) {
            ActionResult.Rejected(ErrorCode.PAUSED_USER_TAKEOVER, gateMessage(ErrorCode.PAUSED_USER_TAKEOVER))
        } else result
    }

    /** Keeps session_status on the successor window after Splash -> Main. */
    private fun syncWindow(lease: SessionLease, windowId: String?, source: String) {
        if (windowId.isNullOrBlank()) return
        val info = machine.current?.takeIf { it.lease == lease && it.state == SessionState.READY } ?: return
        if (info.windowId == windowId) return
        val display = info.displayId ?: return
        runCatching { machine.replaceWindow(lease, windowId, display) }
            .onSuccess { OffscreenDiag.log("offscreen",
                "stage=window_follow source=session_$source old=${info.windowId} new=$windowId") }
    }

    private fun interruptedByTakeover(lease: SessionLease): Boolean {
        if (machine.matches(lease, SessionState.PAUSED_USER_TAKEOVER)) return true
        if (machine.matches(lease, SessionState.READY) && windowProbe.userTouched(lease)) {
            pauseForTakeover(lease, "guest_touch")
            return machine.matches(lease, SessionState.PAUSED_USER_TAKEOVER)
        }
        return false
    }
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
            val active = machine.current
            if (active?.state !in setOf(null, SessionState.CLOSED, SessionState.FAILED)) {
                val detail = if (active?.state == SessionState.PAUSED_USER_TAKEOVER)
                    "Session is paused while the user controls the guest. Use session_status to resume it or session_close before opening another app."
                else "One guest writer is already active"
                return PortResult(code = ErrorCode.USER_ACTIVE, message = detail)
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
                if (!machine.matches(lease, SessionState.STARTING) && !machine.matches(lease, SessionState.PAUSED_USER_TAKEOVER))
                    return failed(ErrorCode.SESSION_EXPIRED, "Lease revoked")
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
            if (machine.matches(lease, SessionState.PAUSED_USER_TAKEOVER)) {
                OffscreenDiag.log("offscreen", "stage=takeover_startup_return app=${request.appId} epoch=${lease.epoch} display=$target launched=false")
                return PortResult(requireNotNull(machine.current))
            }
            if (!machine.matches(lease, SessionState.STARTING)) return failed(ErrorCode.SESSION_EXPIRED, "Display revoked")
            val framesBefore = backend?.statistics()?.consumed ?: 0
            OffscreenDiag.log("offscreen", "stage=launch app=${request.appId} display=$target epoch=${lease.epoch} framesBefore=$framesBefore")
            val launchTime = System.nanoTime()
            val launch = launcher.launch(request.appId, lease, target)
            if (!launch.isSuccess) return failed(launch.code ?: ErrorCode.NOT_READY, launch.message)
            // Crash watch starts at launch: deaths of a previous
            // incarnation before this point must not fail this open.
            runCatching { windowProbe.launched(request.appId, lease) }
            val budget = remaining()
            if (budget <= 0) return failed(ErrorCode.TIMEOUT, "Guest launch timed out")
            val observed = windowProbe.awaitTargetWindow(request.appId, lease, target, budget)
            if (machine.matches(lease, SessionState.STARTING) && windowProbe.userTouched(lease)) {
                pauseForTakeover(lease, "guest_touch")
            }
            if (machine.matches(lease, SessionState.PAUSED_USER_TAKEOVER)) {
                if (observed != null && observed.displayId == target) {
                    runCatching { machine.rememberPausedWindow(lease, observed.windowId, target) }
                }
                OffscreenDiag.log("offscreen", "stage=takeover_startup_return app=${request.appId}" +
                    " epoch=${lease.epoch} observed=${observed?.windowId}")
                return PortResult(requireNotNull(machine.current))
            }
            if (!machine.matches(lease, SessionState.STARTING)) return failed(ErrorCode.SESSION_EXPIRED, "Lease revoked")
            if (observed == null) {
                // Guest crash/death during open fails fast with its
                // concrete code instead of a bare timeout (browser_open
                // previously burned the full 20s as UNKNOWN_OUTCOME).
                val probeFailure = runCatching { windowProbe.lastFailure(request.appId, lease) }.getOrNull()
                if (probeFailure != null) {
                    return failed(probeFailure.code ?: ErrorCode.GUEST_CRASHED, probeFailure.message)
                }
                return failed(ErrorCode.TIMEOUT, "Target window did not become ready")
            }
            if (remaining() <= 0) return failed(ErrorCode.TIMEOUT, "Target window did not become ready")
            if (observed.displayId != target || backend?.displayId != target)
                return failed(ErrorCode.DISPLAY_REJECTED, "Target Activity landed on a different display")
            if (!windowProbe.acceptsInput(lease) || windowProbe.windowIdFor(lease)?.let { it != observed.windowId } == true)
                return failed(ErrorCode.SESSION_EXPIRED, "Window detached or replaced")
            // Do frame waiting outside the ownership lock so takeover can
            // pause a STARTING lease without blocking the foreground launch.
            val frameDeadline = System.nanoTime() + minOf(2_000L, remaining().coerceAtLeast(0)) * 1_000_000L
            var frames = backend?.statistics()?.consumed ?: framesBefore
            var framePollAttempt = 0
            while (frames <= framesBefore && System.nanoTime() < frameDeadline && machine.matches(lease, SessionState.STARTING)) {
                if (windowProbe.userTouched(lease)) pauseForTakeover(lease, "guest_touch")
                if (!machine.matches(lease, SessionState.STARTING)) break
                Thread.sleep(waitPollDelayMs(framePollAttempt++,
                    TimeUnit.NANOSECONDS.toMillis(frameDeadline - System.nanoTime()), initialMs = 50, maxMs = 250))
                frames = backend?.statistics()?.consumed ?: frames
            }
            OffscreenDiag.log("offscreen", "stage=frame_check app=${request.appId}" +
                " framesBefore=$framesBefore framesNow=$frames" +
                if (frames > framesBefore) " ok=true" else " ok=false (window proof only)")
            val current = synchronized(lock) {
                when {
                    machine.matches(lease, SessionState.PAUSED_USER_TAKEOVER) -> {
                        runCatching { machine.rememberPausedWindow(lease, observed.windowId, target) }
                        machine.current
                    }
                    machine.matches(lease, SessionState.STARTING) -> {
                        last = OpenStatistics((System.nanoTime() - launchTime) / 1_000_000)
                        machine.ready(lease, observed.windowId, target)
                        machine.current
                    }
                    else -> null
                }
            } ?: return failed(ErrorCode.SESSION_EXPIRED, "Lease revoked")
            if (current.state == SessionState.PAUSED_USER_TAKEOVER) {
                OffscreenDiag.log("offscreen", "stage=takeover_startup_return app=${request.appId} epoch=${lease.epoch} observed=${observed.windowId}")
                return PortResult(current)
            }
            // Restore the user's screen. If a takeover wins before this
            // point, pauseForTakeover changes state and this call is skipped.
            val backgrounded = synchronized(lock) {
                if (machine.matches(lease, SessionState.READY)) runCatching { windowProbe.backgroundGuest(lease) }.getOrDefault(false)
                else false
            }
            startTakeoverMonitor(lease)
            OffscreenDiag.log("offscreen", "stage=session_ready app=${request.appId}" +
                " display=$target window=${observed.windowId} backgrounded=$backgrounded" +
                " launchToReadyMs=${last.launchToWindowReadyMillis}")
            return PortResult(machine.current ?: current)
        } catch (e: Exception) {
            failed(ErrorCode.DISPLAY_REJECTED, e.message ?: "Offscreen launch rejected")
        }
    }

    override fun status(lease: SessionLease, timeoutMillis: Long): PortResult<SessionInfo> {
        if (timeoutMillis <= 0) return PortResult(code = ErrorCode.TIMEOUT)
        var info = machine.current?.takeIf { it.lease == lease }
            ?: return PortResult(code = ErrorCode.SESSION_EXPIRED, message = "Lease expired")
        if (info.state == SessionState.READY && windowProbe.takeoverDetected(lease)) {
            pauseForTakeover(lease, "guest_foreground_or_touch")
            info = machine.current ?: info
        }
        if (info.state == SessionState.PAUSED_USER_TAKEOVER) {
            attemptResume(lease, timeoutMillis)
            info = machine.current?.takeIf { it.lease == lease }
                ?: return PortResult(code = ErrorCode.SESSION_EXPIRED, message = "Lease expired")
        }
        if (info.state == SessionState.CLOSED || info.state == SessionState.FAILED || info.state == SessionState.USER_TAKEOVER) {
            return PortResult(info)
        }
        if (info.state == SessionState.READY) {
            val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis)
            var windowId: String? = null
            var windowPollAttempt = 0
            while (windowId == null && System.nanoTime() < deadline && machine.valid(lease)) {
                // Force a fresh guest poll: the cached probe value lags an
                // in-session window change and session_status must return
                // the current windowId.
                windowId = windowProbe.windowIdFor(lease, force = true)
                if (windowId == null) {
                    try { Thread.sleep(waitPollDelayMs(windowPollAttempt++, TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime()), initialMs = 25, maxMs = 200)) }
                    catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                        return PortResult(code = ErrorCode.TIMEOUT, message = "Interrupted while waiting for guest window")
                    }
                }
            }
            if (machine.matches(lease, SessionState.PAUSED_USER_TAKEOVER)) return PortResult(requireNotNull(machine.current))
            if (!windowProbe.acceptsInput(lease)) {
                revoke(lease, notifyGuest = false)
                return PortResult(code = ErrorCode.SESSION_EXPIRED, message = "Guest window detached without a successor")
            }
            if (windowId == null) {
                // Splash -> Main gap: old window gone, successor not yet
                // resumed. Transport is alive, so do not revoke the
                // session over a transition; report NOT_READY with the
                // last known windowId and let the caller retry.
                OffscreenDiag.log("offscreen", "stage=window_transition app=${info.appId} lastWindow=${info.windowId}")
                return PortResult(code = ErrorCode.NOT_READY,
                    message = "Guest window transitioning; retry session_status",
                    currentWindowId = info.windowId)
            }
            val displayId = windowProbe.displayIdFor(lease) ?: info.displayId
            if (DisplayLaunchPolicy.verify(info.displayId ?: 0, displayId) != null) {
                revoke(lease, notifyGuest = false)
                return PortResult(code = ErrorCode.DISPLAY_REJECTED, message = "Successor window is not on the leased display")
            }
            if (windowId != info.windowId) {
                OffscreenDiag.log("offscreen",
                    "stage=window_follow source=status old=${info.windowId} new=$windowId")
                info = try { machine.replaceWindow(lease, windowId, requireNotNull(displayId)) }
                catch (_: IllegalArgumentException) {
                    revoke(lease, notifyGuest = false)
                    return PortResult(code = ErrorCode.DISPLAY_REJECTED, message = "Successor window declaration was rejected")
                }
            } else info = machine.current ?: info
        }
        return PortResult(info)
    }

    /** Returns a gate error before a guest RPC. Paused calls never reach the guest binder. */
    private fun prepareGuestOperation(lease: SessionLease, timeoutMillis: Long): ErrorCode? {
        var info = machine.current?.takeIf { it.lease == lease } ?: return ErrorCode.SESSION_EXPIRED
        if (info.state == SessionState.READY && windowProbe.takeoverDetected(lease)) {
            pauseForTakeover(lease, "guest_foreground_or_touch")
            info = machine.current ?: info
        }
        if (info.state == SessionState.PAUSED_USER_TAKEOVER) {
            attemptResume(lease, timeoutMillis)
            info = machine.current?.takeIf { it.lease == lease } ?: return ErrorCode.SESSION_EXPIRED
        }
        return when (info.state) {
            SessionState.READY -> null
            SessionState.PAUSED_USER_TAKEOVER -> ErrorCode.PAUSED_USER_TAKEOVER
            else -> ErrorCode.SESSION_EXPIRED
        }
    }

    private fun gateMessage(code: ErrorCode) = when (code) {
        ErrorCode.PAUSED_USER_TAKEOVER -> "用户正在前台操作此应用。不要重试 UI 动作，等待 session_status 返回 READY 后重新读取页面。"
        else -> "Session lease expired or is not ready"
    }

    /** Resume only after the guest has been away from the foreground for a short stable interval. */
    private fun attemptResume(lease: SessionLease, timeoutMillis: Long): Boolean {
        if (!resumeInProgress.compareAndSet(false, true)) return false
        try {
            val info = machine.current?.takeIf { it.lease == lease && it.state == SessionState.PAUSED_USER_TAKEOVER } ?: return false
            val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis.coerceAtLeast(1))
            while (windowProbe.foregroundState(lease) == GuestForegroundState.BACKGROUND &&
                System.nanoTime() - pausedAtNanos < RESUME_BACKGROUND_GRACE_NANOS && System.nanoTime() < deadline) {
                try { Thread.sleep(25) } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    return false
                }
            }
            val foreground = windowProbe.foregroundState(lease)
            if (foreground != GuestForegroundState.BACKGROUND) {
                if (foreground == GuestForegroundState.USER_VISIBLE) {
                    resumeRequestedLease = null
                    resumeMisses = 0
                }
                return false
            }
            if (System.nanoTime() < pausedAtNanos + RESUME_BACKGROUND_GRACE_NANOS) return false

            if (resumeRequestedLease != lease) {
                if (!windowProbe.beginResume(lease)) {
                    failPausedResume(lease, "Guest offscreen migration could not be started")
                    return false
                }
                resumeRequestedLease = lease
                resumeStartedNanos = System.nanoTime()
                OffscreenDiag.log("offscreen", "stage=resume_begin app=${info.appId} epoch=${lease.epoch}" +
                    " display=${info.displayId} state=${info.state}")
            }
            val display = info.displayId ?: run {
                failPausedResume(lease, "Paused session has no leased display")
                return false
            }
            val remaining = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime()).coerceAtLeast(1)
            val target = windowProbe.awaitTargetWindow(info.appId, lease, display, remaining)
            if (target == null) {
                if (windowProbe.foregroundState(lease) == GuestForegroundState.BACKGROUND) {
                    resumeMisses++
                    OffscreenDiag.log("offscreen", "stage=resume_wait app=${info.appId} epoch=${lease.epoch}" +
                        " attempt=$resumeMisses window=missing")
                    if (resumeMisses >= RESUME_MAX_MISSES &&
                        System.nanoTime() - resumeStartedNanos >= RESUME_FAILURE_GRACE_NANOS) {
                        failPausedResume(lease, "Guest window did not return to the leased display")
                    }
                }
                return false
            }
            if (target.displayId != display || !windowProbe.acceptsInput(lease)) {
                failPausedResume(lease, "Restored guest window did not match the leased display")
                return false
            }
            if (windowProbe.takeoverDetected(lease) || windowProbe.foregroundState(lease) != GuestForegroundState.BACKGROUND) {
                resumeRequestedLease = null
                resumeMisses = 0
                OffscreenDiag.log("offscreen", "stage=resume_interrupted app=${info.appId} epoch=${lease.epoch} reason=user_foreground")
                return false
            }
            val resumed = synchronized(lock) {
                if (!machine.matches(lease, SessionState.PAUSED_USER_TAKEOVER) ||
                    windowProbe.takeoverDetected(lease) || windowProbe.foregroundState(lease) != GuestForegroundState.BACKGROUND) {
                    resumeRequestedLease = null
                    resumeMisses = 0
                    null
                }
                else machine.resume(lease, target.windowId, display)
            } ?: return false
            pausedAtNanos = 0L
            resumeRequestedLease = null
            resumeMisses = 0
            resumeStartedNanos = 0L
            startTakeoverMonitor(lease)
            OffscreenDiag.log("offscreen", "stage=resume_ready app=${resumed.appId} epoch=${lease.epoch}" +
                " window=${resumed.windowId} display=$display redirected=true guestTaskForeground=false")
            return true
        } finally {
            resumeInProgress.set(false)
        }
    }

    private fun failPausedResume(lease: SessionLease, message: String) {
        synchronized(lock) {
            val info = machine.current?.takeIf { it.lease == lease && it.state == SessionState.PAUSED_USER_TAKEOVER } ?: return
            machine.fail(lease)
            runCatching { windowProbe.blockInput(lease) }
            runCatching { windowProbe.detachBridge(lease) }
            runCatching { windowProbe.closeTargetWindow(lease) }
            val old = backend
            backend = null
            last = last.copy(frames = runCatching { old?.statistics() }.getOrNull())
            runCatching { old?.release() }
            OffscreenDiag.log("offscreen", "stage=resume_failed app=${info.appId} epoch=${lease.epoch} message=$message")
        }
    }

    override fun close(lease: SessionLease, timeoutMillis: Long): PortResult<Unit> {
        if (timeoutMillis <= 0) return PortResult(code = ErrorCode.TIMEOUT)
        if (machine.matches(lease, SessionState.FAILED)) {
            synchronized(lock) { if (machine.matches(lease, SessionState.FAILED)) machine.close(lease) }
            return PortResult(Unit)
        }
        if (!revoke(lease, notifyGuest = true, timeoutMillis = timeoutMillis)) return PortResult(code = ErrorCode.SESSION_EXPIRED, message = "Lease expired")
        return PortResult(Unit)
    }

    fun onTransportDied(lease: SessionLease) { revoke(lease, notifyGuest = false) }
    fun onWindowGone(lease: SessionLease) { revoke(lease, notifyGuest = false) }
    fun onDisplayRevoked(lease: SessionLease) { revoke(lease, notifyGuest = false) }
    fun onSessionTimedOut(lease: SessionLease) { revoke(lease, notifyGuest = false) }
    /** Explicit foreground takeover is a reversible pause. Resources and lease remain alive. */
    fun userTookOver(lease: SessionLease): Boolean = pauseForTakeover(lease, "manual_launch")

    /** Pause only a matching application when the user opens it from the desktop. */
    fun userTookOver(appId: AppId): Boolean {
        val active = machine.current ?: return false
        return active.appId == appId && pauseForTakeover(active.lease, "manual_launch")
    }

    private fun pauseForTakeover(lease: SessionLease, source: String): Boolean = synchronized(lock) {
        val active = machine.current?.takeIf { it.lease == lease } ?: return false
        if (active.state == SessionState.PAUSED_USER_TAKEOVER) return true
        if (active.state != SessionState.STARTING && active.state != SessionState.READY) return false
        machine.pauseForTakeover(lease)
        stopTakeoverMonitorLocked()
        pausedAtNanos = System.nanoTime()
        runCatching { windowProbe.blockInput(lease) }
        if (source.startsWith("guest_")) runCatching { windowProbe.takeOverToForeground(lease) }
        OffscreenDiag.log("offscreen", "stage=takeover_pause app=${active.appId} epoch=${lease.epoch}" +
            " source=$source from=${active.state} state=${SessionState.PAUSED_USER_TAKEOVER}")
        true
    }

    private fun revoke(lease: SessionLease, notifyGuest: Boolean = false, timeoutMillis: Long = 1_000): Boolean = synchronized(lock) {
        if (!machine.matches(lease, SessionState.STARTING) && !machine.matches(lease, SessionState.PAUSED_USER_TAKEOVER) && !machine.valid(lease)) return false
        // Invalidate before marshaling cleanup to the UI thread. UI reads never acquire this lock.
        stopTakeoverMonitorLocked()
        machine.fail(lease)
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

    private fun startTakeoverMonitor(lease: SessionLease) = synchronized(lock) {
        if (!machine.valid(lease)) return
        stopTakeoverMonitorLocked()
        takeoverMonitor = takeoverMonitorExecutor.scheduleWithFixedDelay({
            if (machine.valid(lease) && windowProbe.takeoverDetected(lease)) {
                pauseForTakeover(lease, "guest_foreground_or_touch")
            }
        }, TAKEOVER_POLL_INITIAL_MS, TAKEOVER_POLL_DELAY_MS, TimeUnit.MILLISECONDS)
    }

    private fun stopTakeoverMonitorLocked() {
        takeoverMonitor?.cancel(false)
        takeoverMonitor = null
    }
}

private const val RESUME_BACKGROUND_GRACE_NANOS = 500_000_000L
private const val RESUME_FAILURE_GRACE_NANOS = 5_000_000_000L
private const val RESUME_MAX_MISSES = 3
private const val TAKEOVER_POLL_INITIAL_MS = 100L
private const val TAKEOVER_POLL_DELAY_MS = 200L

enum class GuestForegroundState { USER_VISIBLE, BACKGROUND, UNKNOWN }

data class TargetWindow(val windowId: String, val displayId: Int)
interface TargetWindowProbe {
    fun expectWindow(appId: AppId, lease: SessionLease) {}
    fun expectWindow(appId: AppId, lease: SessionLease, expectedDisplayId: Int) = expectWindow(appId, lease)
    /** Called after the launcher accepted the open; arm crash watching. */
    fun launched(appId: AppId, lease: SessionLease) {}
    /** Concrete failure observed while awaiting the window (e.g. guest
     *  main-process crash), or null to fall back to TIMEOUT. */
    fun lastFailure(appId: AppId, lease: SessionLease): PortResult<Nothing>? = null
    fun acceptsInput(lease: SessionLease): Boolean = true
    fun windowIdFor(lease: SessionLease): String? = null
    fun windowIdFor(lease: SessionLease, force: Boolean): String? = windowIdFor(lease)
    fun displayIdFor(lease: SessionLease): Int? = null
    /** Waits off the main thread, then confirms the target Activity decor display and window identity. */
    fun awaitTargetWindow(appId: AppId, lease: SessionLease, expectedDisplay: Int, timeoutMillis: Long): TargetWindow?
    fun blockInput(lease: SessionLease)
    fun detachBridge(lease: SessionLease)
    fun closeTargetWindow(lease: SessionLease)
    /** Guest resumed/focused on display 0 or an observed user touch. */
    fun takeoverDetected(lease: SessionLease): Boolean = false
    /** Touch-only signal avoids treating the normal Agent startup foreground flash as takeover. */
    fun userTouched(lease: SessionLease): Boolean = false
    /** Ensure a resumed guest is placed on display 0 before yielding controls to the user. */
    fun takeOverToForeground(lease: SessionLease): Boolean = false
    /** USER_VISIBLE blocks restoration, BACKGROUND permits it, UNKNOWN is conservative. */
    fun foregroundState(lease: SessionLease): GuestForegroundState = GuestForegroundState.UNKNOWN
    /** Reapply the same display/session config without starting or foregrounding the task. */
    fun beginResume(lease: SessionLease): Boolean = false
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
