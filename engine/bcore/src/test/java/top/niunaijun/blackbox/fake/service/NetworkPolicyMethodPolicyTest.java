package top.niunaijun.blackbox.fake.service;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class NetworkPolicyMethodPolicyTest {
    @Test
    public void cleartextSetterIsAbsorbedWithVoidNoChangeResult() {
        assertEquals(NetworkPolicyMethodPolicy.Action.ABSORB_SETTER,
                NetworkPolicyMethodPolicy.classify("setUidCleartextNetworkPolicy"));
        assertNull(NetworkPolicyMethodPolicy.noChangeValue(Void.TYPE));
    }

    @Test
    public void policySetterFamilyIsAbsorbed() {
        String[] setters = {
                "setUidCleartextNetworkPolicy", "setUidNetworkPolicy", "setUidPolicy",
                "clearUidNetworkPolicy", "addUidPolicy", "removeUidPolicy", "setUidPolicies",
                "setFirewallUidRule", "setFirewallUidRules", "setFirewallChainEnabled",
                "setFirewallEnabled", "setFirewallInterfaceRule", "setFirewallEgressSourceRule",
                "setFirewallEgressDestRule", "setRestrictBackground", "setInterfaceConfig",
                "clearInterfaceAddresses", "setInterfaceDown", "setInterfaceUp", "setMtu",
                "setIPv6PrivacyExtensions", "disableIpv6", "enableIpv6", "setIPv6AddrGenMode",
                "setDnsForwarders", "setPermission", "setNetworkPermission", "setDataSaverModeEnabled",
                "setUidNetworkRules", "setUidFirewallRule", "setUidFirewallRules",
                "setInterfaceQuota", "removeInterfaceQuota", "setInterfaceAlert",
                "removeInterfaceAlert", "setGlobalAlert", "setUidCounterSet",
                "enableBandwidthControl", "disableBandwidthControl", "setBandwidthControlEnabled",
                "setIpForwardingEnabled", "enableIpForwarding", "disableIpForwarding",
                "startTethering", "stopTethering", "tetherInterface", "untetherInterface",
                "enableNat", "disableNat", "startInterfaceForwarding", "stopInterfaceForwarding",
                "addInterfaceToNetwork", "removeInterfaceFromNetwork",
                "addInterfaceToLocalNetwork", "removeInterfaceFromLocalNetwork",
                "addInterfaceToDefaultNetwork", "removeInterfaceFromDefaultNetwork",
                "addRoute", "removeRoute", "setRoutes", "modifyRoute", "setDefaultNetId",
                "clearDefaultNetId", "setNetworkId", "startClatd", "stopClatd",
                "setDnsConfigurationForNetwork", "setNetworkStatsEnabled",
                "setInterfaceIpv6PrivacyExtensions", "setResolverConfiguration",
                "setUidMeteredNetworkBlacklist", "setUidMeteredNetworkWhitelist",
                "setUidOnMeteredNetworkAllowlist", "setUidOnMeteredNetworkDenylist",
                "setDeviceIdleMode", "setAppIdleWhitelist", "setRestrictPower",
                "setLowPowerStandbyActive", "setWifiMeteredOverride",
                "setMeteredNetworkAllowlist", "setMeteredNetworkDenylist",
                "setNetworkPolicies", "setNetworkTemplateEnabled", "setUidRules"
        };
        for (String setter : setters) {
            assertEquals(setter, NetworkPolicyMethodPolicy.Action.ABSORB_SETTER,
                    NetworkPolicyMethodPolicy.classify(setter));
        }
    }

    @Test
    public void booleanAndNumericSettersUseConservativeNoChangeValues() {
        assertEquals(Boolean.FALSE, NetworkPolicyMethodPolicy.noChangeValue(Boolean.TYPE));
        assertEquals(Integer.valueOf(0), NetworkPolicyMethodPolicy.noChangeValue(Integer.TYPE));
        assertEquals(Long.valueOf(0L), NetworkPolicyMethodPolicy.noChangeValue(Long.TYPE));
    }

    @Test
    public void getterReadsThroughAndUnknownMethodPassesThrough() {
        assertEquals(NetworkPolicyMethodPolicy.Action.READ_THROUGH,
                NetworkPolicyMethodPolicy.classify("getUidCleartextNetworkPolicy"));
        assertEquals(NetworkPolicyMethodPolicy.Action.READ_THROUGH,
                NetworkPolicyMethodPolicy.classify("isNetworkRestricted"));
        assertEquals(NetworkPolicyMethodPolicy.Action.PASS_THROUGH,
                NetworkPolicyMethodPolicy.classify("registerObserver"));
    }

    @Test
    public void passThroughSecurityExceptionUsesSafeFallbackExceptForIdentityMethods() {
        assertTrue(NetworkPolicyMethodPolicy.shouldAbsorbPassThroughSecurityException("registerObserver"));
        assertTrue(NetworkPolicyMethodPolicy.shouldAbsorbPassThroughSecurityException("addListener"));
        assertFalse(NetworkPolicyMethodPolicy.shouldAbsorbPassThroughSecurityException("toString"));
        assertFalse(NetworkPolicyMethodPolicy.shouldAbsorbPassThroughSecurityException("hashCode"));
        assertFalse(NetworkPolicyMethodPolicy.shouldAbsorbPassThroughSecurityException("equals"));
        assertFalse(NetworkPolicyMethodPolicy.shouldAbsorbPassThroughSecurityException("asBinder"));
        assertFalse(NetworkPolicyMethodPolicy.shouldAbsorbPassThroughSecurityException("transact"));
        assertFalse(NetworkPolicyMethodPolicy.shouldAbsorbPassThroughSecurityException("getUidPolicy"));
        assertFalse(NetworkPolicyMethodPolicy.shouldAbsorbPassThroughSecurityException("setUidPolicy"));
        assertFalse(NetworkPolicyMethodPolicy.shouldAbsorbPassThroughSecurityException(null));
    }
}
