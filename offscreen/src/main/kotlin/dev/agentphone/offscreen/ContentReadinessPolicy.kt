package dev.agentphone.offscreen

import dev.agentphone.bridge.GuestWindowInfo
import dev.agentphone.bridge.TreeSnapshot

/** A window is not ready for background control until its app content is laid out. */
object ContentReadinessPolicy {
    const val REQUIRED_CONSECUTIVE_SAMPLES = 3

    fun isReady(info: GuestWindowInfo?): Boolean = info != null &&
        info.attached && info.decorWidth > 0 && info.decorHeight > 0 &&
        info.contentPresent && info.treeNodeCount >= 5 &&
        info.visibleChainNodeCount >= 4 && info.contentNodeCount >= 1

    fun isSnapshotUsable(snapshot: TreeSnapshot?): Boolean = snapshot != null &&
        snapshot.nodes.size >= 5 && snapshot.nodes.count { it.visible } >= 4

    /**
     * A splash/loading window: attached, laid out, tree present, but the
     * app content subtree has not populated yet (e.g. a WebView/TBS splash
     * with a handful of framework nodes). Such a window must establish a
     * session in a loading state instead of timing out and being recycled;
     * content actions simply see the sparse tree until the app loads.
     */
    fun isWindowStable(info: GuestWindowInfo?): Boolean = info != null &&
        info.attached && info.decorWidth > 0 && info.decorHeight > 0 &&
        info.treeNodeCount >= 1

    fun isSnapshotPresent(snapshot: TreeSnapshot?): Boolean =
        snapshot != null && snapshot.nodes.isNotEmpty()

    /** How long a stable splash window may load before the session is
     *  established as loading instead of failing NOT_READY. */
    const val SPLASH_GRACE_MS = 6_000L

    fun describe(info: GuestWindowInfo?): String = if (info == null) {
        "info=none"
    } else {
        "activity=${info.activityClass.ifBlank { "unknown" }}" +
            " attached=${info.attached} size=${info.decorWidth}x${info.decorHeight}" +
            " nodes=${info.treeNodeCount} visible=${info.visibleChainNodeCount}" +
            " content=${info.contentPresent} contentNodes=${info.contentNodeCount}"
    }
}

/**
 * Accepts a stable splash/loading window after [graceMillis] on the same
 * windowId. Window switches (Splash -> Main) restart the clock, and an
 * unstable sample resets it, so a genuinely stuck or collapsing window
 * still fails by the outer timeout.
 */
class SplashLoadingGate(private val graceMillis: Long = ContentReadinessPolicy.SPLASH_GRACE_MS) {
    init { require(graceMillis > 0) }
    private var windowId: String? = null
    private var sinceMs = 0L

    fun observe(windowId: String, stable: Boolean, nowMs: Long): Boolean {
        if (!stable) { this.windowId = null; sinceMs = 0L; return false }
        if (this.windowId != windowId) { this.windowId = windowId; sinceMs = nowMs; return false }
        return nowMs - sinceMs >= graceMillis
    }
}

/** Consecutive samples avoid declaring READY on a transient splash/layout frame. */
class ContentReadinessTracker(private val requiredSamples: Int = ContentReadinessPolicy.REQUIRED_CONSECUTIVE_SAMPLES) {
    init { require(requiredSamples > 0) }

    private var consecutive = 0

    fun observe(ready: Boolean): Boolean {
        consecutive = if (ready) consecutive + 1 else 0
        return consecutive >= requiredSamples
    }
}
