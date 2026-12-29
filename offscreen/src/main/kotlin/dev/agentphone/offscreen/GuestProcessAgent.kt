package dev.agentphone.offscreen

import android.app.Activity
import android.os.IBinder
import android.os.Process
import dev.agentphone.bridge.GuestWindowDeclaration
import dev.agentphone.bridge.GuestWindowInfo
import dev.agentphone.bridge.SessionId
import dev.agentphone.bridge.SessionLease
import dev.agentphone.contracts.AppId
import java.io.File
import java.lang.ref.WeakReference
import java.util.UUID

/**
 * Guest-process control endpoint registration. Called reflectively by
 * bcore GuestActivityEvidence on every guest Activity resume/destroy
 * (bcore must not depend on this module). When an offscreen config
 * targets this guest package, builds a GuestViewBridge over the real
 * guest Activity and exposes it through the Binder channel the host
 * fetches via IBActivityThread.guestUiBinder(). Read-tree/click/input
 * therefore execute in the guest process on the redirected window.
 */
object GuestProcessAgent {
    private val lock = Any()
    private var activityRef: WeakReference<Activity>? = null
    private var windowId: String? = null
    private var endpoint: GuestEndpoint? = null
    private var binder: GuestBinder? = null
    private var lease: SessionLease? = null
    private var appId: AppId? = null
    private var displayId: Int = -1
    private var processId: String = ""
    private var pkg: String = ""
    private var hostFilesDir: File? = null
    @Volatile private var revoked = false

    @JvmStatic
    fun onGuestResumed(activity: Activity, guestPkg: String?, processName: String?, hostFiles: String?) {
        val files = hostFiles?.takeIf { it.isNotEmpty() }?.let(::File) ?: return
        OffscreenDiag.init(files)
        val name = guestPkg?.takeIf { it.isNotEmpty() } ?: return
        val entry = OffscreenConfig.entryForPkg(files, name)
        synchronized(lock) {
            hostFilesDir = files
            pkg = name
            processId = "${processName ?: name}:${Process.myPid()}"
            if (entry == null) {
                // Manual foreground guest: no offscreen endpoint.
                if (endpoint != null) {
                    OffscreenDiag.log("offscreen", "stage=guest_agent_unregister pkg=$name reason=no_config")
                }
                endpoint = null; binder = null; lease = null; revoked = true
                activityRef = WeakReference(activity)
                return
            }
            val newLease = SessionLease(SessionId(entry.sessionId), entry.epoch)
            val sameActivity = activityRef?.get() === activity
            activityRef = WeakReference(activity)
            if (!sameActivity || windowId == null) windowId = UUID.randomUUID().toString()
            if (lease != newLease || endpoint == null) {
                lease = newLease
                appId = runCatching { AppId(entry.appId) }.getOrNull()
                displayId = entry.displayId
                revoked = false
                val bridge = GuestViewBridge(
                    activityProvider = { synchronized(lock) { activityRef?.get() } },
                    leaseProvider = { synchronized(lock) { lease } },
                    isLeaseValid = { candidate -> leaseValid(candidate) },
                    windowIdProvider = { synchronized(lock) { windowId } },
                    // Decor display may report the default display; the
                    // applied-display proof is reported via windowInfo.
                    expectedDisplay = { null },
                )
                endpoint = GuestEndpoint(
                    appId = requireNotNull(appId),
                    lease = newLease,
                    displayId = entry.displayId,
                    processId = processId,
                    guest = bridge,
                    activeWindow = { synchronized(lock) { windowId?.takeIf { activityRef?.get() != null } } },
                    isLeaseValid = { candidate -> leaseValid(candidate) },
                    infoProvider = { windowInfo() },
                )
                binder = GuestBinder { synchronized(lock) { endpoint } }
                OffscreenDiag.log("offscreen", "stage=guest_agent_register pkg=$name" +
                    " display=${entry.displayId} epoch=${entry.epoch} process=$processId")
            }
            val declaration = declarationLocked() ?: return
            val declared = endpoint?.declare(declaration)
            OffscreenDiag.log("offscreen", "stage=guest_window_declare pkg=$name" +
                " window=${declaration.windowId} display=${declaration.displayId}" +
                " applied=${appliedDisplayId()} ok=${declared?.isSuccess}")
        }
    }

    @JvmStatic
    fun onGuestDestroyed(activity: Activity, guestPkg: String?, processName: String?, hostFiles: String?) {
        synchronized(lock) {
            if (activityRef?.get() === activity) {
                activityRef = null
                windowId = null
                OffscreenDiag.log("offscreen", "stage=guest_window_gone pkg=$pkg")
            }
        }
    }

    @JvmStatic
    fun binder(): IBinder? = synchronized(lock) { binder?.takeIf { !revoked } }

    @JvmStatic
    fun recreateTopActivity(): Boolean {
        val activity = synchronized(lock) { activityRef?.get() } ?: return false
        if (activity.isFinishing || activity.isDestroyed) return false
        activity.runOnUiThread { activity.recreate() }
        OffscreenDiag.log("offscreen", "stage=guest_recreate pkg=$pkg")
        return true
    }

    @JvmStatic
    fun moveTopTaskToBack(): Boolean {
        val activity = synchronized(lock) { activityRef?.get() } ?: return false
        val ok = activity.moveTaskToBack(true)
        OffscreenDiag.log("offscreen", "stage=guest_move_task_to_back pkg=$pkg ok=$ok")
        return ok
    }

    private fun leaseValid(candidate: SessionLease): Boolean {
        if (revoked) return false
        val current = synchronized(lock) { lease } ?: return false
        if (candidate != current) return false
        val files = hostFilesDir ?: return false
        val entry = OffscreenConfig.entryForPkg(files, pkg) ?: return false
        return entry.epoch == candidate.epoch && entry.sessionId == candidate.sessionId.value
    }

    private fun declarationLocked(): GuestWindowDeclaration? {
        val currentLease = lease ?: return null
        val id = appId ?: return null
        val window = windowId ?: return null
        if (displayId <= 0) return null
        return GuestWindowDeclaration(id, currentLease, displayId, window, processId)
    }

    private fun windowInfo(): GuestWindowInfo? = synchronized(lock) {
        val declaration = declarationLocked() ?: return null
        val activity = activityRef?.get() ?: return null
        if (activity.isFinishing || activity.isDestroyed) return null
        val decor = activity.window?.decorView
        GuestWindowInfo(
            declaration = declaration,
            appliedDisplayId = appliedDisplayId(),
            decorDisplayId = decor?.display?.displayId ?: -1,
            attached = decor?.isAttachedToWindow == true && decor.isShown &&
                decor.width > 0 && decor.height > 0,
        )
    }

    /** bcore OffscreenDisplay.lastAppliedDisplay, reflective (no module dep). */
    private fun appliedDisplayId(): Int = try {
        Class.forName("top.niunaijun.blackbox.fake.service.OffscreenDisplay")
            .getField("lastAppliedDisplay").getInt(null)
    } catch (_: Throwable) {
        -1
    }
}
