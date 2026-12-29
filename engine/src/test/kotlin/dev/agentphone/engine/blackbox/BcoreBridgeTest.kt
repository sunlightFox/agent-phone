package dev.agentphone.engine.blackbox

import dev.agentphone.contracts.AppId
import dev.agentphone.engine.api.ApkArtifact
import dev.agentphone.engine.api.ApkRole
import dev.agentphone.engine.api.InstalledPackage
import dev.agentphone.engine.api.OpenMode
import dev.agentphone.engine.api.PackageIdentity
import dev.agentphone.engine.api.PackageSource
import top.niunaijun.blackbox.BcoreDiagnostics
import top.niunaijun.blackbox.BcoreInitState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BcoreBridgeTest {
    private fun reference(names: List<String>) = InstalledPackage(
        AppId("probe"), PackageIdentity("dev.probe", 1, null, setOf("a".repeat(64))),
        ApkArtifact(ApkRole.BASE, null, "/base.apk", 1),
        names.map { ApkArtifact(ApkRole.SPLIT, it, "/$it.apk", 1) },
        PackageSource.HOST_REFERENCE, 1, 1, "probe",
    )

    @Test fun onlyOffscreenAcceptsANonDefaultDisplay() {
        assertTrue(validLaunchDisplay(OpenMode.MANUAL_FOREGROUND, null))
        assertFalse(validLaunchDisplay(OpenMode.MANUAL_FOREGROUND, 9))
        for (bad in listOf(null, 0, -1)) assertFalse(validLaunchDisplay(OpenMode.AGENT_OFFSCREEN, bad))
        assertTrue(validLaunchDisplay(OpenMode.AGENT_OFFSCREEN, 9))
    }

    @Test fun hostReferenceRequiresTheSameBaseAndCompleteSplitSet() {
        val host = reference(listOf("en", "hdpi"))
        val splits = listOf("/hdpi.apk", "/en.apk")
        assertTrue(matchesHostPaths(host, "/base.apk", splits))
        assertFalse(matchesHostPaths(host, "/new.apk", splits))
        assertFalse(matchesHostPaths(host, "/base.apk", splits.take(1)))
        assertFalse(matchesHostPaths(host, "/base.apk", splits + "/new.apk"))
        assertFalse(matchesHostPaths(host, "/base.apk", listOf("/en.apk", "/en.apk")))
        assertTrue(matchesHostPaths(reference(emptyList()), "/base.apk", emptyList()))
    }

    @Test fun bcoreReservationsCanHoldThreeGuests() {
        val plan = ProxySlotPlan(50, ":p")
        repeat(3) { assertNotNull(plan.allocate(AppId("probe-$it"), 1)) }
    }

    @Test fun causeChainKeepsEachCauseAndIsBounded() {
        val root = IllegalArgumentException("root")
        val middle = IllegalStateException("middle", root)
        val formatted = BcoreDiagnostics.causeChain(RuntimeException("outer", middle))
        assertTrue(formatted.contains("RuntimeException: outer"))
        assertTrue(formatted.contains("IllegalStateException: middle"))
        assertTrue(formatted.contains("IllegalArgumentException: root"))
        assertTrue(formatted.length <= 2048)
    }

    @Test fun initializationStateAllowsExactlyOneRetryPerPhaseAndIsIdempotent() {
        val state = BcoreInitState()
        assertTrue(state.beginAttachAttempt())
        assertTrue(state.beginAttachAttempt())
        assertFalse(state.beginAttachAttempt())
        state.markAttached()
        assertFalse(state.beginAttachAttempt())

        assertTrue(state.beginCreateAttempt())
        state.markCreated()
        assertTrue(state.isCreated())
        assertFalse(state.beginCreateAttempt())
    }

    @Test fun hiddenApiFallsBackBeforeContinuingWithoutCompatibility() {
        assertEquals(HiddenApiDecision.NATIVE, hiddenApiDecision(true, false))
        assertEquals(HiddenApiDecision.JAVA_FALLBACK, hiddenApiDecision(false, true))
        assertEquals(HiddenApiDecision.UNAVAILABLE_CONTINUE, hiddenApiDecision(false, false))
    }
}
