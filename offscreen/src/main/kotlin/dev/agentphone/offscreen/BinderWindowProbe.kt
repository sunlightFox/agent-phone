package dev.agentphone.offscreen

import android.os.IBinder
import dev.agentphone.bridge.GuestWindowInfo
import dev.agentphone.bridge.SessionInfo
import dev.agentphone.bridge.SessionLease
import dev.agentphone.contracts.AppId
import java.io.File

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
        OffscreenDiag.log("offscreen", "stage=expect_window app=$appId display=$expectedDisplayId epoch=${lease.epoch}")
    }

    override fun awaitTargetWindow(appId: AppId, lease: SessionLease, expectedDisplay: Int, timeoutMillis: Long): TargetWindow? {
        val deadline = System.nanoTime() + timeoutMillis * 1_000_000L
        var loggedWaiting = false
        while (System.nanoTime() < deadline && blocked != lease) {
            val info = poll(appId, lease, force = true)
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
            Thread.sleep(50)
        }
        OffscreenDiag.log("offscreen", "stage=window_timeout app=$appId display=$expectedDisplay" +
            " lastInfo=${lastInfo?.let { "applied=${it.appliedDisplayId} decor=${it.decorDisplayId}" } ?: "none"}")
        return null
    }

    override fun acceptsInput(lease: SessionLease): Boolean =
        blocked != lease && synchronized(lock) { expectedLease == lease && channel != null }

    override fun windowIdFor(lease: SessionLease): String? {
        val app = synchronized(lock) { expectedApp } ?: return null
        if (synchronized(lock) { expectedLease } != lease) return null
        return poll(app, lease, force = false)?.declaration?.windowId
    }

    override fun displayIdFor(lease: SessionLease): Int? {
        val app = synchronized(lock) { expectedApp } ?: return null
        if (synchronized(lock) { expectedLease } != lease) return null
        val info = poll(app, lease, force = false) ?: return null
        return if (isOnLeasedDisplay(info, expectedDisplay)) expectedDisplay else info.appliedDisplayId
    }

    override fun blockInput(lease: SessionLease) { blocked = lease }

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
