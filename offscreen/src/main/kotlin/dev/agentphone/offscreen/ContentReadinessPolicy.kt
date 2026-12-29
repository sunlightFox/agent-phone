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

    fun describe(info: GuestWindowInfo?): String = if (info == null) {
        "info=none"
    } else {
        "activity=${info.activityClass.ifBlank { "unknown" }}" +
            " attached=${info.attached} size=${info.decorWidth}x${info.decorHeight}" +
            " nodes=${info.treeNodeCount} visible=${info.visibleChainNodeCount}" +
            " content=${info.contentPresent} contentNodes=${info.contentNodeCount}"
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
