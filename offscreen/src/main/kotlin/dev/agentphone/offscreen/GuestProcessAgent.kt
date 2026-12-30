package dev.agentphone.offscreen

import android.app.Activity
import android.os.SystemClock
import android.os.IBinder
import android.os.Process
import android.os.Handler
import android.os.Looper
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.Window
import dev.agentphone.bridge.GuestWindowDeclaration
import dev.agentphone.bridge.GuestWindowInfo
import dev.agentphone.bridge.SessionId
import dev.agentphone.bridge.SessionLease
import dev.agentphone.contracts.AppId
import java.io.File
import java.lang.ref.WeakReference
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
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
    private val rebuildBudget = WindowRebuildBudget(maxAttempts = 2)
    @Volatile private var revoked = false
    @Volatile private var userTouchPending = false

    @JvmStatic
    fun onGuestResumed(activity: Activity, guestPkg: String?, processName: String?, hostFiles: String?) {
        val files = hostFiles?.takeIf { it.isNotEmpty() }?.let(::File) ?: return
        OffscreenDiag.init(files)
        val name = guestPkg?.takeIf { it.isNotEmpty() } ?: return
        // AK-1 S0: guest-side segment stamps (elapsedRealtime). First
        // pre-draw of each Activity instance approximates first frame;
        // host VD frame/content-ready stamps are in SessionCoordinator.
        OffscreenDiag.log("offscreen", "stage=cold_resumed pkg=$name" +
            " t=${SystemClock.elapsedRealtime()} process=$processName" +
            " activity=${activity.javaClass.name}")
        observeFirstDraw(activity, name)
        val entry = OffscreenConfig.entryForPkg(files, name)
        observeUserTouch(activity)
        var rebuildAttempt: Int? = null
        var activeEntry: OffscreenConfig.Entry? = null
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
                windowId = null
                appId = null
                displayId = -1
                activityRef = WeakReference(activity)
                rebuildBudget.clear()
                return
            }
            // A lifecycle callback can be queued while the host replaces the
            // config. Never let a declaration from that callback install a
            // lease that is no longer the file's current generation.
            if (OffscreenConfig.entryForPkg(files, name) != entry) {
                OffscreenDiag.log("offscreen", "stage=guest_window_declare_rejected pkg=$name" +
                    " reason=stale_config epoch=${entry.epoch} display=${entry.displayId}")
                return
            }
            val newLease = SessionLease(SessionId(entry.sessionId), entry.epoch)
            if (revoked && lease == newLease) {
                OffscreenDiag.log("offscreen", "stage=guest_window_declare_rejected pkg=$name" +
                    " reason=revoked_lease epoch=${newLease.epoch}")
                return
            }
            val sameActivity = activityRef?.get() === activity
            activityRef = WeakReference(activity)
            if (lease != newLease) {
                userTouchPending = false
            }
            if (!sameActivity || windowId == null || lease != newLease)
                windowId = UUID.randomUUID().toString()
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
                    onRevoke = { revokedLease -> onLeaseRevoked(revokedLease) },
                )
                binder = GuestBinder { synchronized(lock) { endpoint } }
                OffscreenDiag.log("offscreen", "stage=guest_agent_register pkg=$name" +
                    " display=${entry.displayId} epoch=${entry.epoch} process=$processId")
            }
            activeEntry = entry
            val declaration = declarationLocked() ?: return
            val declared = endpoint?.declare(declaration)
            val applied = appliedDisplayId()
            OffscreenDiag.log("offscreen", "stage=guest_window_declare pkg=$name" +
                " window=${declaration.windowId} display=${declaration.displayId}" +
                " applied=$applied ok=${declared?.isSuccess}")
            when (val decision = rebuildBudget.request(newLease, declaration.displayId, applied)) {
                is WindowRebuildDecision.Rebuild -> {
                    rebuildAttempt = decision.attempt
                    OffscreenDiag.log("offscreen", "stage=window_rebuild_attempt pkg=$name" +
                        " epoch=${newLease.epoch} attempt=${decision.attempt}/${decision.maxAttempts}" +
                        " applied=$applied target=${declaration.displayId} window=${declaration.windowId}")
                }
                is WindowRebuildDecision.Exhausted -> {
                    OffscreenDiag.log("offscreen", "stage=window_rebuild_exhausted pkg=$name" +
                        " epoch=${newLease.epoch} attempts=${decision.attempts}" +
                        " applied=$applied target=${declaration.displayId} window=${declaration.windowId}")
                }
                WindowRebuildDecision.Matched -> Unit
            }
        }
        val currentEntry = activeEntry
        if (rebuildAttempt != null && currentEntry != null) {
            val activeLease = SessionLease(SessionId(currentEntry.sessionId), currentEntry.epoch)
            postWindowRebuild(activity, files, currentEntry, activeLease, rebuildAttempt, requireAgentLease = true)
        }
    }

    /** Called reflectively by the window-session proxy when a relayout sees an old applied lease. */
    @JvmStatic
    fun requestWindowRebuildForStaleConfig(
        guestPkg: String?, appIdValue: String?, epoch: Long, sessionId: String?,
        targetDisplay: Int, appliedDisplay: Int,
    ) {
        if (guestPkg.isNullOrBlank() || appIdValue.isNullOrBlank() || sessionId.isNullOrBlank() ||
            epoch <= 0 || targetDisplay <= 0 || targetDisplay == appliedDisplay) return
        val pair = synchronized(lock) {
            if (pkg != guestPkg) return
            val files = hostFilesDir ?: return
            val activity = activityRef?.get() ?: return
            files to activity
        }
        val entry = OffscreenConfig.Entry(guestPkg, targetDisplay, epoch, sessionId, appIdValue)
        val requestedLease = SessionLease(SessionId(sessionId), epoch)
        when (val decision = rebuildBudget.request(requestedLease, targetDisplay, appliedDisplay)) {
            is WindowRebuildDecision.Rebuild -> {
                OffscreenDiag.log("offscreen", "stage=window_rebuild_attempt pkg=$guestPkg source=relayout" +
                    " epoch=$epoch attempt=${decision.attempt}/${decision.maxAttempts}" +
                    " applied=$appliedDisplay target=$targetDisplay")
                postWindowRebuild(pair.second, pair.first, entry, requestedLease,
                    decision.attempt, requireAgentLease = false)
            }
            is WindowRebuildDecision.Exhausted -> OffscreenDiag.log("offscreen",
                "stage=window_rebuild_exhausted pkg=$guestPkg source=relayout epoch=$epoch" +
                    " attempts=${decision.attempts} applied=$appliedDisplay target=$targetDisplay")
            WindowRebuildDecision.Matched -> Unit
        }
    }

    private fun postWindowRebuild(
        activity: Activity, files: File, entry: OffscreenConfig.Entry, requestedLease: SessionLease,
        attempt: Int, requireAgentLease: Boolean,
    ) {
        val started = SystemClock.elapsedRealtime()
        val posted = android.os.Handler(android.os.Looper.getMainLooper()).post {
            val current = OffscreenConfig.entryForPkg(files, entry.pkg)
            val stillCurrent = synchronized(lock) {
                activityRef?.get() === activity && current == entry &&
                    (!requireAgentLease || (!revoked && lease == requestedLease))
            }
            val accepted = if (stillCurrent && !activity.isFinishing && !activity.isDestroyed) {
                runCatching { activity.recreate(); true }.getOrDefault(false)
            } else false
            OffscreenDiag.log("offscreen", "stage=window_rebuild_result pkg=${entry.pkg}" +
                " epoch=${entry.epoch} attempt=$attempt posted=true accepted=$accepted" +
                " stillCurrent=$stillCurrent elapsedMs=${SystemClock.elapsedRealtime() - started}")
        }
        if (!posted) OffscreenDiag.log("offscreen", "stage=window_rebuild_result pkg=${entry.pkg}" +
            " epoch=${entry.epoch} attempt=$attempt posted=false accepted=false")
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
        android.os.Handler(android.os.Looper.getMainLooper()).post { activity.recreate() }
        OffscreenDiag.log("offscreen", "stage=guest_recreate pkg=$pkg")
        return true
    }

    @JvmStatic
    fun moveTopTaskToBack(): Boolean {
        val activity = synchronized(lock) { activityRef?.get() } ?: return false
        val before = windowInfo()
        OffscreenDiag.log("offscreen", "stage=background_before pkg=$pkg" +
            " ${ContentReadinessPolicy.describe(before)}" +
            " applied=${before?.appliedDisplayId} decor=${before?.decorDisplayId}" +
            " windowVisibility=${activity.window?.decorView?.windowVisibility}")
        val beforeVisibility = activity.window?.decorView?.windowVisibility
        val ok = activity.moveTaskToBack(true)
        OffscreenDiag.log("offscreen", "stage=background_action pkg=$pkg method=moveTaskToBack ok=$ok")
        // Check once after lifecycle callbacks settle. Some apps remove
        // content on pause/stop, leaving an attached framework-only decor.
        Handler(Looper.getMainLooper()).postDelayed({
            // Keep-alive: system marks decor INVISIBLE when task goes to
            // back; re-assert so hierarchy stays laid out/operable on VD.
            activity.window?.decorView?.let { decor ->
                if (decor.visibility != View.VISIBLE) {
                    decor.visibility = View.VISIBLE
                    decor.requestLayout()
                }
            }
            val after = windowInfo()
            val decor = activity.window?.decorView
            val intact = ContentReadinessPolicy.isReady(after)
            val afterVisibility = decor?.windowVisibility
            if (beforeVisibility != afterVisibility) {
                OffscreenDiag.log("offscreen", "stage=guest_window_visibility event=changed" +
                    " activity=${activity.javaClass.name} from=$beforeVisibility to=$afterVisibility")
            }
            OffscreenDiag.log("offscreen", "stage=background_after pkg=$pkg" +
                " ${ContentReadinessPolicy.describe(after)}" +
                " applied=${after?.appliedDisplayId} decor=${after?.decorDisplayId}" +
                " windowVisibility=${decor?.windowVisibility} decorShown=${decor?.isShown}" +
                " finishing=${activity.isFinishing} destroyed=${activity.isDestroyed}" +
                " treeIntact=$intact")
            if (!intact) OffscreenDiag.log("offscreen", "stage=background_tree_collapse pkg=$pkg" +
                " recovery=host_reveal_restore reason=avoid_foreground_screen_steal")
        }, 450)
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

    private fun onLeaseRevoked(revokedLease: SessionLease) {
        val packageName = synchronized(lock) {
            if (lease != revokedLease) return
            revoked = true
            endpoint = null
            binder = null
            windowId = null
            appId = null
            displayId = -1
            processId = ""
            rebuildBudget.clear()
            pkg
        }
        runCatching {
            Class.forName("top.niunaijun.blackbox.fake.service.IWindowSessionProxy")
                .getMethod("clearAppliedForLease", String::class.java, Long::class.javaPrimitiveType!!, String::class.java)
                .invoke(null, packageName, revokedLease.epoch, revokedLease.sessionId.value)
        }
        OffscreenDiag.log("offscreen", "stage=guest_lease_revoked pkg=$packageName" +
            " epoch=${revokedLease.epoch} session=${revokedLease.sessionId.value}")
    }

    private fun declarationLocked(): GuestWindowDeclaration? {
        val currentLease = lease ?: return null
        val id = appId ?: return null
        val window = windowId ?: return null
        if (displayId <= 0) return null
        return GuestWindowDeclaration(id, currentLease, displayId, window, processId)
    }

    private fun windowInfo(): GuestWindowInfo? {
        val pair = synchronized(lock) {
            val declaration = declarationLocked() ?: return null
            val activity = activityRef?.get() ?: return null
            if (activity.isFinishing || activity.isDestroyed) return null
            declaration to activity
        }
        val (declaration, activity) = pair
        val decor = activity.window?.decorView ?: return null
        val summary = hierarchySummary(activity)
        return GuestWindowInfo(
            declaration = declaration,
            appliedDisplayId = appliedDisplayId(),
            decorDisplayId = decor.display?.displayId ?: -1,
            // Window visibility is independent from an attached, populated
            // hierarchy. Content readiness is checked separately.
            attached = decor.isAttachedToWindow && decor.width > 0 && decor.height > 0,
            activityClass = activity.javaClass.name,
            decorWidth = decor.width,
            decorHeight = decor.height,
            treeNodeCount = summary.treeNodeCount,
            visibleChainNodeCount = summary.visibleChainNodeCount,
            contentPresent = summary.contentPresent,
            contentNodeCount = summary.contentNodeCount,
        )
    }

    private data class HierarchySummary(
        val treeNodeCount: Int = 0,
        val visibleChainNodeCount: Int = 0,
        val contentPresent: Boolean = false,
        val contentNodeCount: Int = 0,
    )

    /** View traversal is marshalled to the guest UI thread before publishing window evidence. */
    private fun hierarchySummary(activity: Activity): HierarchySummary {
        fun capture(): HierarchySummary {
            val decor = activity.window?.decorView ?: return HierarchySummary()
            val content = decor.findViewById<View>(android.R.id.content) as? ViewGroup
            val counts = BoundedHierarchySummary.count(
                root = decor,
                contentRoot = content,
                childCount = { view -> (view as? ViewGroup)?.childCount ?: 0 },
                childAt = { view, index -> (view as ViewGroup).getChildAt(index) },
                isVisible = { view -> view.visibility == View.VISIBLE },
                isLaidOut = { view -> view.width > 0 && view.height > 0 },
            )
            return HierarchySummary(
                treeNodeCount = counts.treeNodeCount,
                visibleChainNodeCount = counts.visibleChainNodeCount,
                contentPresent = counts.contentPresent,
                contentNodeCount = counts.contentNodeCount,
            )
        }

        if (Looper.myLooper() == Looper.getMainLooper()) return capture()
        val task = FutureTask(::capture)
        val handler = Handler(Looper.getMainLooper())
        if (!handler.post(task)) return HierarchySummary()
        return try {
            task.get(HIERARCHY_UI_WAIT_MS, TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
            handler.removeCallbacks(task)
            task.cancel(false)
            Thread.currentThread().interrupt()
            HierarchySummary()
        } catch (_: Exception) {
            handler.removeCallbacks(task)
            task.cancel(false)
            HierarchySummary()
        }
    }

    /** Agent actions use semantic View operations. Only real touchscreen MotionEvents reach this hook. */
    private val firstDrawObserved =
        java.util.Collections.newSetFromMap(java.util.WeakHashMap<Activity, Boolean>())

    private fun observeFirstDraw(activity: Activity, pkg: String) {
        synchronized(firstDrawObserved) {
            if (!firstDrawObserved.add(activity)) return
        }
        val decor = activity.window?.decorView ?: return
        decor.viewTreeObserver.addOnPreDrawListener(
            object : android.view.ViewTreeObserver.OnPreDrawListener {
                override fun onPreDraw(): Boolean {
                    decor.viewTreeObserver.removeOnPreDrawListener(this)
                    OffscreenDiag.log("offscreen", "stage=cold_first_draw pkg=$pkg" +
                        " t=${SystemClock.elapsedRealtime()}" +
                        " activity=${activity.javaClass.name}" +
                        " w=${decor.width} h=${decor.height}")
                    return true
                }
            })
    }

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

internal const val HIERARCHY_UI_WAIT_MS = 250L

/** Bounded per-lease recovery for an Activity whose IWindow was added to an old display. */
internal class WindowRebuildBudget(private val maxAttempts: Int) {
    private var currentLease: SessionLease? = null
    private var currentTarget = -1
    private var attempts = 0

    init { require(maxAttempts > 0) }

    @Synchronized
    fun request(lease: SessionLease, targetDisplay: Int, appliedDisplay: Int): WindowRebuildDecision {
        if (targetDisplay >= 0 && appliedDisplay == targetDisplay) {
            currentLease = lease
            currentTarget = targetDisplay
            attempts = 0
            return WindowRebuildDecision.Matched
        }
        if (currentLease != lease) {
            currentLease = lease
            currentTarget = targetDisplay
            attempts = 0
        } else if (currentTarget != targetDisplay) {
            currentTarget = targetDisplay
            attempts = 0
        }
        if (attempts >= maxAttempts) return WindowRebuildDecision.Exhausted(attempts)
        attempts++
        return WindowRebuildDecision.Rebuild(attempts, maxAttempts)
    }

    @Synchronized fun clear() {
        currentLease = null
        currentTarget = -1
        attempts = 0
    }
}

internal sealed interface WindowRebuildDecision {
    data object Matched : WindowRebuildDecision
    data class Rebuild(val attempt: Int, val maxAttempts: Int) : WindowRebuildDecision
    data class Exhausted(val attempts: Int) : WindowRebuildDecision
}
