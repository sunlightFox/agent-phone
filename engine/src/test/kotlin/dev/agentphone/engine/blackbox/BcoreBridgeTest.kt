package dev.agentphone.engine.blackbox

import dev.agentphone.contracts.AppId
import dev.agentphone.engine.api.ApkArtifact
import dev.agentphone.engine.api.ApkRole
import dev.agentphone.engine.api.InstalledPackage
import dev.agentphone.engine.api.DisplayLease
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
        val lease = DisplayLease(AppId("probe"), 1, 9, 1, "session")
        assertTrue(validLaunchDisplay(OpenMode.MANUAL_FOREGROUND, null))
        assertFalse(validLaunchDisplay(OpenMode.MANUAL_FOREGROUND, lease))
        assertFalse(validLaunchDisplay(OpenMode.AGENT_OFFSCREEN, null))
        assertTrue(validLaunchDisplay(OpenMode.AGENT_OFFSCREEN, lease))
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

    @Test fun installFingerprintIsStableForUnchangedCodeAndChangesWithIt() {
        val base = reference(listOf("en", "hdpi"))
        // Same code re-registered after a host restart (new generation) reuses.
        val reregistered = InstalledPackage(
            base.appId, base.identity, base.base, base.splits.reversed(),
            base.source, 7, 99, base.dataSpaceId,
        )
        assertEquals(installFingerprint(base), installFingerprint(reregistered))
        val newVersion = InstalledPackage(
            base.appId,
            PackageIdentity("dev.probe", 2, null, setOf("a".repeat(64))),
            base.base, base.splits, base.source, 8, 99, base.dataSpaceId,
        )
        assertFalse(installFingerprint(base) == installFingerprint(newVersion))
        val newSplit = reference(listOf("en"))
        assertFalse(installFingerprint(base) == installFingerprint(newSplit))
    }

    @Test fun residualBindingIsClaimedInsteadOfRejectingReinstall() {
        val owner = "9:guest.appdata-1"
        assertEquals(BindingDecision.PROCEED, bindingDecision(owner, owner, true))
        assertEquals(BindingDecision.PROCEED, bindingDecision(owner, owner, false))
        // Previous data space (catalog registration lost) -> claim.
        assertEquals(BindingDecision.CLAIM, bindingDecision("9:guest.appdata-0", owner, true))
        // Bcore package with no owner record -> claim, not "unclaimed".
        assertEquals(BindingDecision.CLAIM, bindingDecision(null, owner, true))
        assertEquals(BindingDecision.CLAIM, bindingDecision(null, owner, false))
        assertEquals("guest.app", parseOwnerAppId(owner))
        assertEquals(null, parseOwnerAppId("garbage"))
        assertEquals(null, parseOwnerAppId("99:short"))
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
