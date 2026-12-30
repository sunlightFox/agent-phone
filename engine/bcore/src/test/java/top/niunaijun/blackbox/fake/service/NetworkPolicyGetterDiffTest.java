package top.niunaijun.blackbox.fake.service;

import org.junit.Test;

import java.lang.reflect.InvocationTargetException;
import java.util.Arrays;
import java.util.Collections;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class NetworkPolicyGetterDiffTest {

    // ---- Getter classification: field by field, identity excluded ----

    @Test
    public void knownGettersReadThroughFieldByField() {
        String[] getters = {
                "getUidCleartextNetworkPolicy", "getInterfaceConfig", "listInterfaces",
                "getInterfaceList", "isBandwidthControlEnabled", "getFirewallUidRule",
                "getFirewallChainEnabled", "isFirewallEnabled", "getDnsForwarders",
                "getRestrictBackground", "getRestrictBackgroundByCaller", "getUidPolicy",
                "getUidMeteredNetworkBlacklist", "getUidMeteredNetworkWhitelist",
                "getMeteredNetworkAllowlist", "getMeteredNetworkDenylist",
                "getNetworkPolicies", "getWifiMeteredOverride", "getMeteredIfaces",
                "getAppIdleWhitelist", "isUidNetworkingBlocked", "isUidMeteredNetworkAllowed",
                "isNetworkRestricted", "isDataSaverEnabled", "getDataSaverModeEnabled"
        };
        for (String getter : getters) {
            assertTrue(getter, NetworkPolicyMethodPolicy.isKnownGetter(getter));
            assertEquals(getter, NetworkPolicyMethodPolicy.Action.READ_THROUGH,
                    NetworkPolicyMethodPolicy.classify(getter));
        }
    }

    @Test
    public void cleartextGetterIsIdentifiedAndSettersStayAbsorbed() {
        assertTrue(NetworkPolicyMethodPolicy.isCleartextPolicyGetter("getUidCleartextNetworkPolicy"));
        assertFalse(NetworkPolicyMethodPolicy.isCleartextPolicyGetter("setUidCleartextNetworkPolicy"));
        assertFalse(NetworkPolicyMethodPolicy.isCleartextPolicyGetter(null));
        // Setter absorption is unchanged by the getter work.
        assertEquals(NetworkPolicyMethodPolicy.Action.ABSORB_SETTER,
                NetworkPolicyMethodPolicy.classify("setUidCleartextNetworkPolicy"));
        assertEquals(NetworkPolicyMethodPolicy.Action.ABSORB_SETTER,
                NetworkPolicyMethodPolicy.classify("setUidPolicy"));
        assertFalse(NetworkPolicyMethodPolicy.isKnownGetter("setUidPolicy"));
    }

    @Test
    public void identityMethodsAreNotGettersDespitePrefixes() {
        String[] identity = {
                "getInterfaceDescriptor", "isBinderAlive", "asBinder", "pingBinder",
                "queryLocalInterface", "transact", "dump", "dumpAsync",
                "linkToDeath", "unlinkToDeath", "toString", "hashCode", "equals"
        };
        for (String method : identity) {
            assertEquals(method, NetworkPolicyMethodPolicy.Action.PASS_THROUGH,
                    NetworkPolicyMethodPolicy.classify(method));
            assertFalse(method,
                    NetworkPolicyMethodPolicy.shouldAbsorbPassThroughSecurityException(method));
        }
    }

    @Test
    public void prefixFallbackRequiresCamelCaseGetterShape() {
        assertEquals(NetworkPolicyMethodPolicy.Action.READ_THROUGH,
                NetworkPolicyMethodPolicy.classify("getSomeOemPolicyField"));
        assertEquals(NetworkPolicyMethodPolicy.Action.READ_THROUGH,
                NetworkPolicyMethodPolicy.classify("checkUidNetworkingBlocked"));
        assertEquals(NetworkPolicyMethodPolicy.Action.READ_THROUGH,
                NetworkPolicyMethodPolicy.classify("hasMeteredNetwork"));
        // Lowercase continuations are not getter prefixes.
        assertEquals(NetworkPolicyMethodPolicy.Action.PASS_THROUGH,
                NetworkPolicyMethodPolicy.classify("cancelPendingPolicy"));
        assertEquals(NetworkPolicyMethodPolicy.Action.PASS_THROUGH,
                NetworkPolicyMethodPolicy.classify("getaway"));
        assertEquals(NetworkPolicyMethodPolicy.Action.PASS_THROUGH,
                NetworkPolicyMethodPolicy.classify("registerObserver"));
    }

    // ---- Exception classification ----

    @Test
    public void exceptionClassificationUnwrapsAndHidesMessages() {
        assertEquals("none", NetworkPolicyGetterDiff.classifyException(null));
        assertEquals("security_exception", NetworkPolicyGetterDiff.classifyException(
                new SecurityException("uid 12345 denied")));
        assertEquals("security_exception", NetworkPolicyGetterDiff.classifyException(
                new InvocationTargetException(new SecurityException("denied"))));
        assertEquals("illegal_argument", NetworkPolicyGetterDiff.classifyException(
                new IllegalArgumentException("bad uid")));
        assertEquals("illegal_state", NetworkPolicyGetterDiff.classifyException(
                new IllegalStateException()));
        assertEquals("other_RuntimeException", NetworkPolicyGetterDiff.classifyException(
                new RuntimeException("boom")));
    }

    // ---- Value summary: scalars verbatim, containers by size only ----

    @Test
    public void valueSummaryIsBoundedAndDiffable() {
        assertEquals("null", NetworkPolicyGetterDiff.summarizeValue(null));
        assertEquals("2", NetworkPolicyGetterDiff.summarizeValue(Integer.valueOf(2)));
        assertEquals("true", NetworkPolicyGetterDiff.summarizeValue(Boolean.TRUE));
        assertEquals("string_len=5", NetworkPolicyGetterDiff.summarizeValue("wlan0"));
        assertEquals("array_len=3 component=int",
                NetworkPolicyGetterDiff.summarizeValue(new int[]{1, 2, 3}));
        assertEquals("collection_size=2",
                NetworkPolicyGetterDiff.summarizeValue(Arrays.asList("a", "b")));
        assertEquals("map_size=1",
                NetworkPolicyGetterDiff.summarizeValue(Collections.singletonMap("k", 1)));
    }

    @Test
    public void evidenceLineCarriesMethodReturnTypeOutcomeAndException() {
        String line = NetworkPolicyGetterDiff.formatEvidence(
                "network_management", "getUidCleartextNetworkPolicy", Integer.TYPE,
                NetworkPolicyGetterDiff.Outcome.VALUE, Integer.valueOf(1), null, 0L);
        assertEquals("getter_diff service=network_management"
                + " method=getUidCleartextNetworkPolicy return=int outcome=value"
                + " value=1 exception=none suppressed=0", line);

        String denied = NetworkPolicyGetterDiff.formatEvidence(
                "netpolicy", "getUidPolicy", Integer.TYPE,
                NetworkPolicyGetterDiff.Outcome.DEFAULTED_SECURITY, Integer.valueOf(0),
                new SecurityException("denied"), 4L);
        assertTrue(denied.contains("outcome=defaulted_security"));
        assertTrue(denied.contains("exception=security_exception"));
        assertTrue(denied.contains("suppressed=4"));
        assertFalse(denied.contains("denied"));

        assertEquals("int[]", NetworkPolicyGetterDiff.returnTypeName(int[].class));
        assertEquals("String[][]", NetworkPolicyGetterDiff.returnTypeName(String[][].class));
        assertEquals("unknown", NetworkPolicyGetterDiff.returnTypeName(null));
    }

    // ---- Rate limiter: first occurrence, then one per interval ----

    @Test
    public void rateLimiterEmitsFirstThenCountsSuppressed() {
        NetworkPolicyGetterDiff.RateLimiter limiter =
                new NetworkPolicyGetterDiff.RateLimiter(60_000L, 128);
        String key = "network_management|getter|getUidCleartextNetworkPolicy|VALUE";
        assertEquals(0L, limiter.tryAcquire(key, 1_000L));
        assertEquals(-1L, limiter.tryAcquire(key, 2_000L));
        assertEquals(-1L, limiter.tryAcquire(key, 3_000L));
        // Interval elapsed: emit again, reporting the two suppressed calls.
        assertEquals(2L, limiter.tryAcquire(key, 61_000L));
        assertEquals(-1L, limiter.tryAcquire(key, 61_500L));
        // A different outcome is a different key and logs immediately.
        assertEquals(0L, limiter.tryAcquire(
                "network_management|getter|getUidCleartextNetworkPolicy|DEFAULTED_SECURITY",
                61_500L));
        assertEquals(-1L, limiter.tryAcquire(null, 61_500L));
    }

    @Test
    public void rateLimiterKeySetIsBounded() {
        NetworkPolicyGetterDiff.RateLimiter limiter =
                new NetworkPolicyGetterDiff.RateLimiter(60_000L, 2);
        assertEquals(0L, limiter.tryAcquire("a", 0L));
        assertEquals(0L, limiter.tryAcquire("b", 0L));
        assertEquals(-1L, limiter.tryAcquire("c", 0L));
        assertEquals(2, limiter.keyCount());
        // Known keys still work after the cap is reached.
        assertEquals(0L, limiter.tryAcquire("a", 60_000L));
    }
}
