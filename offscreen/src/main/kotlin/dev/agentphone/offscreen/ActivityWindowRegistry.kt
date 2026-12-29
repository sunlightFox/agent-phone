package dev.agentphone.offscreen

import android.app.Activity
import android.os.Handler
import android.os.Looper
import dev.agentphone.bridge.SessionLease
import dev.agentphone.contracts.AppId
import java.lang.ref.WeakReference
import java.util.concurrent.TimeUnit
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeoutException

/** In-process registration point for an engine/guest Activity lifecycle adapter. */
class ActivityWindowRegistry : TargetWindowProbe {
    private data class Entry(val appId: AppId, val lease: SessionLease, val activity: WeakReference<Activity>, val windowId: String)
    private val monitor = Object()
    private val main = Handler(Looper.getMainLooper())
    private var entry: Entry? = null
    private val blocked = mutableSetOf<SessionLease>()
    private val detached = mutableSetOf<SessionLease>()

    fun register(appId: AppId, lease: SessionLease, activity: Activity, windowId: String) = synchronized(monitor) {
        entry = Entry(appId, lease, WeakReference(activity), windowId)
    }
    fun unregister(lease: SessionLease) = synchronized(monitor) { if (entry?.lease == lease) entry = null }
    fun acceptsInput(lease: SessionLease): Boolean = synchronized(monitor) { entry?.lease == lease && lease !in blocked && lease !in detached }
    override fun awaitTargetWindow(appId: AppId, lease: SessionLease, expectedDisplay: Int, timeoutMillis: Long): TargetWindow? {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis)
        while (System.nanoTime() < deadline) {
            val current = synchronized(monitor) { entry }
            val activity = current?.activity?.get()
            if (current?.appId == appId && current.lease == lease && activity != null && !activity.isFinishing) {
                val displayId = try {
                    if (Looper.myLooper() == Looper.getMainLooper()) activity.window?.decorView?.display?.displayId
                    else { val task = FutureTask<Int?> { activity.window?.decorView?.display?.displayId }; main.post(task); task.get(250, TimeUnit.MILLISECONDS) }
                } catch (_: Exception) { null }
                if (displayId != null) return TargetWindow(current.windowId, displayId)
            }
            try { Thread.sleep(25) } catch (_: InterruptedException) { Thread.currentThread().interrupt(); return null }
        }
        return null
    }
    override fun blockInput(lease: SessionLease) = synchronized(monitor) { blocked += lease }
    override fun detachBridge(lease: SessionLease) = synchronized(monitor) { detached += lease }
    override fun closeTargetWindow(lease: SessionLease) {
        val target = synchronized(monitor) { entry?.takeIf { it.lease == lease }?.activity?.get().also { if (entry?.lease == lease) entry = null } }
        if (target != null) {
            if (Looper.myLooper() == Looper.getMainLooper()) target.finish() else {
                val task = FutureTask<Unit> { target.finish(); Unit }; main.post(task)
                try { task.get(1, TimeUnit.SECONDS) } catch (_: Exception) { }
            }
        }
        synchronized(monitor) { blocked.remove(lease); detached.remove(lease) }
    }
}
