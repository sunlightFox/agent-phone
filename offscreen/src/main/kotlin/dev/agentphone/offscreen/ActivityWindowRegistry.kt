package dev.agentphone.offscreen

import android.app.Activity
import android.os.Handler
import android.os.Looper
import dev.agentphone.bridge.SessionLease
import dev.agentphone.bridge.SessionInfo
import dev.agentphone.contracts.AppId
import java.lang.ref.WeakReference
import java.util.UUID
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

internal class WindowBinding<T : Any> {
    private var expected: Pair<AppId, SessionLease>? = null
    private var target: WeakReference<T>? = null
    private var windowId: String? = null

    @Synchronized fun expect(appId: AppId, lease: SessionLease) {
        expected = appId to lease
        target = null
        windowId = null
    }

    @Synchronized fun register(appId: AppId, activity: T, epoch: Long? = null): String? {
        val (id, lease) = expected ?: return null
        if (id != appId || (epoch != null && epoch != lease.epoch)) return null
        if (target?.get() === activity) return windowId
        target = WeakReference(activity)
        return UUID.randomUUID().toString().also { windowId = it }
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

    @Synchronized fun clear(lease: SessionLease): T? {
        if (expected?.second != lease) return null
        expected = null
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

    fun registerForCurrentSession(appId: AppId, activity: Activity, epoch: Long? = null): String? =
        binding.register(appId, activity, epoch)

    fun unregister(activity: Activity) = binding.unregister(activity)
    fun activityFor(lease: SessionLease) = binding.lookup(lease)?.first
    override fun windowIdFor(lease: SessionLease) = binding.lookup(lease)?.second
    override fun acceptsInput(lease: SessionLease) = blocked != lease && binding.lookup(lease) != null

    override fun awaitTargetWindow(appId: AppId, lease: SessionLease, expectedDisplay: Int, timeoutMillis: Long): TargetWindow? {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis)
        while (System.nanoTime() < deadline && blocked != lease) {
            val window = onMain(minOf(250L, ((deadline - System.nanoTime()) / 1_000_000).coerceAtLeast(1))) {
                val (activity, windowId) = binding.lookup(lease) ?: return@onMain null
                val root = activity.window?.decorView ?: return@onMain null
                val display = root.display?.displayId ?: return@onMain null
                if (activity.isDestroyed || activity.isFinishing) return@onMain null
                if (display != expectedDisplay || (root.isAttachedToWindow && root.isLaidOut &&
                        root.windowToken != null && root.isShown && root.width > 0 && root.height > 0)) {
                    TargetWindow(windowId, display)
                } else null
            }
            if (window != null && windowIdFor(lease) == window.windowId) return window
            Thread.sleep(25)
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
