package top.niunaijun.blackbox.utils;

import java.lang.reflect.Field;

/**
 * Rewrites an android.content.AttributionSource so the identity it presents
 * matches the process actually making the call.
 *
 * Guest processes run under the host uid but carry a guest context whose
 * attribution source names the guest uid/package. Any system call that
 * validates it (provider calls during process pull-up / relaunch, app-ops,
 * settings, ...) then fails with "Calling uid <host> doesn't match source
 * uid <guest>".
 *
 * The real layout (Android 12+) is AttributionSource.mAttributionSourceState
 * -> AttributionSourceState{uid, packageName, ..., next}. Earlier fixers
 * looked for mUid/mPackageName directly on AttributionSource, found nothing,
 * and silently did nothing. This walks the state chain (including {@code
 * next}) and also tolerates the legacy flat-field layout. Pure reflection,
 * no Android dependencies, so it is unit-testable with fakes.
 */
public final class AttributionSourceFixer {

    private AttributionSourceFixer() {
    }

    /** Returns true if any uid/package field was rewritten. */
    public static boolean fix(Object attributionSource, int uid, String packageName) {
        if (attributionSource == null) return false;
        boolean changed = false;
        Object state = readField(attributionSource, "mAttributionSourceState");
        if (state != null) {
            changed |= fixStateChain(state, uid, packageName);
        }
        // Legacy/alternate flat layout on the source object itself.
        changed |= writeIntField(attributionSource, uid, "mUid", "uid");
        if (packageName != null) {
            changed |= writeStringField(attributionSource, packageName,
                    "mPackageName", "packageName");
        }
        return changed;
    }

    private static boolean fixStateChain(Object state, int uid, String packageName) {
        boolean changed = false;
        // Bound the walk: a corrupt/cyclic chain must not hang the caller.
        for (int depth = 0; state != null && depth < 16; depth++) {
            changed |= writeIntField(state, uid, "uid", "mUid");
            if (packageName != null) {
                changed |= writeStringField(state, packageName, "packageName", "mPackageName");
            }
            state = readField(state, "next");
        }
        return changed;
    }

    private static Object readField(Object target, String name) {
        Field field = findField(target.getClass(), name);
        if (field == null) return null;
        try {
            field.setAccessible(true);
            return field.get(target);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static boolean writeIntField(Object target, int value, String... names) {
        for (String name : names) {
            Field field = findField(target.getClass(), name);
            if (field == null || field.getType() != int.class) continue;
            try {
                field.setAccessible(true);
                if (field.getInt(target) != value) {
                    field.setInt(target, value);
                    return true;
                }
                return false;
            } catch (Throwable ignored) {
                return false;
            }
        }
        return false;
    }

    private static boolean writeStringField(Object target, String value, String... names) {
        for (String name : names) {
            Field field = findField(target.getClass(), name);
            if (field == null || field.getType() != String.class) continue;
            try {
                field.setAccessible(true);
                if (!value.equals(field.get(target))) {
                    field.set(target, value);
                    return true;
                }
                return false;
            } catch (Throwable ignored) {
                return false;
            }
        }
        return false;
    }

    private static Field findField(Class<?> clazz, String name) {
        for (Class<?> c = clazz; c != null; c = c.getSuperclass()) {
            try {
                return c.getDeclaredField(name);
            } catch (NoSuchFieldException ignored) {
                // keep walking up
            }
        }
        return null;
    }
}
