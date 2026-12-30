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

    /**
     * Binder/Object identity methods. Several match a getter prefix
     * ({@code getInterfaceDescriptor}, {@code isBinderAlive}) but they are
     * not policy fields: they must keep plain pass-through semantics and
     * stay out of getter diff evidence.
     */
    private static final Set<String> IDENTITY_METHODS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "toString", "hashCode", "equals", "asBinder", "getInterfaceDescriptor",
            "pingBinder", "isBinderAlive", "transact", "dump", "dumpAsync",
            "queryLocalInterface", "linkToDeath", "unlinkToDeath"
    )));

    /**
     * Known AIDL getters of the two services, enumerated field by field so
     * every policy field a guest can read (Cronet's cleartext policy
     * included) is explicitly read-through with the real host value. The
     * prefix rule in {@link #classify} remains as the fallback for newer
     * or OEM-added getters; this set is the auditable baseline and must
     * never intersect {@link #PRIVILEGED_SETTERS}.
     */
    private static final Set<String> KNOWN_GETTERS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            // INetworkManagementService (network_management).
            "getUidCleartextNetworkPolicy", "getInterfaceConfig", "listInterfaces",
            "getInterfaceList", "isBandwidthControlEnabled", "getFirewallUidRule",
            "getFirewallChainEnabled", "isFirewallEnabled", "getDnsForwarders",
            // INetworkPolicyManager (netpolicy).
            "getRestrictBackground", "getRestrictBackgroundByCaller", "getUidPolicy",
            "getUidMeteredNetworkBlacklist", "getUidMeteredNetworkWhitelist",
            "getMeteredNetworkAllowlist", "getMeteredNetworkDenylist",
            "getNetworkPolicies", "getWifiMeteredOverride", "getMeteredIfaces",
            "getAppIdleWhitelist", "isUidNetworkingBlocked", "isUidMeteredNetworkAllowed",
            "isNetworkRestricted", "isDataSaverEnabled", "getDataSaverModeEnabled"
    )));

    private NetworkPolicyMethodPolicy() {}

    public static Action classify(String methodName) {
        if (methodName == null) return Action.PASS_THROUGH;
        if (IDENTITY_METHODS.contains(methodName)) return Action.PASS_THROUGH;
        if (PRIVILEGED_SETTERS.contains(methodName)) return Action.ABSORB_SETTER;
        if (KNOWN_GETTERS.contains(methodName)) return Action.READ_THROUGH;
        if (hasGetterPrefix(methodName, "get") || hasGetterPrefix(methodName, "is")
                || hasGetterPrefix(methodName, "has") || hasGetterPrefix(methodName, "list")
                || hasGetterPrefix(methodName, "check") || hasGetterPrefix(methodName, "can")
                || hasGetterPrefix(methodName, "should")) {
            return Action.READ_THROUGH;
        }
        return Action.PASS_THROUGH;
    }

    /** Camel-case getter prefix: {@code getUidPolicy} yes, {@code getaway}/{@code cancelX} no. */
    private static boolean hasGetterPrefix(String methodName, String prefix) {
        return methodName.length() > prefix.length()
                && methodName.startsWith(prefix)
                && Character.isUpperCase(methodName.charAt(prefix.length()));
    }

    /** Whether the name is an enumerated AIDL getter (see {@link #KNOWN_GETTERS}). */
    public static boolean isKnownGetter(String methodName) {
        return methodName != null && KNOWN_GETTERS.contains(methodName);
    }

    /** The per-UID cleartext policy getter Cronet reads during network init. */
    public static boolean isCleartextPolicyGetter(String methodName) {
        return "getUidCleartextNetworkPolicy".equals(methodName);
    }

    /**
     * Whether a denied pass-through call can safely return the method's no-change value.
     * Binder/Object identity methods must retain their normal semantics even if denied.
     */
    public static boolean shouldAbsorbPassThroughSecurityException(String methodName) {
        if (methodName == null || classify(methodName) != Action.PASS_THROUGH) return false;
        return !IDENTITY_METHODS.contains(methodName);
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
