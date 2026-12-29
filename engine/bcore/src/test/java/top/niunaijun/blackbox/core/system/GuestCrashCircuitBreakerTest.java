package top.niunaijun.blackbox.core.system;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class GuestCrashCircuitBreakerTest {
    @Test
    public void tripsOnThirdSameSignatureCrashInWindow() {
        GuestCrashCircuitBreaker breaker = new GuestCrashCircuitBreaker(3, 60_000L);
        assertFalse(breaker.recordCrash("sample.guest", "SecurityException@Cronet.init", 100).blocked);
        assertFalse(breaker.recordCrash("sample.guest", "SecurityException@Cronet.init", 1_000).blocked);
        GuestCrashCircuitBreaker.Snapshot open = breaker.recordCrash(
                "sample.guest", "SecurityException@Cronet.init", 2_000);
        assertTrue(open.blocked);
        assertEquals(3, open.count);
        assertEquals("SecurityException@Cronet.init", open.lastSignature);
    }

    @Test
    public void singleCrashAndOtherPackageDoNotTrip() {
        GuestCrashCircuitBreaker breaker = new GuestCrashCircuitBreaker(3, 60_000L);
        GuestCrashCircuitBreaker.Snapshot single = breaker.recordCrash(
                "sample.guest", "SecurityException@Cronet.init", 1);
        assertFalse(single.blocked);
        assertEquals(1, single.count);
        assertEquals("SecurityException@Cronet.init", single.lastSignature);
        breaker.recordCrash("different.guest", "SecurityException@Cronet.init", 3);
        assertFalse(breaker.getSnapshot("sample.guest", 4).blocked);
        assertFalse(breaker.getSnapshot("different.guest", 4).blocked);
    }

    @Test
    public void tripsOnThirdCrashAcrossAlternatingSignatures() {
        GuestCrashCircuitBreaker breaker = new GuestCrashCircuitBreaker(3, 60_000L);
        assertFalse(breaker.recordCrash("sample.guest", "first", 100).blocked);
        assertFalse(breaker.recordCrash("sample.guest", "second", 1_000).blocked);
        GuestCrashCircuitBreaker.Snapshot open = breaker.recordCrash(
                "sample.guest", "first", 2_000);
        assertTrue(open.blocked);
        assertEquals(3, open.count);
        assertEquals("first", open.lastSignature);
    }

    @Test
    public void windowExpiryAndManualResetRecoverCircuit() {
        GuestCrashCircuitBreaker breaker = new GuestCrashCircuitBreaker(3, 100L);
        breaker.recordCrash("sample.guest", "first", 0);
        breaker.recordCrash("sample.guest", "second", 1);
        assertTrue(breaker.recordCrash("sample.guest", "third", 2).blocked);
        GuestCrashCircuitBreaker.Snapshot expired = breaker.getSnapshot("sample.guest", 102);
        assertFalse(expired.blocked);
        assertEquals(0, expired.count);

        breaker.recordCrash("sample.guest", "fourth", 200);
        breaker.recordCrash("sample.guest", "fifth", 201);
        assertTrue(breaker.recordCrash("sample.guest", "sixth", 202).blocked);
        assertTrue(breaker.reset("sample.guest"));
        assertFalse(breaker.getSnapshot("sample.guest", 203).blocked);
        assertEquals(0, breaker.getSnapshot("sample.guest", 203).count);
    }
}
