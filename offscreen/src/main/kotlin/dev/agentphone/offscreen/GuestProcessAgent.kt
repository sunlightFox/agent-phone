package dev.agentphone.offscreen

import android.app.Activity
import android.os.SystemClock
import android.os.IBinder
import android.os.Process
import android.view.InputDevice
import android.view.MotionEvent
import android.view.Window
import dev.agentphone.bridge.GuestWindowDeclaration
import dev.agentphone.bridge.GuestWindowInfo
import dev.agentphone.bridge.SessionId
import dev.agentphone.bridge.SessionLease
import dev.agentphone.contracts.AppId
import java.io.File
import java.lang.ref.WeakReference
import java.util.UUID
import java.util.concurrent.Executors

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
    private val takeoverSignalWriter = Executors.newSingleThreadExecutor { task ->
        Thread(task, "guest-takeover-signal").apply { isDaemon = true }
    }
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
    @Volatile private var userTouchPending = false

    @JvmStatic
    fun onGuestResumed(activity: Activity, guestPkg: String?, processName: String?, hostFiles: String?) {
        val files = hostFiles?.takeIf { it.isNotEmpty() }?.let(::File) ?: return
        OffscreenDiag.init(files)
        val name = guestPkg?.takeIf { it.isNotEmpty() } ?: return
        val entry = OffscreenConfig.entryForPkg(files, name)
        observeUserTouch(activity)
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
            if (lease != newLease) {
                userTouchPending = false
            }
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
        // Keep-alive proof after the system backgrounds the task: the
        // window goes invisible (isShown=false tree-wide) but must stay
        // attached with layout intact for in-process snapshot/click.
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
            val decor = activity.window?.decorView
            OffscreenDiag.log("offscreen", "stage=background_keepalive pkg=$pkg" +
                " attached=${decor?.isAttachedToWindow} decorShown=${decor?.isShown}" +
                " windowVisibility=${decor?.windowVisibility}" +
                " size=${decor?.width}x${decor?.height}" +
                " finishing=${activity.isFinishing} destroyed=${activity.isDestroyed}")
        }, 400)
        return ok
    }

    private fun leaseValid(candidate: SessionLease): Boolean {
        if (revoked) return false
        val current = synchronized(lock) { lease } ?: return false
        if (candidate != current) return false
        val files = hostFilesDir ?: return false
        val entry = OffscreenConfig.entryForPkg(files, pkg) ?: return false
        if (entry.epoch != candidate.epoch || entry.sessionId != candidate.sessionId.value) return false
        if (userTouchPending) {
            // A verified relayout onto the leased VD clears this guest-side race gate.
            if (entry.displayId > 0 && appliedDisplayId() == entry.displayId) userTouchPending = false
            else return false
        }
        return true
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
            // Not decor.isShown: backgrounded (moveTaskToBack) windows
            // report isShown=false while staying attached and operable
            // in-process; requiring it broke display proof and status
            // after every session_ready.
            attached = decor?.isAttachedToWindow == true &&
                decor.width > 0 && decor.height > 0,
        )
    }

    /** Agent actions use semantic View operations. Only real touchscreen MotionEvents reach this hook. */
    private fun observeUserTouch(activity: Activity) {
        val window = runCatching { activity.window }.getOrNull() ?: return
        val callback = runCatching { window.callback }.getOrNull() ?: return
        if (callback is TouchObservingCallback) return
        runCatching {
            window.callback = TouchObservingCallback(callback) { event ->
                if (event.actionMasked == MotionEvent.ACTION_DOWN && event.isFromSource(InputDevice.SOURCE_TOUCHSCREEN)) {
                    val signal = synchronized(lock) {
                        val currentLease = lease
                        val id = appId
                        val files = hostFilesDir
                        if (currentLease != null && id != null && files != null && !revoked) {
                            val uptime = SystemClock.elapsedRealtime()
                            userTouchPending = true
                            Triple(files, id.value, currentLease.epoch to uptime)
                        } else null
                    }
                    signal?.let { (files, id, leaseAndTime) ->
                        runCatching { takeoverSignalWriter.execute {
                            GuestTakeoverSignal.record(files, id, leaseAndTime.first, leaseAndTime.second)
                        } }
                    }
                }
            }
        }
    }

    private class TouchObservingCallback(
        private val delegate: Window.Callback,
        private val onTouch: (MotionEvent) -> Unit,
    ) : Window.Callback by delegate {
        override fun dispatchTouchEvent(event: MotionEvent): Boolean {
            runCatching { onTouch(event) }
            return delegate.dispatchTouchEvent(event)
        }
    }

    /** bcore OffscreenDisplay.lastAppliedDisplay, reflective (no module dep). */
    private fun appliedDisplayId(): Int = try {
        Class.forName("top.niunaijun.blackbox.fake.service.OffscreenDisplay")
            .getField("lastAppliedDisplay").getInt(null)
    } catch (_: Throwable) {
        -1
    }
}
