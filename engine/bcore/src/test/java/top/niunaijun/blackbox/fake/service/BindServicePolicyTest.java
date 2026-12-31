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
    public void guestOwnedDetection() {
        assertTrue(BindServicePolicy.isGuestOwned(GUEST, GUEST, false));
        assertTrue(BindServicePolicy.isGuestOwned("com.example.other", GUEST, true));
        assertFalse(BindServicePolicy.isGuestOwned("com.example.other", GUEST, false));
        assertFalse(BindServicePolicy.isGuestOwned(null, GUEST, false));
    }

    @Test
    public void absorbedResultIsPlainNotBound() {
        // 0 -> ContextImpl returns false; negative would throw.
        assertEquals(0, BindServicePolicy.ABSORBED_RESULT);
    }
}
