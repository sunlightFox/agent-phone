package dev.agentphone.offscreen

import dev.agentphone.bridge.SessionId
import dev.agentphone.bridge.SessionLease
import dev.agentphone.bridge.OpenSessionRequest
import dev.agentphone.bridge.PortResult
import dev.agentphone.contracts.AppId
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class WindowRecoveryTest {
    @Test fun staleAppliedDisplayRequestsBoundedRebuildAndThenExhausts() {
        val lease = SessionLease(SessionId("round-a"), 1)
        val budget = WindowRebuildBudget(maxAttempts = 2)

        assertEquals(WindowRebuildDecision.Rebuild(1, 2), budget.request(lease, 39, 38))
        assertEquals(WindowRebuildDecision.Rebuild(2, 2), budget.request(lease, 39, 38))
        assertEquals(WindowRebuildDecision.Exhausted(2), budget.request(lease, 39, 38))
        assertEquals(WindowRebuildDecision.Matched, budget.request(lease, 39, 39))
        assertEquals(WindowRebuildDecision.Rebuild(1, 2), budget.request(lease, 39, 38))
        val nextLease = SessionLease(SessionId("round-b"), 2)
        assertEquals(WindowRebuildDecision.Rebuild(1, 2), budget.request(nextLease, 40, 39))
    }

    @Test fun aNewEpochGetsAnIndependentRebuildBudgetAndThreeMatchedRoundsStayMatched() {
        val budget = WindowRebuildBudget(maxAttempts = 2)
        val targets = listOf(38, 39, 40)
        targets.forEachIndexed { index, target ->
            val lease = SessionLease(SessionId("round-${index + 1}"), (index + 1).toLong())
            assertEquals(WindowRebuildDecision.Matched, budget.request(lease, target, target))
            // A stale binder from the preceding generation cannot consume
            // the new generation's target or be treated as applied proof.
            if (index > 0) assertEquals(WindowRebuildDecision.Rebuild(1, 2),
                budget.request(lease, target, targets[index - 1]))
        }
    }

    @Test fun oldLeaseDeclarationCannotReplaceTheCurrentWindowBinding() {
        val windows = WindowBinding<Any>()
        val app = AppId("guest")
        val oldLease = SessionLease(SessionId("previous"), 4)
        val currentLease = SessionLease(SessionId("current"), 5)
        val oldActivity = Any()
        val currentActivity = Any()
        windows.expect(app, currentLease, 39)

        assertFalse(windows.register(
            dev.agentphone.bridge.GuestWindowDeclaration(app, oldLease, 38, "old-window", "guest:1"),
            oldActivity,
        ))
        assertTrue(windows.register(
            dev.agentphone.bridge.GuestWindowDeclaration(app, currentLease, 39, "new-window", "guest:1"),
            currentActivity,
        ))
        assertSame(currentActivity, windows.lookup(currentLease)?.first)
        assertEquals("new-window", windows.lookup(currentLease)?.second)
    }

    @Test fun staleAppliedWindowFailsQuicklyAndNewEpochStartsFreshVerification() {
        val gate = StaleAppliedWindowGate(2_500)
        val lease = SessionLease(SessionId("session-a"), 1)
        assertEquals(StaleAppliedCheck.Waiting(0, true), gate.observe(lease, "w1", 39, 38, 10_000))
        assertEquals(StaleAppliedCheck.Waiting(1_000, false), gate.observe(lease, "w1", 39, 38, 11_000))
        assertEquals(StaleAppliedCheck.Failed(2_500, 39, 38), gate.observe(lease, "w1", 39, 38, 12_500))

        val next = SessionLease(SessionId("session-b"), 2)
        assertEquals(StaleAppliedCheck.Waiting(0, true), gate.observe(next, "w2", 40, 39, 20_000))
        assertEquals(StaleAppliedCheck.Waiting(2_000, false), gate.check(next, 22_000))
        assertEquals(StaleAppliedCheck.Failed(2_500, 40, 39), gate.check(next, 22_500))
        gate.reset()
        assertEquals(StaleAppliedCheck.Waiting(0, true), gate.observe(next, "w3", 40, 39, 23_000))
        assertEquals(StaleAppliedCheck.Matched, gate.observe(next, "w3", 40, 40, 23_400))
        assertEquals(StaleAppliedCheck.Waiting(0, true), gate.observe(next, "w4", 40, 39, 23_500))
        assertEquals(StaleAppliedCheck.Waiting(0, true), gate.observe(next, "w4", 41, 40, 25_000))
    }

    @Test fun fourAppMatrixUsesTheSameOpenMigrationRebuildEpochAndIsolationRules() {
        val appValues = listOf("com.example.alpha", "com.example.beta", "com.example.gamma", "com.example.delta")
        val matrix = mutableListOf<String>()
        appValues.forEachIndexed { appIndex, packageName ->
            val app = AppId(packageName)
            val budget = WindowRebuildBudget(maxAttempts = 2)
            val openTargets = listOf(38, 39, 40)
            openTargets.forEachIndexed { openIndex, target ->
                val lease = SessionLease(SessionId("$packageName-open-$openIndex"), appIndex * 10L + openIndex + 1)
                assertEquals("$packageName open-$openIndex", WindowRebuildDecision.Matched,
                    budget.request(lease, target, target))
                if (openIndex > 0) assertEquals("$packageName stale reuse after open-$openIndex",
                    WindowRebuildDecision.Rebuild(1, 2), budget.request(lease, target, openTargets[openIndex - 1]))
            }
            matrix += "$packageName × 3 opens/stale reuse = PASS"

            val lease = SessionLease(SessionId("$packageName-takeover"), appIndex * 10L + 9)
            assertEquals("$packageName takeover out", WindowRebuildDecision.Rebuild(1, 2),
                budget.request(lease, 0, 40))
            assertEquals("$packageName takeover in", WindowRebuildDecision.Rebuild(1, 2),
                budget.request(lease, 42, 0))
            assertEquals("$packageName takeover in matched", WindowRebuildDecision.Matched,
                budget.request(lease, 42, 42))
            matrix += "$packageName × takeover out/in stale = PASS"

            repeat(4) { cycle ->
                val target = if (cycle % 2 == 0) 42 else 0
                val staleApplied = if (target == 0) 42 else 0
                assertEquals("$packageName rapid cycle $cycle", WindowRebuildDecision.Rebuild(1, 2),
                    budget.request(lease, target, staleApplied))
                assertEquals("$packageName rapid cycle match $cycle", WindowRebuildDecision.Matched,
                    budget.request(lease, target, target))
            }
            matrix += "$packageName × rapid takeover/relinquish = PASS"

            val windows = WindowBinding<Any>()
            val currentLease = SessionLease(SessionId("$packageName-current"), appIndex * 10L + 10)
            windows.expect(app, currentLease, 42)
            assertFalse("$packageName late declaration", windows.register(
                dev.agentphone.bridge.GuestWindowDeclaration(app,
                    SessionLease(currentLease.sessionId, currentLease.epoch - 1), 42, "late", "guest:late"), Any()))
            assertTrue("$packageName current declaration", windows.register(
                dev.agentphone.bridge.GuestWindowDeclaration(app, currentLease, 42, "current", "guest:current"), Any()))
            matrix += "$packageName × late declare epoch fence = PASS"
        }

        val aLease = SessionLease(SessionId("com.example.alpha-ended"), 80)
        val bLease = SessionLease(SessionId("com.example.beta-next"), 81)
        val sharedBudget = WindowRebuildBudget(maxAttempts = 2)
        assertEquals(WindowRebuildDecision.Rebuild(1, 2), sharedBudget.request(aLease, 39, 38))
        assertEquals(WindowRebuildDecision.Matched, sharedBudget.request(bLease, 51, 51))
        assertEquals(WindowRebuildDecision.Rebuild(1, 2), sharedBudget.request(bLease, 51, 39))
        matrix += "com.example.alpha → com.example.beta × cross-app residue isolation = PASS"
        assertEquals(17, matrix.size)
    }

    @Test fun threeConsecutiveOpensUseOneConsistentTargetPerFreshLeaseAndReleaseOldDisplays() {
        val targets = listOf(38, 39, 40)
        var created = 0
        val released = AtomicInteger()
        var expectedTarget = -1
        var expectedLease: SessionLease? = null
        var probedApplied = -1
        val app = AppId("guest")
        val manager = AndroidOffscreenSessionManager(
            DisplayBackendFactory {
                val id = targets[created++]
                object : DisplayBackend {
                    private val samples = AtomicInteger()
                    override val displayId = id
                    override fun setOnStopped(callback: () -> Unit) {}
                    override fun statistics() = FrameStatistics(samples.incrementAndGet().toLong(), 0)
                    override fun release() { released.incrementAndGet() }
                }
            },
            GuestLauncher { launchApp, lease, display ->
                assertEquals(app, launchApp)
                assertEquals(expectedLease, lease)
                assertEquals(expectedTarget, display)
                PortResult(Unit)
            },
            object : TargetWindowProbe {
                override fun expectWindow(appId: AppId, lease: SessionLease, expectedDisplayId: Int) {
                    assertEquals(app, appId)
                    expectedLease = lease
                    expectedTarget = expectedDisplayId
                    probedApplied = expectedDisplayId
                }
                override fun awaitTargetWindow(appId: AppId, lease: SessionLease, expectedDisplay: Int, timeoutMillis: Long): TargetWindow? {
                    assertEquals(expectedLease, lease)
                    assertEquals(expectedTarget, expectedDisplay)
                    assertEquals(expectedTarget, probedApplied)
                    return TargetWindow("window-${lease.epoch}", probedApplied)
                }
                override fun acceptsInput(lease: SessionLease) = lease == expectedLease
                override fun windowIdFor(lease: SessionLease) = "window-${lease.epoch}"
                override fun displayIdFor(lease: SessionLease) = probedApplied
                override fun blockInput(lease: SessionLease) {}
                override fun detachBridge(lease: SessionLease) {}
                override fun closeTargetWindow(lease: SessionLease) {
                    if (expectedLease == lease) {
                        expectedLease = null
                        expectedTarget = -1
                        probedApplied = -1
                    }
                }
            },
        )

        targets.forEachIndexed { index, target ->
            val opened = manager.open(OpenSessionRequest(app, 1_000))
            assertTrue(opened.message ?: "open $index failed with ${opened.code}", opened.isSuccess)
            assertEquals(index + 1L, opened.value!!.lease.epoch)
            assertEquals(target, opened.value!!.displayId)
            assertTrue(manager.close(opened.value!!.lease, 1_000).isSuccess)
            assertNull(manager.currentSession())
        }
        assertEquals(3, released.get())
    }
}
