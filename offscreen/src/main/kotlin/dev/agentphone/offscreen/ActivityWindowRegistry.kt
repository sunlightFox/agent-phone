package dev.agentphone.offscreen

import android.app.Activity
import android.os.Handler
import android.os.Looper
import dev.agentphone.bridge.SessionLease
import dev.agentphone.bridge.GuestWindowDeclaration
import dev.agentphone.bridge.ErrorCode
import dev.agentphone.bridge.PortResult
import dev.agentphone.contracts.AppId
import java.lang.ref.WeakReference
import java.util.UUID
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

internal class WindowBinding<T : Any> {
    private var expected: Pair<AppId, SessionLease>? = null
    private var expectedDisplayId: Int? = null
    private var target: WeakReference<T>? = null
    private var windowId: String? = null

    @Synchronized fun expect(appId: AppId, lease: SessionLease, displayId: Int? = null) {
        expected = appId to lease
        expectedDisplayId = displayId
        target = null
        windowId = null
    }

    @Synchronized fun register(appId: AppId, activity: T, epoch: Long? = null, displayId: Int? = null): String? {
        val (id, lease) = expected ?: return null
        if (id != appId || (epoch != null && epoch != lease.epoch)) return null
        if (expectedDisplayId?.let { displayId != it || it <= 0 } == true) return null
        if (target?.get() === activity) return windowId
        target = WeakReference(activity)
        return UUID.randomUUID().toString().also { windowId = it }
    }

    @Synchronized fun register(declaration: GuestWindowDeclaration, activity: T): Boolean {
        val (id, lease) = expected ?: return false
        if (id != declaration.appId || lease != declaration.lease) return false
        if (declaration.displayId <= 0 || expectedDisplayId != declaration.displayId) return false
        if (declaration.windowId.isBlank() || declaration.processId.isBlank()) return false
        target = WeakReference(activity)
        windowId = declaration.windowId
        return true
    }

    @Synchronized fun lookup(lease: SessionLease): Pair<T, String>? {
        if (expected?.second != lease) return null
        return (target?.get() ?: return null) to (windowId ?: return null)
    }

    @Synchronized fun unregister(activity: T): SessionLease? {
        if (target?.get() !== activity) return null
        target = null
        windowId = null
        return expected?.second
    }

    @Synchronized fun unregister(lease: SessionLease, id: String): Boolean {
        if (expected?.second != lease || windowId != id) return false
        target = null
        windowId = null
        return true
    }

    @Synchronized fun displayIdFor(lease: SessionLease): Int? =
        expectedDisplayId.takeIf { expected?.second == lease && target?.get() != null }

    @Synchronized fun clear(lease: SessionLease): T? {
        if (expected?.second != lease) return null
        expected = null
        expectedDisplayId = null
        val current = target?.get()
        target = null
        windowId = null
        return current
    }
}

class ActivityWindowRegistry : TargetWindowProbe {
    private val binding = WindowBinding<Activity>()
    private val main by lazy { Handler(Looper.getMainLooper()) }
    @Volatile private var blocked: SessionLease? = null
    var onDetach: ((SessionLease) -> Unit)? = null

    override fun expectWindow(appId: AppId, lease: SessionLease) {
        binding.expect(appId, lease)
        blocked = null
    }

    override fun expectWindow(appId: AppId, lease: SessionLease, expectedDisplayId: Int) {
        if (expectedDisplayId <= 0) {
            binding.expect(appId, lease, expectedDisplayId)
            blockInput(lease)
            return
        }
        binding.expect(appId, lease, expectedDisplayId)
        blocked = null
    }

    fun registerForCurrentSession(appId: AppId, activity: Activity, epoch: Long? = null): String? {
        val displayId = activity.window?.decorView?.display?.displayId ?: return null
        if (displayId <= 0) return null
        return binding.register(appId, activity, epoch, displayId)
    }

    /** Strict same-process adapter path. A declared ID is installed atomically with its Activity. */
    fun registerDeclaration(declaration: GuestWindowDeclaration, activity: Activity): PortResult<Unit> {
        val actualDisplay = activity.window?.decorView?.display?.displayId
        if (declaration.displayId <= 0 || actualDisplay != declaration.displayId) {
            return PortResult(code = ErrorCode.DISPLAY_REJECTED, message = "Guest Activity is not on the declared display")
        }
        if (declaration.windowId.isBlank() || declaration.processId.isBlank()) {
            return PortResult(code = ErrorCode.NOT_READY, message = "Window ID and process identity are required")
        }
        if (activity.isDestroyed || activity.isFinishing) {
            return PortResult(code = ErrorCode.NOT_READY, message = "Guest Activity is finishing")
        }
        return if (binding.register(declaration, activity)) PortResult(Unit)
        else PortResult(code = ErrorCode.SESSION_EXPIRED, message = "Window declaration does not match the active lease")
    }

    fun unregister(activity: Activity) = binding.unregister(activity)
    fun activityFor(lease: SessionLease) = binding.lookup(lease)?.first
    override fun windowIdFor(lease: SessionLease) = binding.lookup(lease)?.second
    override fun displayIdFor(lease: SessionLease) = binding.displayIdFor(lease)
    override fun acceptsInput(lease: SessionLease) = blocked != lease && binding.lookup(lease) != null

    fun unregisterWindow(lease: SessionLease, windowId: String): Boolean = binding.unregister(lease, windowId)

    override fun awaitTargetWindow(appId: AppId, lease: SessionLease, expectedDisplay: Int, timeoutMillis: Long): TargetWindow? {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis)
        var pollAttempt = 0
        while (System.nanoTime() < deadline && blocked != lease) {
            val window = onMain(minOf(250L, ((deadline - System.nanoTime()) / 1_000_000).coerceAtLeast(1))) {
                val (activity, windowId) = binding.lookup(lease) ?: return@onMain null
                val root = activity.window?.decorView ?: return@onMain null
                val display = root.display?.displayId ?: return@onMain null
                if (activity.isDestroyed || activity.isFinishing) return@onMain null
                if (display != expectedDisplay || (root.isAttachedToWindow && root.isLaidOut &&
                        root.windowToken != null && root.visibility == android.view.View.VISIBLE && root.width > 0 && root.height > 0)) {
                    TargetWindow(windowId, display)
                } else null
            }
            if (window != null && windowIdFor(lease) == window.windowId) return window
            Thread.sleep(waitPollDelayMs(pollAttempt++, TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime()), initialMs = 25, maxMs = 200))
        }
        return null
    }

    override fun blockInput(lease: SessionLease) { blocked = lease }
    override fun detachBridge(lease: SessionLease) { onMain(1_000) { onDetach?.invoke(lease) } }
    override fun closeTargetWindow(lease: SessionLease) {
        val target = binding.clear(lease) ?: return
        onMain(1_000) { target.finish() }
    }

    private fun <T> onMain(timeout: Long, block: () -> T): T? {
        if (Looper.myLooper() == Looper.getMainLooper()) return block()
        val task = FutureTask(block)
        main.post(task)
        return try { task.get(timeout, TimeUnit.MILLISECONDS) } catch (_: Exception) { null }
    }
}
