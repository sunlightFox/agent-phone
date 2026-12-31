package top.niunaijun.blackbox.fake.service;

/**
 * Pure decision logic for guest bindService / bindIsolatedService /
 * bindServiceInstance calls.
 *
 * A guest-owned service (the guest's own package, or anything the virtual
 * package manager resolved inside the guest) must never reach the real
 * ActivityManager with its original component: the guest process runs under
 * the host uid, so the system rejects the bind to the guest's non-exported
 * component with a SecurityException. Native guests (e.g. a browser's
 * sandboxed-process launcher) treat that exception as fatal. Such binds may
 * only go out rewritten to a host stub service; when no stub could be
 * produced (server frozen/dead, resolve throttled, ...) the bind is absorbed
 * locally with the platform's ordinary "not bound" result instead.
 *
 * Binds to genuinely external components (host package, open system
 * packages, other installed apps' exported services, unresolved implicit
 * intents) keep passing through to the system unchanged.
 */
public final class BindServicePolicy {

    public enum Decision {
        /** Rewrite to the host stub service and bind that. */
        PROXY_STUB,
        /** Hand the original call to the real ActivityManager. */
        PASSTHROUGH_ORIGINAL,
        /** Answer locally with {@link #ABSORBED_RESULT}; never call the system. */
        ABSORB
    }

    /**
     * IActivityManager.bindService* return 0 for "not bound"; ContextImpl
     * turns that into a plain {@code false} from bindService, while a
     * negative result (or a thrown SecurityException) is fatal to callers
     * that do not expect it.
     */
    public static final int ABSORBED_RESULT = 0;

    /** ServiceInfo.FLAG_ISOLATED_PROCESS (mirrored to stay pure-JVM). */
    public static final int FLAG_ISOLATED_PROCESS = 0x00000002;

    private BindServicePolicy() {
    }

    /** Whether the guest service declares an isolated process. Such services
     * must be bound through a host stub that is itself isolatedProcess=true;
     * a plain stub cannot take an instance name and the guest's child
     * process never starts. */
    public static boolean isIsolatedService(int serviceInfoFlags) {
        return (serviceInfoFlags & FLAG_ISOLATED_PROCESS) != 0;
    }

    /**
     * Instance name presented to the system for an isolated stub bind. It
     * must be unique per guest process slot (two guest child processes
     * sharing one stub component and instance name would be merged into a
     * single isolated process) while preserving the guest's own instance
     * distinction.
     */
    public static String isolatedInstanceName(String stubInstance, String guestInstance) {
        String base = stubInstance == null || stubInstance.isEmpty()
                ? "guest" : stubInstance;
        if (guestInstance == null || guestInstance.isEmpty()) return base;
        return base + "_" + guestInstance.replaceAll("[^A-Za-z0-9_.-]", "_");
    }

    /**
     * Whether the bind target belongs to the guest itself: explicit
     * component/package equal to the guest package, or resolved by the
     * virtual package manager (guest-installed service, possibly in another
     * guest package).
     */
    public static boolean isGuestOwned(String targetPackage, String guestPackage,
                                       boolean resolvedInGuest) {
        if (resolvedInGuest) return true;
        return targetPackage != null && targetPackage.equals(guestPackage);
    }

    /**
     * @param targetPackage        component package, else intent package, else null
     * @param guestPackage         package of the calling guest process
     * @param hostPackage          host (container) package
     * @param resolvedInGuest      virtual PM resolved the service inside the guest
     * @param openPackage          target is an open system package
     * @param proxyComponentPackage component package of the stub intent the
     *                             server produced, or null if it produced none
     *                             (including the legacy failure mode of handing
     *                             the original guest intent back)
     */
    /**
     * Calling package to present to the system for a bind leaving the
     * guest. The guest process runs under the host uid, so presenting
     * the guest package makes uid/package validators (system service
     * brokers, account/GMS-style clients) reject the bind with
     * "unknown calling package" and callers that await the connection
     * hang instead of degrading. The host package is the truthful
     * identity for the calling uid. Other calling packages (already
     * host, or a genuinely different caller) pass through unchanged.
     */
    public static String presentCallingPackage(String callingPackage,
                                               String guestPackage,
                                               String hostPackage) {
        if (callingPackage != null && callingPackage.equals(guestPackage)
                && hostPackage != null) {
            return hostPackage;
        }
        return callingPackage;
    }

    public static Decision decide(String targetPackage, String guestPackage,
                                  String hostPackage, boolean resolvedInGuest,
                                  boolean openPackage, String proxyComponentPackage) {
        return decide(targetPackage, guestPackage, hostPackage, resolvedInGuest,
                openPackage, proxyComponentPackage, false, false);
    }

    /**
     * @param explicitComponent bind intent names a concrete component
     * @param targetSystemPackage target is a real platform (system) package
     *                            that is not installed inside the guest space
     */
    public static Decision decide(String targetPackage, String guestPackage,
                                  String hostPackage, boolean resolvedInGuest,
                                  boolean openPackage, String proxyComponentPackage,
                                  boolean explicitComponent,
                                  boolean targetSystemPackage) {
        if (proxyComponentPackage != null && proxyComponentPackage.equals(hostPackage)) {
            return Decision.PROXY_STUB;
        }
        if (isGuestOwned(targetPackage, guestPackage, resolvedInGuest)) {
            return Decision.ABSORB;
        }
        if (explicitComponent && targetSystemPackage && !openPackage
                && targetPackage != null && !targetPackage.equals(hostPackage)) {
            // Platform broker services attest the caller by package +
            // signing certificate against an allowlist. A guest process
            // can present neither identity truthfully: the guest package
            // matches its certificate but not the calling uid, the host
            // package matches the uid but not any allowlist. Passing the
            // bind through therefore connects and then hangs the client
            // awaiting a callback the broker silently refuses. The
            // truthful virtual semantics is that this package is not
            // installed in the guest space, so answer "not bound"
            // locally and let the client library take its standard
            // service-unavailable degradation path. Installing the
            // dependency inside the guest space (resolvedInGuest) or an
            // open system package still binds normally.
            return Decision.ABSORB;
        }
        // Host/open/external/implicit targets are legitimate system binds.
        return Decision.PASSTHROUGH_ORIGINAL;
    }
}
