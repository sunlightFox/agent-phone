package dev.agentphone.offscreen

import android.os.IBinder
import dev.agentphone.bridge.ErrorCode
import dev.agentphone.bridge.GuestWindowInfo
import dev.agentphone.bridge.InspectRequest
import dev.agentphone.bridge.PortResult
import dev.agentphone.bridge.SessionInfo
import dev.agentphone.bridge.SessionLease
import dev.agentphone.contracts.AppId
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeoutException
import java.util.concurrent.TimeUnit

/**
 * Host-side window probe for the bcore guest process. Polls the guest
 * control binder (fetched through the engine) for its window
 * declaration; READY requires the declaration to match the lease, proof
 * the window landed on the leased VirtualDisplay, and a populated content
 * subtree that survives backgrounding. No foreground fallback: a window
 * that stayed on the physical screen never becomes READY.
 */
class BinderWindowProbe(
    private val binderProvider: (AppId) -> IBinder?,
    private val filesDir: File,
    private val sessionProvider: () -> SessionInfo?,
    private val onChannel: (BinderGuestUiChannel) -> Unit,
    private val backgroundGuest: (AppId) -> Boolean = { false },
    private val packageNameProvider: (AppId) -> String? = { null },
    private val guestOnDefaultDisplay: (AppId) -> Boolean? = { null },
    private val restoreOffscreen: (AppId, SessionLease, Int) -> Boolean = { _, _, _ -> false },
    private val revealForeground: (AppId) -> Boolean = { false },
) : TargetWindowProbe {
    private val lock = Any()
    private var expectedApp: AppId? = null
    private var expectedLease: SessionLease? = null
    private var expectedDisplay: Int = -1
    private var channel: BinderGuestUiChannel? = null
    private var channelBinder: IBinder? = null
    // A failed transact can poison only the host channel while the guest Binder is still alive.
    private var reconnectAttempt = 0
    private var reconnectAtNanos = 0L
    @Volatile private var blocked: SessionLease? = null
    @Volatile private var lastInfo: GuestWindowInfo? = null
    @Volatile private var lastPollMs: Long = 0
    @Volatile private var crashLogOffset: Long = -1
    @Volatile private var failure: PortResult<Nothing>? = null
    @Volatile private var sawWindowInfo: Boolean = false
    @Volatile private var lastTakeoverTouchMs: Long = 0
    private val staleAppliedGate = StaleAppliedWindowGate(STALE_CONFIG_VERIFY_MS)
    private val migrationCalls = Executors.newFixedThreadPool(2) { task ->
        Thread(task, "offscreen-window-migration-call").apply { isDaemon = true }
    }
    private val migrationDispatch = Executors.newSingleThreadExecutor { task ->
        Thread(task, "offscreen-window-migration-dispatch").apply { isDaemon = true }
    }

    override fun expectWindow(appId: AppId, lease: SessionLease, expectedDisplayId: Int) {
        synchronized(lock) {
            expectedApp = appId
            expectedLease = lease
            expectedDisplay = expectedDisplayId
            channel = null
            channelBinder = null
            reconnectAttempt = 0
            reconnectAtNanos = 0L
            lastInfo = null
            lastPollMs = 0
            staleAppliedGate.reset()
        }
        blocked = null
        failure = null
        sawWindowInfo = false
        crashLogOffset = -1
        OffscreenDiag.log("offscreen", "stage=expect_window app=$appId display=$expectedDisplayId epoch=${lease.epoch}")
    }

    override fun launched(appId: AppId, lease: SessionLease) {
        if (synchronized(lock) { expectedLease } != lease) return
        // Snapshot after launch: only crashes from this incarnation
        // count. Rotation (engine.log -> engine.log.1 at 256KB) is
        // handled by resetting when the file shrinks below the offset.
        crashLogOffset = engineLogFile().length()
        OffscreenDiag.log("offscreen", "stage=crash_watch_armed app=$appId" +
            " pkg=${packageNameProvider(appId)} offset=$crashLogOffset")
    }

    override fun lastFailure(appId: AppId, lease: SessionLease): PortResult<Nothing>? =
        if (synchronized(lock) { expectedLease } == lease) failure else null

    private fun engineLogFile() = File(File(filesDir, "logs"), "engine.log")

    /** New main-process crash/death line for this guest since launch. */
    private fun crashSinceLaunch(appId: AppId): String? {
        val offset = crashLogOffset
        if (offset < 0) return null
        val pkg = packageNameProvider(appId)?.takeIf { it.isNotBlank() } ?: return null
        return try {
            val file = engineLogFile()
            val length = file.length()
            val from = if (length < offset) 0L else offset
            if (length <= from) return null
            val bytes = file.inputStream().use { input ->
                input.skip(from)
                input.readBytes()
            }
            GuestCrashLog.findMainProcessCrash(String(bytes, Charsets.UTF_8), pkg)
        } catch (_: Throwable) {
            null
        }
    }

    override fun awaitTargetWindow(appId: AppId, lease: SessionLease, expectedDisplay: Int, timeoutMillis: Long): TargetWindow? {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis.coerceAtLeast(0))
        var pollAttempt = 0
        var loggedWaiting = false
        var loggedContentWait = false
        var loggedContentTreeWait = false
        var leasedWindowSeen = false
        var readyWindowId: String? = null
        var lastContentTreeCheckMs = 0L
        var contentTracker = ContentReadinessTracker()
        val splashGate = SplashLoadingGate()
        while (System.nanoTime() < deadline && blocked != lease) {
            if (synchronized(lock) { expectedLease != lease || expectedApp != appId }) return null
            val crash = crashSinceLaunch(appId)
            if (crash != null) {
                synchronized(lock) {
                    if (expectedLease == lease) {
                        failure = PortResult(code = ErrorCode.GUEST_CRASHED,
                            message = "guest 主进程在打开期间崩溃/死亡，快速失败不等窗口超时：$crash" +
                                "（查 logs/engine.log 的 exit_reason 归因）")
                    }
                }
                OffscreenDiag.log("offscreen", "stage=window_guest_crashed app=$appId line=$crash")
                return null
            }
            val remainingMs = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime()).coerceAtLeast(1)
            val info = poll(appId, lease, force = true,
                timeoutMillis = minOf(BINDER_POLL_TIMEOUT_MS, remainingMs))
            if (info != null) sawWindowInfo = true
            val currentChannel = synchronized(lock) { channel.takeIf { expectedLease == lease } }
            // Binder death only proves a crash after the guest once
            // answered: before endpoint registration a transact can
            // fail transiently and mark the channel dead. Pre-window
            // crashes are caught by the engine.log crash watch above.
            if (info == null && sawWindowInfo && currentChannel != null && currentChannel.isDead() &&
                synchronized(lock) { reconnectAttempt >= BinderReconnectPolicy.MAX_ATTEMPTS && System.nanoTime() >= reconnectAtNanos }) {
                synchronized(lock) {
                    if (expectedLease == lease) {
                        failure = PortResult(code = ErrorCode.GUEST_CRASHED,
                            message = "guest 控制 Binder 已死亡（主进程崩溃/被杀），快速失败不等窗口超时" +
                                "（查 logs/engine.log 的 guest_crash/process_died/exit_reason）")
                    }
                }
                OffscreenDiag.log("offscreen", "stage=window_binder_dead app=" + appId + " attempts=" + BinderReconnectPolicy.MAX_ATTEMPTS)
                return null
            }
            val staleCheck = when {
                info != null && info.declaration.displayId == expectedDisplay &&
                    info.appliedDisplayId != expectedDisplay ->
                    staleAppliedGate.observe(lease, info.declaration.windowId,
                        expectedDisplay, info.appliedDisplayId, System.currentTimeMillis())
                info == null -> staleAppliedGate.check(lease, System.currentTimeMillis())
                else -> staleAppliedGate.observe(lease, info.declaration.windowId,
                    expectedDisplay, expectedDisplay, System.currentTimeMillis())
            }
            when (staleCheck) {
                is StaleAppliedCheck.Waiting -> if (staleCheck.firstObservation && info != null) {
                    OffscreenDiag.log("offscreen", "stage=window_rebuild_verify app=$appId" +
                        " epoch=${lease.epoch} window=${info.declaration.windowId}" +
                        " applied=${info.appliedDisplayId} target=$expectedDisplay" +
                        " decor=${info.decorDisplayId} graceMs=$STALE_CONFIG_VERIFY_MS")
                }
                is StaleAppliedCheck.Failed -> {
                    val message = "WINDOW_REBUILD_FAILED: guest window applied display ${staleCheck.appliedDisplayId}, " +
                        "expected ${staleCheck.targetDisplayId} after bounded recreation"
                    synchronized(lock) {
                        if (expectedLease == lease)
                            failure = PortResult(code = ErrorCode.DISPLAY_REJECTED, message = message)
                    }
                    OffscreenDiag.log("offscreen", "stage=window_rebuild_fast_fail app=$appId" +
                        " epoch=${lease.epoch} window=${info?.declaration?.windowId ?: staleAppliedGate.windowIdFor(lease)}" +
                        " applied=${staleCheck.appliedDisplayId} target=${staleCheck.targetDisplayId}" +
                        " elapsedMs=${staleCheck.elapsedMs} info=${info != null}")
                    return null
                }
                StaleAppliedCheck.Matched -> Unit
            }
            if (info != null && isOnLeasedDisplay(info, expectedDisplay)) {
                leasedWindowSeen = true
                if (readyWindowId != info.declaration.windowId) {
                    readyWindowId = info.declaration.windowId
                    contentTracker = ContentReadinessTracker()
                    loggedContentTreeWait = false
                    lastContentTreeCheckMs = 0L
                }
                val contentReady = contentTracker.observe(ContentReadinessPolicy.isReady(info))
                val splashAccepted = !contentReady && splashGate.observe(
                    info.declaration.windowId,
                    ContentReadinessPolicy.isWindowStable(info),
                    System.currentTimeMillis(),
                )
                if (!contentReady && !splashAccepted) {
                    if (!loggedContentWait) {
                        loggedContentWait = true
                        OffscreenDiag.log("offscreen", "stage=window_content_wait app=$appId" +
                            " ${ContentReadinessPolicy.describe(info)}")
                    }
                } else if (System.currentTimeMillis() - lastContentTreeCheckMs >= CONTENT_TREE_CHECK_INTERVAL_MS) {
                    lastContentTreeCheckMs = System.currentTimeMillis()
                    val current = synchronized(lock) { channel }
                    val declared = current?.let { candidate ->
                        boundedMigrationCall("window_declare") { candidate.declareWindow(info.declaration) }
                    }
                    val tree = if (declared?.isSuccess == true) {
                        current?.probeInspect(InspectRequest(lease, windowId = info.declaration.windowId, maxNodes = 512), CONTENT_TREE_CHECK_TIMEOUT_MS)
                    } else null
                    val usableTree = if (splashAccepted) {
                        ContentReadinessPolicy.isSnapshotPresent(tree?.value)
                    } else {
                        ContentReadinessPolicy.isSnapshotUsable(tree?.value)
                    }
                    val treeSummary = tree?.value?.let { "nodes=${it.nodes.size} visible=${it.nodes.count { node -> node.visible }}" }
                        ?: "nodes=0 visible=0"
                    if (usableTree && declared?.isSuccess == true &&
                        synchronized(lock) { expectedLease == lease }) {
                        OffscreenDiag.log("offscreen", "stage=window_content_ready app=$appId" +
                            " stableSamples=${ContentReadinessPolicy.REQUIRED_CONSECUTIVE_SAMPLES}" +
                            " ${ContentReadinessPolicy.describe(info)} $treeSummary")
                        if (splashAccepted) OffscreenDiag.log("offscreen",
                            "stage=window_loading_ready app=$appId graceMs=${ContentReadinessPolicy.SPLASH_GRACE_MS}" +
                                " ${ContentReadinessPolicy.describe(info)} $treeSummary")
                        OffscreenDiag.log("offscreen", "stage=window_ready app=$appId" +
                            " window=${info.declaration.windowId} display=$expectedDisplay" +
                            " applied=${info.appliedDisplayId} decor=${info.decorDisplayId}" +
                            " attached=${info.attached} declareOk=${declared?.isSuccess}")
                        return TargetWindow(info.declaration.windowId, expectedDisplay)
                    }
                    if (!loggedContentTreeWait) {
                        loggedContentTreeWait = true
                        OffscreenDiag.log("offscreen", "stage=window_content_tree_wait app=$appId" +
                            " code=${tree?.code ?: declared?.code ?: "none"} $treeSummary")
                    }
                }
            } else {
                readyWindowId = null
                contentTracker = ContentReadinessTracker()
                if (!loggedWaiting) {
                    loggedWaiting = true
                    OffscreenDiag.log("offscreen", "stage=window_wait app=$appId display=$expectedDisplay" +
                        " info=${info?.let { "applied=${it.appliedDisplayId} decor=${it.decorDisplayId} attached=${it.attached}" } ?: "none"}")
                }
            }
            val sleepRemainingMs = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime())
            try {
                // Avoid a fixed-rate Binder poll during slow Activity creation,
                // while keeping the original timeout as the hard upper bound.
                Thread.sleep(waitPollDelayMs(pollAttempt++, sleepRemainingMs, initialMs = 50, maxMs = 250))
            } catch (failure: InterruptedException) {
                Thread.currentThread().interrupt()
                throw failure
            }
        }
        if (synchronized(lock) { expectedLease != lease }) return null
        val last = lastInfo
        if (leasedWindowSeen) {
            val message = "Guest window content tree did not stabilize or declaration failed: ${ContentReadinessPolicy.describe(last)}"
            failure = PortResult(code = ErrorCode.NOT_READY, message = message)
            OffscreenDiag.log("offscreen", "stage=window_content_timeout app=$appId $message")
        }
        OffscreenDiag.log("offscreen", "stage=window_timeout app=$appId display=$expectedDisplay" +
            " lastInfo=${last?.let { "applied=${it.appliedDisplayId} decor=${it.decorDisplayId}" } ?: "none"}")
        return null
    }

    override fun acceptsInput(lease: SessionLease): Boolean =
        blocked != lease && synchronized(lock) {
            expectedLease == lease && channel?.let { !it.isDead() && channelBinder?.isBinderAlive == true } == true
        }

    override fun reconnectTransport(lease: SessionLease, timeoutMillis: Long): Boolean {
        if (timeoutMillis <= 0 || synchronized(lock) { expectedLease != lease }) return false
        val app = synchronized(lock) { expectedApp } ?: return false
        val info = poll(app, lease, force = true)
        val alive = synchronized(lock) { channel?.isDead() == false && channelBinder?.isBinderAlive == true }
        val restored = alive && info?.declaration?.lease == lease
        OffscreenDiag.log("offscreen", "stage=binder_reconnect_probe app=" + app + " epoch=" + lease.epoch +
            " alive=" + alive + " endpoint=" + (info?.declaration?.lease == lease))
        return restored
    }

    override fun windowIdFor(lease: SessionLease): String? = windowIdFor(lease, force = false)

    override fun windowIdFor(lease: SessionLease, force: Boolean): String? {
        val app = synchronized(lock) { expectedApp } ?: return null
        if (synchronized(lock) { expectedLease } != lease) return null
        return poll(app, lease, force = force)?.declaration?.windowId
    }

    override fun displayIdFor(lease: SessionLease): Int? {
        val app = synchronized(lock) { expectedApp } ?: return null
        if (synchronized(lock) { expectedLease } != lease) return null
        val info = poll(app, lease, force = false) ?: return null
        return if (isOnLeasedDisplay(info, expectedDisplay)) expectedDisplay else info.appliedDisplayId
    }

    override fun blockInput(lease: SessionLease) { blocked = lease }

    override fun takeoverDetected(lease: SessionLease): Boolean {
        val app = synchronized(lock) { expectedApp } ?: return false
        if (synchronized(lock) { expectedLease } != lease) return false
        val info = poll(app, lease, force = true, timeoutMillis = BINDER_POLL_TIMEOUT_MS)
        val touched = consumeUserTouch(app, lease)
        val defaultForeground = boundedMigrationCall("takeover_display_probe") {
            guestOnDefaultDisplay(app)
        } == true
        if (touched || defaultForeground) {
            OffscreenDiag.log("offscreen", "stage=takeover_signal app=$app epoch=${lease.epoch}" +
                " source=${if (touched) "user_touch" else "default_display_resumed"}" +
                " window=${info?.declaration?.windowId}")
            return true
        }
        return false
    }

    override fun userTouched(lease: SessionLease): Boolean {
        val app = synchronized(lock) { expectedApp } ?: return false
        if (synchronized(lock) { expectedLease } != lease) return false
        return consumeUserTouch(app, lease)
    }

    private fun consumeUserTouch(app: AppId, lease: SessionLease): Boolean {
        val touch = GuestTakeoverSignal.read(filesDir, app.value, lease.epoch) ?: return false
        if (touch <= 0 || touch <= lastTakeoverTouchMs) return false
        lastTakeoverTouchMs = touch
        return true
    }

    override fun foregroundState(lease: SessionLease): GuestForegroundState {
        val app = synchronized(lock) { expectedApp } ?: return GuestForegroundState.UNKNOWN
        if (synchronized(lock) { expectedLease } != lease) return GuestForegroundState.UNKNOWN
        poll(app, lease, force = true, timeoutMillis = BINDER_POLL_TIMEOUT_MS)
        return when (boundedMigrationCall("resume_display_probe") { guestOnDefaultDisplay(app) }) {
            true -> GuestForegroundState.USER_VISIBLE
            false -> GuestForegroundState.BACKGROUND
            null -> GuestForegroundState.UNKNOWN
        }
    }

    override fun takeOverToForeground(lease: SessionLease): Boolean {
        val app = synchronized(lock) { expectedApp } ?: return false
        if (synchronized(lock) { expectedLease } != lease) return false
        if (boundedMigrationCall("takeover_display_probe") { guestOnDefaultDisplay(app) } != true) return false
        val info = lastInfo
        if (info?.declaration?.lease == lease && info.appliedDisplayId == 0) return true
        val ok = boundedMigrationCall("takeover_reveal") { revealForeground(app) } == true
        OffscreenDiag.log("offscreen", "stage=takeover_reveal app=$app epoch=${lease.epoch}" +
            " applied=${info?.appliedDisplayId} ok=$ok")
        return ok
    }

    override fun beginResume(lease: SessionLease): Boolean {
        val pair = synchronized(lock) {
            if (expectedLease != lease) return false
            val app = expectedApp ?: return false
            val display = expectedDisplay
            blocked = null
            lastInfo = null
            lastPollMs = 0
            channel = null
            channelBinder = null
            staleAppliedGate.reset()
            failure = null
            Triple(app, display, expectedLease)
        }
        val ok = boundedMigrationCall("resume_retarget") {
            restoreOffscreen(pair.first, requireNotNull(pair.third), pair.second)
        } == true
        OffscreenDiag.log("offscreen", "stage=resume_retarget app=${pair.first} epoch=${lease.epoch}" +
            " display=${pair.second} accepted=$ok")
        return ok
    }

    override fun detachBridge(lease: SessionLease) {
        // Channel revoke is done by the session manager; nothing local.
    }

    override fun closeTargetWindow(lease: SessionLease) {
        val app = synchronized(lock) { expectedApp }
        if (app != null && synchronized(lock) { expectedLease } == lease) {
            // Session end: stop redirecting future windows and restore
            // the user's screen; the guest app itself keeps running.
            val cleared = OffscreenConfig.clearByAppId(filesDir, app.value)
            OffscreenDiag.log("offscreen", "stage=session_window_close app=$app configCleared=$cleared backgroundDispatch=queued")
            runCatching {
                migrationDispatch.execute {
                    val backgrounded = boundedMigrationCall("session_guest_background") { backgroundGuest(app) } == true
                    OffscreenDiag.log("offscreen", "stage=session_guest_background app=$app backgrounded=$backgrounded")
                }
            }.onFailure {
                OffscreenDiag.log("offscreen", "stage=session_guest_background app=$app backgrounded=false reason=executor_rejected")
            }
        }
        synchronized(lock) {
            if (expectedLease == lease) {
                expectedApp = null; expectedLease = null; expectedDisplay = -1
                channel = null; channelBinder = null; lastInfo = null
                staleAppliedGate.reset()
            }
        }
    }

    private data class BackgroundVerify(
        val info: GuestWindowInfo?, val onLeasedDisplay: Boolean, val intact: Boolean,
    )

    private fun verifyBackground(
        app: AppId, lease: SessionLease, stage: String, expectContent: Boolean = true,
    ): BackgroundVerify {
        val after = poll(app, lease, force = true)
        val onLeasedDisplay = isOnLeasedDisplay(after, expectedDisplay)
        val tree = if (onLeasedDisplay) {
            synchronized(lock) { channel }?.probeInspect(
                InspectRequest(lease, windowId = after?.declaration?.windowId, maxNodes = 512),
                CONTENT_TREE_CHECK_TIMEOUT_MS,
            )
        } else null
        // A splash/loading session (content not yet populated when it was
        // established) only has to keep a stable window and a present tree
        // after backgrounding; a content-ready session must keep its
        // populated tree, which is the collapse this check exists for.
        val viewIntact = if (expectContent) ContentReadinessPolicy.isReady(after)
            else ContentReadinessPolicy.isWindowStable(after)
        val snapshotIntact = if (expectContent) ContentReadinessPolicy.isSnapshotUsable(tree?.value)
            else ContentReadinessPolicy.isSnapshotPresent(tree?.value)
        val intact = viewIntact && snapshotIntact
        val treeSummary = tree?.value?.let { "snapshotNodes=${it.nodes.size} snapshotVisible=${it.nodes.count { node -> node.visible }}" }
            ?: "snapshotNodes=0 snapshotVisible=0"
        OffscreenDiag.log("offscreen", "stage=$stage app=$app" +
            " ${ContentReadinessPolicy.describe(after)}" +
            " applied=${after?.appliedDisplayId} decor=${after?.decorDisplayId}" +
            " onLeasedDisplay=$onLeasedDisplay treeIntact=$intact" +
            " viewIntact=$viewIntact snapshotIntact=$snapshotIntact $treeSummary")
        return BackgroundVerify(after, onLeasedDisplay, intact)
    }

    private fun sleepQuiet(ms: Long) {
        try { Thread.sleep(ms) } catch (_: InterruptedException) { Thread.currentThread().interrupt() }
    }

    /** Background the guest only after content readiness, then verify the tree and display route. */
    override fun backgroundGuest(lease: SessionLease): Boolean {
        val app = synchronized(lock) { expectedApp } ?: return false
        if (synchronized(lock) { expectedLease } != lease) return false
        val before = poll(app, lease, force = true)
        OffscreenDiag.log("offscreen", "stage=background_probe_before app=$app" +
            " ${ContentReadinessPolicy.describe(before)}" +
            " applied=${before?.appliedDisplayId} decor=${before?.decorDisplayId} expected=$expectedDisplay")
        val expectContent = ContentReadinessPolicy.isReady(before)
        if (!isOnLeasedDisplay(before, expectedDisplay) ||
            !ContentReadinessPolicy.isWindowStable(before)) {
            val onLeasedDisplay = isOnLeasedDisplay(before, expectedDisplay)
            val code = if (onLeasedDisplay) ErrorCode.NOT_READY else ErrorCode.DISPLAY_REJECTED
            val message = "Guest window failed pre-background checks: onLeasedDisplay=$onLeasedDisplay " +
                ContentReadinessPolicy.describe(before)
            failure = PortResult(code = code, message = message)
            OffscreenDiag.log("offscreen", "stage=background_rejected app=$app" +
                " reason=${if (onLeasedDisplay) "content_not_ready" else "display_mismatch"}")
            return false
        }
        val ok = runCatching { backgroundGuest(app) }.getOrDefault(false)
        sleepQuiet(BACKGROUND_VERIFY_DELAY_MS)
        var verify = verifyBackground(app, lease, "background_verify", expectContent)
        if (ok && verify.onLeasedDisplay && verify.intact) {
            failure = null
            OffscreenDiag.log("offscreen", "stage=background_guest app=$app ok=true treeIntact=true")
            return true
        }
        // Recovery instead of failing the session (and killing the guest):
        // some apps collapse their tree when the task goes to back. Reveal
        // to foreground so the Activity resumes and content loads, verify,
        // then re-migrate onto the leased display and keep it resumed there
        // (no second moveTaskToBack). Bounded: two attempts.
        for (attempt in 1..2) {
            if (synchronized(lock) { expectedLease } != lease) return false
            val revealed = runCatching { revealForeground(app) }.getOrDefault(false)
            OffscreenDiag.log("offscreen", "stage=background_recovery app=$app attempt=$attempt" +
                " action=reveal_foreground ok=$revealed")
            sleepQuiet(BACKGROUND_RECOVERY_DELAY_MS)
            verify = verifyBackground(app, lease, "background_recovery_verify", expectContent)
            if (!verify.intact) continue
            val restored = runCatching { restoreOffscreen(app, lease, expectedDisplay) }.getOrDefault(false)
            OffscreenDiag.log("offscreen", "stage=background_recovery app=$app attempt=$attempt" +
                " action=restore_offscreen ok=$restored display=$expectedDisplay")
            sleepQuiet(BACKGROUND_RECOVERY_DELAY_MS)
            verify = verifyBackground(app, lease, "background_recovery_verify", expectContent)
            if (verify.onLeasedDisplay && verify.intact) {
                failure = null
                OffscreenDiag.log("offscreen", "stage=background_guest app=$app ok=true treeIntact=true" +
                    " recovery=reveal_restore attempt=$attempt")
                return true
            }
        }
        val after = verify.info
        val code = if (!verify.onLeasedDisplay) ErrorCode.DISPLAY_REJECTED else ErrorCode.NOT_READY
        val message = if (!verify.onLeasedDisplay) {
            "Guest window left the leased display after backgrounding and recovery: ${ContentReadinessPolicy.describe(after)}"
        } else {
            "Guest content tree collapsed after backgrounding and recovery: ${ContentReadinessPolicy.describe(after)}"
        }
        failure = PortResult(code = code, message = message)
        OffscreenDiag.log("offscreen", "stage=background_tree_collapse app=$app" +
            " recovery=exhausted reason=avoid_foreground_screen_steal")
        OffscreenDiag.log("offscreen", "stage=background_guest app=$app ok=false treeIntact=${verify.intact}")
        return false
    }

    private fun isOnLeasedDisplay(info: GuestWindowInfo?, display: Int): Boolean =
        info != null && info.declaration.displayId == display &&
            info.appliedDisplayId == display &&
            info.attached

    private fun poll(appId: AppId, lease: SessionLease, force: Boolean): GuestWindowInfo? =
        poll(appId, lease, force, BINDER_POLL_TIMEOUT_MS)

    private fun poll(appId: AppId, lease: SessionLease, force: Boolean, timeoutMillis: Long): GuestWindowInfo? {
        if (synchronized(lock) { expectedLease != lease || expectedApp != appId }) return null
        val now = System.currentTimeMillis()
        if (!force && now - lastPollMs < 200) return lastInfo
        lastPollMs = now
        val reusable = synchronized(lock) {
            channelBinder?.takeIf { expectedLease == lease && channel != null && channel?.isDead() != true }
        }
        val binder = reusable ?: boundedMigrationCall("guest_binder_lookup") { binderProvider(appId) }
        if (binder == null) {
            synchronized(lock) {
                if (expectedLease == lease) { channel = null; channelBinder = null; lastInfo = null }
            }
            return null
        }
        val current = synchronized(lock) {
            if (expectedLease != lease || expectedApp != appId) return null
            val binderChanged = channelBinder !== binder
            val deadChannel = channel?.isDead() == true
            val nowNanos = System.nanoTime()
            if (binderChanged) {
                reconnectAttempt = 0
                reconnectAtNanos = 0L
            }
            if (deadChannel && !binderChanged && nowNanos < reconnectAtNanos) return@synchronized null
            if (deadChannel && !binderChanged && reconnectAttempt >= BinderReconnectPolicy.MAX_ATTEMPTS) {
                return@synchronized null
            }
            if (channel == null || binderChanged || deadChannel) {
                if (deadChannel && !binderChanged) {
                    reconnectAttempt++
                    val delay = BinderReconnectPolicy.delayMillis(reconnectAttempt)
                    reconnectAtNanos = nowNanos + TimeUnit.MILLISECONDS.toNanos(delay)
                    OffscreenDiag.log("offscreen", "stage=binder_reconnect_attempt app=" + appId + " epoch=" + lease.epoch +
                        " attempt=" + reconnectAttempt + "/" + BinderReconnectPolicy.MAX_ATTEMPTS + " backoffMs=" + delay + " sameBinder=true")
                }
                channelBinder = binder
                channel = BinderGuestUiChannel(binder, sessionProvider).also(onChannel)
                OffscreenDiag.log("offscreen", "stage=guest_channel_attached app=" + appId +
                    " replacedDead=" + deadChannel + " binderChanged=" + binderChanged)
            }
            channel
        } ?: return null
        val info = current.queryWindowInfo(lease, timeoutMillis.coerceIn(1, BINDER_POLL_TIMEOUT_MS))
        val valid = info?.takeIf {
            it.declaration.appId == appId && it.declaration.lease == lease &&
                it.declaration.windowId.isNotBlank() && it.declaration.processId.isNotBlank()
        }
        val accepted = synchronized(lock) {
            if (expectedLease != lease || expectedApp != appId) return@synchronized false
            lastInfo = valid
            true
        }
        if (!accepted) return null
        if (valid != null) synchronized(lock) {
            if (expectedLease == lease && channel === current) {
                if (reconnectAttempt > 0) OffscreenDiag.log("offscreen", "stage=binder_reconnect_success app=" + appId +
                    " epoch=" + lease.epoch + " attempt=" + reconnectAttempt)
                reconnectAttempt = 0
                reconnectAtNanos = 0L
            }
        }
        return valid
    }

    private companion object {
        const val STALE_CONFIG_VERIFY_MS = 2_500L
        const val BINDER_POLL_TIMEOUT_MS = 250L
        const val MIGRATION_CALL_TIMEOUT_MS = 500L
    }

    private fun <T> boundedMigrationCall(stage: String, block: () -> T): T? {
        val started = System.nanoTime()
        val future: Future<T> = try { migrationCalls.submit<T> { block() } }
        catch (_: RuntimeException) {
            OffscreenDiag.log("offscreen", "stage=$stage elapsedMs=0 ok=false reason=executor_rejected")
            return null
        }
        return try {
            future.get(MIGRATION_CALL_TIMEOUT_MS, TimeUnit.MILLISECONDS).also {
                OffscreenDiag.log("offscreen", "stage=$stage elapsedMs=${(System.nanoTime() - started) / 1_000_000} ok=true")
            }
        } catch (_: TimeoutException) {
            future.cancel(true)
            OffscreenDiag.log("offscreen", "stage=$stage elapsedMs=${(System.nanoTime() - started) / 1_000_000} ok=false reason=timeout")
            null
        } catch (failure: Exception) {
            future.cancel(true)
            OffscreenDiag.log("offscreen", "stage=$stage elapsedMs=${(System.nanoTime() - started) / 1_000_000} ok=false reason=${failure.javaClass.simpleName}")
            null
        }
    }
}

internal sealed interface StaleAppliedCheck {
    data class Waiting(val elapsedMs: Long, val firstObservation: Boolean) : StaleAppliedCheck
    data class Failed(val elapsedMs: Long, val targetDisplayId: Int, val appliedDisplayId: Int) : StaleAppliedCheck
    data object Matched : StaleAppliedCheck
}

/** Short host-side verification window after the guest requests Activity recreation. */
internal class StaleAppliedWindowGate(private val verifyMillis: Long) {
    private var lease: SessionLease? = null
    private var windowId: String? = null
    private var sinceMs = 0L
    private var targetDisplayId = -1
    private var appliedDisplayId = -1

    init { require(verifyMillis > 0) }

    @Synchronized
    fun observe(lease: SessionLease, windowId: String, target: Int, applied: Int, nowMs: Long): StaleAppliedCheck {
        if (target > 0 && applied == target) {
            if (this.lease == lease) reset()
            return StaleAppliedCheck.Matched
        }
        val first = this.lease != lease || this.windowId != windowId ||
            this.targetDisplayId != target || sinceMs == 0L
        if (first) {
            this.lease = lease
            sinceMs = nowMs
        }
        this.windowId = windowId
        this.targetDisplayId = target
        this.appliedDisplayId = applied
        return check(lease, nowMs).let { if (it is StaleAppliedCheck.Waiting) it.copy(firstObservation = first) else it }
    }

    @Synchronized
    fun check(lease: SessionLease, nowMs: Long): StaleAppliedCheck {
        if (this.lease != lease || sinceMs == 0L) return StaleAppliedCheck.Matched
        val elapsed = (nowMs - sinceMs).coerceAtLeast(0)
        return if (elapsed >= verifyMillis) StaleAppliedCheck.Failed(elapsed, targetDisplayId, appliedDisplayId)
        else StaleAppliedCheck.Waiting(elapsed, false)
    }

    @Synchronized fun windowIdFor(lease: SessionLease): String? = windowId.takeIf { this.lease == lease }

    @Synchronized fun reset() {
        lease = null
        windowId = null
        sinceMs = 0
        targetDisplayId = -1
        appliedDisplayId = -1
    }
}

private const val BACKGROUND_VERIFY_DELAY_MS = 500L
private const val BACKGROUND_RECOVERY_DELAY_MS = 700L
private const val CONTENT_TREE_CHECK_INTERVAL_MS = 750L
private const val CONTENT_TREE_CHECK_TIMEOUT_MS = 1_500L
