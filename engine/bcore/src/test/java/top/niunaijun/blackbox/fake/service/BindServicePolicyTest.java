package top.niunaijun.blackbox.fake.service;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static top.niunaijun.blackbox.fake.service.BindServicePolicy.Decision.ABSORB;
import static top.niunaijun.blackbox.fake.service.BindServicePolicy.Decision.PASSTHROUGH_ORIGINAL;
import static top.niunaijun.blackbox.fake.service.BindServicePolicy.Decision.PROXY_STUB;

public class BindServicePolicyTest {
    private static final String GUEST = "com.example.guest";
    private static final String HOST = "dev.agentphone";

    @Test
    public void guestOwnedWithStubBindsStub() {
        assertEquals(PROXY_STUB, BindServicePolicy.decide(
                GUEST, GUEST, HOST, true, false, HOST));
    }

    @Test
    public void guestOwnedWithoutStubIsAbsorbedNeverOriginal() {
        // HOME/freeze: resolve failed, server produced no stub.
        assertEquals(ABSORB, BindServicePolicy.decide(
                GUEST, GUEST, HOST, false, false, null));
        // Resolved in guest but server handed back the original intent
        // (proxy component is the guest itself, not a host stub).
        assertEquals(ABSORB, BindServicePolicy.decide(
                GUEST, GUEST, HOST, true, false, GUEST));
    }

    @Test
    public void otherGuestPackageResolvedInGuestIsAbsorbed() {
        assertEquals(ABSORB, BindServicePolicy.decide(
                "com.example.otherguest", GUEST, HOST, true, false, null));
    }

    @Test
    public void externalAndOpenTargetsPassThrough() {
        assertEquals(PASSTHROUGH_ORIGINAL, BindServicePolicy.decide(
                "com.android.systemui", GUEST, HOST, false, true, null));
        assertEquals(PASSTHROUGH_ORIGINAL, BindServicePolicy.decide(
                "com.example.external", GUEST, HOST, false, false, null));
        assertEquals(PASSTHROUGH_ORIGINAL, BindServicePolicy.decide(
                HOST, GUEST, HOST, false, false, null));
        // Unresolved implicit intent: system resolution is legitimate.
        assertEquals(PASSTHROUGH_ORIGINAL, BindServicePolicy.decide(
                null, GUEST, HOST, false, false, null));
    }

    @Test
    public void explicitSystemBrokerNotInGuestIsAbsorbedForDegradation() {
        // Platform broker attests caller package+certificate; neither
        // guest nor host identity can satisfy it, so answer not-bound
        // and let the client degrade instead of hanging.
        assertEquals(ABSORB, BindServicePolicy.decide(
                "com.example.platformbroker", GUEST, HOST,
                false, false, null, true, true));
    }

    @Test
    public void systemBrokerInstalledInGuestOrOpenStillBinds() {
        // Dependency installed inside the guest space resolves there.
        assertEquals(ABSORB, BindServicePolicy.decide(
                "com.example.platformbroker", GUEST, HOST,
                true, false, null, true, true));
        assertEquals(PROXY_STUB, BindServicePolicy.decide(
                "com.example.platformbroker", GUEST, HOST,
                true, false, HOST, true, true));
        // Open system packages keep passthrough.
        assertEquals(PASSTHROUGH_ORIGINAL, BindServicePolicy.decide(
                "com.example.platformbroker", GUEST, HOST,
                false, true, null, true, true));
        // Implicit intents and non-system external apps unchanged.
        assertEquals(PASSTHROUGH_ORIGINAL, BindServicePolicy.decide(
                "com.example.platformbroker", GUEST, HOST,
                false, false, null, false, true));
        assertEquals(PASSTHROUGH_ORIGINAL, BindServicePolicy.decide(
                "com.example.external", GUEST, HOST,
                false, false, null, true, false));
    }

    @Test
    public void guestOwnedDetection() {
        assertTrue(BindServicePolicy.isGuestOwned(GUEST, GUEST, false));
        assertTrue(BindServicePolicy.isGuestOwned("com.example.other", GUEST, true));
        assertFalse(BindServicePolicy.isGuestOwned("com.example.other", GUEST, false));
        assertFalse(BindServicePolicy.isGuestOwned(null, GUEST, false));
    }

    @Test
    public void isolatedFlagDetection() {
        assertTrue(BindServicePolicy.isIsolatedService(
                BindServicePolicy.FLAG_ISOLATED_PROCESS));
        assertTrue(BindServicePolicy.isIsolatedService(
                BindServicePolicy.FLAG_ISOLATED_PROCESS | 0x1));
        assertFalse(BindServicePolicy.isIsolatedService(0));
        assertFalse(BindServicePolicy.isIsolatedService(0x1));
    }

    @Test
    public void isolatedInstanceNameIsUniquePerSlotAndKeepsGuestInstance() {
        assertEquals("bpid3_0", BindServicePolicy.isolatedInstanceName("bpid3", "0"));
        assertEquals("bpid4_0", BindServicePolicy.isolatedInstanceName("bpid4", "0"));
        assertEquals("bpid3", BindServicePolicy.isolatedInstanceName("bpid3", null));
        assertEquals("bpid3_a_b", BindServicePolicy.isolatedInstanceName("bpid3", "a/b"));
    }

    @Test
    public void externalBindPresentsHostCallingPackage() {
        // Guest process runs under host uid; presenting the guest
        // package makes broker uid/package validation reject the bind.
        assertEquals(HOST, BindServicePolicy.presentCallingPackage(
                GUEST, GUEST, HOST));
        assertEquals(HOST, BindServicePolicy.presentCallingPackage(
                HOST, GUEST, HOST));
        assertEquals("com.example.other",
                BindServicePolicy.presentCallingPackage(
                        "com.example.other", GUEST, HOST));
        assertEquals(null, BindServicePolicy.presentCallingPackage(
                null, GUEST, HOST));
    }

    static class FakeBrokerRequest {
        String packageName;
        String other = "keep-me";
        FakeBrokerRequest nested;
    }

    @Test
    public void brokerRequestPackageFieldAbsorbedToHost() {
        FakeBrokerRequest request = new FakeBrokerRequest();
        request.packageName = GUEST;
        request.nested = new FakeBrokerRequest();
        request.nested.packageName = GUEST;
        IActivityManagerProxy.rewriteGuestPackageFields(request, GUEST, HOST,
                0, java.util.Collections.newSetFromMap(
                        new java.util.IdentityHashMap<>()));
        assertEquals(HOST, request.packageName);
        assertEquals(HOST, request.nested.packageName);
        assertEquals("keep-me", request.other);
    }

    @Test
    public void absorbedResultIsPlainNotBound() {
        // 0 -> ContextImpl returns false; negative would throw.
        assertEquals(0, BindServicePolicy.ABSORBED_RESULT);
    }
}
