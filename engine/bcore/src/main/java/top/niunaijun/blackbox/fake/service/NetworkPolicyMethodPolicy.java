package top.niunaijun.blackbox.fake.service;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/** Pure method classification and conservative no-change return values for privileged net policy APIs. */
public final class NetworkPolicyMethodPolicy {
    public enum Action {
        ABSORB_SETTER,
        READ_THROUGH,
        PASS_THROUGH
    }

    private static final Set<String> PRIVILEGED_SETTERS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            // INetworkManagementService cleartext and per-UID policy mutations.
            "setUidCleartextNetworkPolicy", "setUidNetworkPolicy", "setUidPolicy",
            "clearUidNetworkPolicy", "addUidPolicy", "removeUidPolicy", "setUidPolicies",
            // Firewall rule and chain mutations.
            "setFirewallUidRule", "setFirewallUidRules", "setFirewallChainEnabled",
            "setFirewallEnabled", "setFirewallInterfaceRule", "setFirewallEgressSourceRule",
            "setFirewallEgressDestRule", "setInterfaceConfig", "clearInterfaceAddresses",
            "setInterfaceDown", "setInterfaceUp", "setMtu", "setIPv6PrivacyExtensions",
            "disableIpv6", "enableIpv6", "setIPv6AddrGenMode", "setDnsForwarders",
            "setPermission", "setNetworkPermission", "setDataSaverModeEnabled",
            "setUidNetworkRules", "setUidFirewallRule", "setUidFirewallRules",
            "setInterfaceQuota", "removeInterfaceQuota", "setInterfaceAlert",
            "removeInterfaceAlert", "setGlobalAlert", "setUidCounterSet",
            "enableBandwidthControl", "disableBandwidthControl", "setBandwidthControlEnabled",
            // Other privileged network_management mutations. These APIs act on
            // host interfaces/routes and must not let a guest mutate host state.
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
            // INetworkPolicyManager data-saver and metered-network policy mutations.
            "setRestrictBackground", "setUidMeteredNetworkBlacklist",
            "setUidMeteredNetworkWhitelist", "setUidOnMeteredNetworkAllowlist",
            "setUidOnMeteredNetworkDenylist", "setUidPolicyForPowerRestrictions",
            "setDeviceIdleMode", "setAppIdleWhitelist", "setRestrictPower",
            "setLowPowerStandbyActive", "setWifiMeteredOverride",
            "setMeteredNetworkAllowlist", "setMeteredNetworkDenylist",
            "setNetworkPolicies", "setNetworkTemplateEnabled", "setUidRules"
    )));

    private NetworkPolicyMethodPolicy() {}

    public static Action classify(String methodName) {
        if (methodName == null) return Action.PASS_THROUGH;
        if (PRIVILEGED_SETTERS.contains(methodName)) return Action.ABSORB_SETTER;
        if (methodName.startsWith("get") || methodName.startsWith("is")
                || methodName.startsWith("has") || methodName.startsWith("list")) {
            return Action.READ_THROUGH;
        }
        return Action.PASS_THROUGH;
    }

    /**
     * Whether a denied pass-through call can safely return the method's no-change value.
     * Binder/Object identity methods must retain their normal semantics even if denied.
     */
    public static boolean shouldAbsorbPassThroughSecurityException(String methodName) {
        if (methodName == null || classify(methodName) != Action.PASS_THROUGH) return false;
        return !"toString".equals(methodName)
                && !"hashCode".equals(methodName)
                && !"equals".equals(methodName)
                && !"asBinder".equals(methodName)
                && !"getInterfaceDescriptor".equals(methodName)
                && !"pingBinder".equals(methodName)
                && !"isBinderAlive".equals(methodName)
                && !"transact".equals(methodName)
                && !"dump".equals(methodName)
                && !"dumpAsync".equals(methodName)
                && !"queryLocalInterface".equals(methodName)
                && !"linkToDeath".equals(methodName)
                && !"unlinkToDeath".equals(methodName);
    }

    /** Returns a no-change result compatible with the reflected method's declared return type. */
    public static Object noChangeValue(Class<?> returnType) {
        if (returnType == null || returnType == Void.TYPE) return null;
        if (returnType == Boolean.TYPE || returnType == Boolean.class) return Boolean.FALSE;
        if (returnType == Byte.TYPE || returnType == Byte.class) return Byte.valueOf((byte) 0);
        if (returnType == Short.TYPE || returnType == Short.class) return Short.valueOf((short) 0);
        if (returnType == Integer.TYPE || returnType == Integer.class) return Integer.valueOf(0);
        if (returnType == Long.TYPE || returnType == Long.class) return Long.valueOf(0L);
        if (returnType == Float.TYPE || returnType == Float.class) return Float.valueOf(0f);
        if (returnType == Double.TYPE || returnType == Double.class) return Double.valueOf(0d);
        if (returnType == Character.TYPE || returnType == Character.class) return Character.valueOf('\0');
        return null;
    }
}
