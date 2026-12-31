package top.niunaijun.blackbox.fake.service;

import java.lang.reflect.InvocationTargetException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Shared identity-absorption rules for guest system-service calls
 * (final25 matrix audit, docs/identity-absorption-matrix.md).
 *
 * <p>A guest process carries four identities at once: the host UID it
 * actually runs under, a virtual userId, the guest package name, and stub
 * components. A system service that validates the presented package/UID
 * against the calling UID rejects the call, usually with a
 * SecurityException that native guests treat as fatal. The generic,
 * package-agnostic remedy used across services is:
 *
 * <ol>
 *   <li>rewrite an argument that is exactly the guest package (or the
 *       guest virtual UID/appId, for methods whose integer argument is
 *       known to be a UID) to the host identity the process really runs
 *       under, then forward — the platform still decides, no permission
 *       is fabricated;</li>
 *   <li>if the platform still rejects with SecurityException, absorb it
 *       and answer the ordinary failure value for the return type instead
 *       of letting it crash the guest.</li>
 * </ol>
 *
 * <p>Pure JVM (no Android types) so the rules are unit-testable.
 */
public final class IdentityAbsorptionPolicy {

    /**
     * INotificationManager methods whose integer argument is a UID (the
     * guest presents its virtual UID/appId, which the service cannot match
     * to the host calling UID). Restricted to named methods so a
     * notification id that happens to equal the guest appId is never
     * rewritten.
     */
    private static final Set<String> NOTIFICATION_UID_METHODS =
            Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
                    "areNotificationsEnabled",
                    "areNotificationsPaused",
                    "canUseFullScreenIntent",
                    "getImportance",
                    "getNotificationChannelForPackage",
                    "getNotificationChannelsForPackage",
                    "getNotificationChannelGroupsForPackage",
                    "getActiveNotifications",
                    "getHistoricalNotifications"
            )));

    private IdentityAbsorptionPolicy() {
    }

    public static boolean isNotificationUidMethod(String methodName) {
        return methodName != null && NOTIFICATION_UID_METHODS.contains(methodName);
    }

    /**
     * Rewrite every String argument exactly equal to the guest package to
     * the host package. Other strings (attribution tags, channel ids,
     * component class names, other packages) are untouched.
     *
     * @return number of arguments rewritten
     */
    public static int rewriteGuestPackage(Object[] args, String guestPkg, String hostPkg) {
        if (args == null || guestPkg == null || hostPkg == null
                || guestPkg.equals(hostPkg)) {
            return 0;
        }
        int rewritten = 0;
        for (int i = 0; i < args.length; i++) {
            if (guestPkg.equals(args[i])) {
                args[i] = hostPkg;
                rewritten++;
            }
        }
        return rewritten;
    }

    /**
     * Rewrite every Integer argument equal to the guest virtual UID or
     * guest appId to the host UID. Callers must only use this for methods
     * whose integer arguments are UIDs (see {@link #isNotificationUidMethod}).
     *
     * @return number of arguments rewritten
     */
    public static int rewriteGuestUid(Object[] args, int guestUid, int guestAppId,
                                      int hostUid) {
        if (args == null || hostUid <= 0) {
            return 0;
        }
        int rewritten = 0;
        for (int i = 0; i < args.length; i++) {
            if (args[i] instanceof Integer) {
                int value = (Integer) args[i];
                if ((guestUid > 0 && value == guestUid)
                        || (guestAppId > 0 && value == guestAppId)) {
                    if (value != hostUid) {
                        args[i] = hostUid;
                        rewritten++;
                    }
                }
            }
        }
        return rewritten;
    }

    /** Unwrap reflective invocation wrappers to the real failure. */
    public static Throwable unwrap(Throwable e) {
        while (e instanceof InvocationTargetException && e.getCause() != null) {
            e = e.getCause();
        }
        return e;
    }

    /**
     * Ordinary failure value for a method whose call was rejected for
     * identity reasons: false/0 for primitives, an empty list for list
     * returns (callers iterate these), null otherwise. Never a fabricated
     * success value such as MODE_ALLOWED or PERMISSION_GRANTED.
     */
    public static Object safeDefault(Class<?> returnType) {
        if (returnType == null || returnType == void.class) return null;
        if (returnType == boolean.class) return false;
        if (returnType == int.class) return 0;
        if (returnType == long.class) return 0L;
        if (returnType == float.class) return 0f;
        if (returnType == double.class) return 0d;
        if (returnType == short.class) return (short) 0;
        if (returnType == byte.class) return (byte) 0;
        if (returnType == char.class) return (char) 0;
        if (List.class.isAssignableFrom(returnType)) return new ArrayList<>();
        return null;
    }
}
