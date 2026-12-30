package dev.agentphone.offscreen

import dev.agentphone.bridge.GuestWindowDeclaration
import dev.agentphone.bridge.GuestWindowInfo
import dev.agentphone.bridge.TreeSnapshot
import dev.agentphone.bridge.UiBounds
import dev.agentphone.bridge.UiNode
import dev.agentphone.bridge.UiRole
import dev.agentphone.bridge.SessionId
import dev.agentphone.bridge.SessionLease
import dev.agentphone.contracts.AppId
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ContentReadinessPolicyTest {
    private fun info(
        attached: Boolean = true,
        width: Int = 1080,
        height: Int = 2400,
        treeNodes: Int = 12,
        visibleNodes: Int = 8,
        contentPresent: Boolean = true,
        contentNodes: Int = 6,
    ) = GuestWindowInfo(
        declaration = GuestWindowDeclaration(AppId("app"), SessionLease(SessionId("s"), 1), 42, "w", "p"),
        appliedDisplayId = 42,
        decorDisplayId = 0,
        attached = attached,
        activityClass = "sample.MainActivity",
        decorWidth = width,
        decorHeight = height,
        treeNodeCount = treeNodes,
        visibleChainNodeCount = visibleNodes,
        contentPresent = contentPresent,
        contentNodeCount = contentNodes,
    )

    @Test fun rejectsFrameworkOnlyOrUnlaidOutWindow() {
        assertFalse(ContentReadinessPolicy.isReady(info(treeNodes = 10, visibleNodes = 0, contentPresent = false, contentNodes = 0)))
        assertFalse(ContentReadinessPolicy.isReady(info(attached = false)))
        assertFalse(ContentReadinessPolicy.isReady(info(width = 0)))
    }

    @Test fun requiresPopulatedVisibleContentSubtree() {
        assertFalse(ContentReadinessPolicy.isReady(info(contentPresent = false)))
        assertFalse(ContentReadinessPolicy.isReady(info(contentNodes = 0)))
        assertTrue(ContentReadinessPolicy.isReady(info(contentNodes = 1)))
        assertFalse(ContentReadinessPolicy.isReady(info(visibleNodes = 3)))
        assertTrue(ContentReadinessPolicy.isReady(info()))
    }

    @Test fun trackerRequiresConsecutiveReadySamples() {
        val tracker = ContentReadinessTracker(requiredSamples = 3)
        assertFalse(tracker.observe(true))
        assertFalse(tracker.observe(false))
        assertFalse(tracker.observe(true))
        assertFalse(tracker.observe(true))
        assertTrue(tracker.observe(true))
        assertFalse(tracker.observe(false))
    }

    @Test fun splashWindowIsStableButNotContentReady() {
        val splash = info(treeNodes = 4, visibleNodes = 2, contentPresent = false, contentNodes = 0)
        assertFalse(ContentReadinessPolicy.isReady(splash))
        assertTrue(ContentReadinessPolicy.isWindowStable(splash))
        assertFalse(ContentReadinessPolicy.isWindowStable(info(attached = false)))
        assertFalse(ContentReadinessPolicy.isWindowStable(info(treeNodes = 0)))
        assertFalse(ContentReadinessPolicy.isWindowStable(null))
    }

    @Test fun splashGateAcceptsOnlySameStableWindowAfterGrace() {
        val gate = SplashLoadingGate(graceMillis = 6_000)
        assertFalse(gate.observe("w1", true, 0))
        assertFalse(gate.observe("w1", true, 5_999))
        assertTrue(gate.observe("w1", true, 6_000))
        // Window switch restarts the clock.
        assertFalse(gate.observe("w2", true, 6_100))
        assertFalse(gate.observe("w2", true, 12_099))
        assertTrue(gate.observe("w2", true, 12_100))
        // Unstable sample resets.
        assertFalse(gate.observe("w2", false, 12_200))
        assertFalse(gate.observe("w2", true, 12_300))
    }

    @Test fun snapshotGateRequiresAVisibleUsableTree() {
        fun snapshot(visibleCount: Int): TreeSnapshot {
            val lease = SessionLease(SessionId("tree"), 1)
            val nodes = (0 until 6).map { index ->
                UiNode("h$index", if (index == 0) null else "h0", UiRole.OTHER,
                    "android.view.View", null, null, null, UiBounds(0, 0, 10, 10),
                    index < visibleCount, true, false, null, false, false, emptySet())
            }
            return TreeSnapshot(lease.sessionId, lease.epoch, "window", 1, nodes, false, null)
        }
        assertFalse(ContentReadinessPolicy.isSnapshotUsable(snapshot(0)))
        assertFalse(ContentReadinessPolicy.isSnapshotUsable(snapshot(3)))
        assertTrue(ContentReadinessPolicy.isSnapshotUsable(snapshot(4)))
        assertFalse(ContentReadinessPolicy.isSnapshotUsable(null))
    }
}
