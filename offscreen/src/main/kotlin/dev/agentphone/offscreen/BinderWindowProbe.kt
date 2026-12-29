package dev.agentphone.offscreen

import android.os.IBinder
import dev.agentphone.bridge.ErrorCode
import dev.agentphone.bridge.GuestWindowInfo
import dev.agentphone.bridge.PortResult
import dev.agentphone.bridge.SessionInfo
import dev.agentphone.bridge.SessionLease
import dev.agentphone.contracts.AppId
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Host-side window probe for the bcore guest process. Polls the guest
 * control binder (fetched through the engine) for its window
 * declaration; READY requires the declaration to match the lease AND
 * proof the window actually landed on the leased VirtualDisplay
 * (appliedDisplayId from the guest window-session redirect, or decor
 * on the VD). No foreground fallback: a window that stayed on the
 * physical screen never becomes READY.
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
    @Volatile private var blocked: SessionLease? = null
    @Volatile private var lastInfo: GuestWindowInfo? = null
    @Volatile private var lastPollMs: Long = 0
    @Volatile private var crashLogOffset: Long = -1
    @Volatile private var failure: PortResult<Nothing>? = null
    @Volatile private var sawWindowInfo: Boolean = false
    @Volatile private var lastTakeoverTouchMs: Long = 0

    override fun expectWindow(appId: AppId, lease: SessionLease, expectedDisplayId: Int) {
        synchronized(lock) {
            expectedApp = appId
            expectedLease = lease
            expectedDisplay = expectedDisplayId
            channel = null
            channelBinder = null
            lastInfo = null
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
        while (System.nanoTime() < deadline && blocked != lease) {
            val crash = crashSinceLaunch(appId)
            if (crash != null) {
                failure = PortResult(code = ErrorCode.GUEST_CRASHED,
                    message = "guest 主进程在打开期间崩溃/死亡，快速失败不等窗口超时：$crash" +
                        "（查 logs/engine.log 的 exit_reason 归因）")
                OffscreenDiag.log("offscreen", "stage=window_guest_crashed app=$appId line=$crash")
                return null
            }
            val info = poll(appId, lease, force = true)
            if (info != null) sawWindowInfo = true
            val currentChannel = synchronized(lock) { channel }
            // Binder death only proves a crash after the guest once
            // answered: before endpoint registration a transact can
            // fail transiently and mark the channel dead. Pre-window
            // crashes are caught by the engine.log crash watch above.
            if (info == null && sawWindowInfo && currentChannel != null && currentChannel.isDead()) {
                failure = PortResult(code = ErrorCode.GUEST_CRASHED,
                    message = "guest 控制 Binder 已死亡（主进程崩溃/被杀），快速失败不等窗口超时" +
                        "（查 logs/engine.log 的 guest_crash/process_died/exit_reason）")
                OffscreenDiag.log("offscreen", "stage=window_binder_dead app=$appId")
                return null
            }
            if (info != null && isOnLeasedDisplay(info, expectedDisplay)) {
                val declared = synchronized(lock) { channel }?.declareWindow(info.declaration)
                OffscreenDiag.log("offscreen", "stage=window_ready app=$appId" +
                    " window=${info.declaration.windowId} display=$expectedDisplay" +
                    " applied=${info.appliedDisplayId} decor=${info.decorDisplayId}" +
                    " attached=${info.attached} declareOk=${declared?.isSuccess}")
                if (declared?.isSuccess == true) return TargetWindow(info.declaration.windowId, expectedDisplay)
            } else if (!loggedWaiting) {
                loggedWaiting = true
                OffscreenDiag.log("offscreen", "stage=window_wait app=$appId display=$expectedDisplay" +
                    " info=${info?.let { "applied=${it.appliedDisplayId} decor=${it.decorDisplayId} attached=${it.attached}" } ?: "none"}")
            }
            val remainingMs = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime())
            try {
                // Avoid a fixed-rate Binder poll during slow Activity creation,
                // while keeping the original timeout as the hard upper bound.
                Thread.sleep(waitPollDelayMs(pollAttempt++, remainingMs, initialMs = 50, maxMs = 250))
            } catch (failure: InterruptedException) {
                Thread.currentThread().interrupt()
                throw failure
            }
        }
        OffscreenDiag.log("offscreen", "stage=window_timeout app=$appId display=$expectedDisplay" +
            " lastInfo=${lastInfo?.let { "applied=${it.appliedDisplayId} decor=${it.decorDisplayId}" } ?: "none"}")
        return null
    }

    override fun acceptsInput(lease: SessionLease): Boolean =
        blocked != lease && synchronized(lock) { expectedLease == lease && channel != null }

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
        val info = poll(app, lease, force = true)
        val touched = consumeUserTouch(app, lease)
        val defaultForeground = guestOnDefaultDisplay(app) == true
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
        poll(app, lease, force = true)
        return when (guestOnDefaultDisplay(app)) {
            true -> GuestForegroundState.USER_VISIBLE
            false -> GuestForegroundState.BACKGROUND
            null -> GuestForegroundState.UNKNOWN
        }
    }

    override fun takeOverToForeground(lease: SessionLease): Boolean {
        val app = synchronized(lock) { expectedApp } ?: return false
        if (synchronized(lock) { expectedLease } != lease) return false
        if (guestOnDefaultDisplay(app) != true) return false
        val info = lastInfo
        if (info?.declaration?.lease == lease && info.appliedDisplayId == 0) return true
        val ok = runCatching { revealForeground(app) }.getOrDefault(false)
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
            Triple(app, display, expectedLease)
        }
        val ok = runCatching { restoreOffscreen(pair.first, requireNotNull(pair.third), pair.second) }.getOrDefault(false)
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
            val backgrounded = runCatching { backgroundGuest(app) }.getOrDefault(false)
            OffscreenDiag.log("offscreen", "stage=session_window_close app=$app" +
                " configCleared=$cleared backgrounded=$backgrounded")
        }
        synchronized(lock) {
            if (expectedLease == lease) {
                expectedApp = null; expectedLease = null; expectedDisplay = -1
                channel = null; channelBinder = null; lastInfo = null
            }
        }
    }

    /** Move guest task behind the user's task after READY (shortest flash). */
    override fun backgroundGuest(lease: SessionLease): Boolean {
        val app = synchronized(lock) { expectedApp } ?: return false
        if (synchronized(lock) { expectedLease } != lease) return false
        val ok = runCatching { backgroundGuest(app) }.getOrDefault(false)
        OffscreenDiag.log("offscreen", "stage=background_guest app=$app ok=$ok")
        return ok
    }

    private fun isOnLeasedDisplay(info: GuestWindowInfo, display: Int): Boolean =
        info.declaration.displayId == display &&
            (info.appliedDisplayId == display || info.decorDisplayId == display) &&
            info.attached

    private fun poll(appId: AppId, lease: SessionLease, force: Boolean): GuestWindowInfo? {
        val now = System.currentTimeMillis()
        if (!force && now - lastPollMs < 200) return lastInfo
        lastPollMs = now
        val binder = runCatching { binderProvider(appId) }.getOrNull()
        if (binder == null) return null.also { lastInfo = null }
        val current = synchronized(lock) {
            if (channel == null || channelBinder !== binder) {
                channelBinder = binder
                channel = BinderGuestUiChannel(binder, sessionProvider).also(onChannel)
                OffscreenDiag.log("offscreen", "stage=guest_channel_attached app=$appId")
            }
            channel
        } ?: return null
        val info = current.queryWindowInfo(lease, 1_000)
        val valid = info?.takeIf {
            it.declaration.appId == appId && it.declaration.lease == lease &&
                it.declaration.windowId.isNotBlank() && it.declaration.processId.isNotBlank()
        }
        lastInfo = valid
        return valid
    }
}
