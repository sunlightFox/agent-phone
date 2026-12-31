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

    private BindServicePolicy() {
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
    public static Decision decide(String targetPackage, String guestPackage,
                                  String hostPackage, boolean resolvedInGuest,
                                  boolean openPackage, String proxyComponentPackage) {
        if (proxyComponentPackage != null && proxyComponentPackage.equals(hostPackage)) {
            return Decision.PROXY_STUB;
        }
        if (isGuestOwned(targetPackage, guestPackage, resolvedInGuest)) {
            return Decision.ABSORB;
        }
        // Host/open/external/implicit targets are legitimate system binds.
        return Decision.PASSTHROUGH_ORIGINAL;
    }
}
