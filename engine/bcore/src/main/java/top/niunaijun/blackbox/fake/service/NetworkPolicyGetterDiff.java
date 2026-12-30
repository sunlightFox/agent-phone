package top.niunaijun.blackbox.fake.service;

import java.lang.reflect.Array;
import java.util.Collection;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Pure diff-evidence helpers for privileged network-policy getters.
 *
 * <p>Getters are passed through to the real host service unchanged; this
 * class only describes what happened (method name, declared return type,
 * bounded value summary, exception classification) so a guest observation
 * can be diffed against the same getter read on the host. It never
 * fabricates or rewrites a value, and it is package-name agnostic.
 *
 * <p>Evidence logging is rate limited per key: the first occurrence logs
 * immediately, repeats inside the interval are counted and reported as
 * {@code suppressed=N} on the next emitted line. Callers must check the
 * limiter before building any log string, so a hot getter path pays only
 * one concurrent-map lookup and no formatting or identity work.
 */
public final class NetworkPolicyGetterDiff {
    /** Outcome of one getter invocation, as recorded in diff evidence. */
    public enum Outcome {
        /** Real host value returned to the guest unchanged. */
        VALUE,
        /** Real host value was null; returned unchanged. */
        NULL_VALUE,
        /** Host denied the read; conservative no-change default returned. */
        DEFAULTED_SECURITY,
        /** Non-security failure rethrown to the guest unchanged. */
        RETHROWN
    }

    private NetworkPolicyGetterDiff() {}

    /**
     * Classifies a failure for diff evidence without leaking its message
     * (messages can carry uids, paths or OEM-specific text). The cause
     * chain is walked because reflective invocation wraps the real error.
     * Remote/dead-object errors are matched by class name so this stays
     * pure Java and unit-testable off-device.
     */
    public static String classifyException(Throwable error) {
        if (error == null) return "none";
        Throwable current = error;
        for (int depth = 0; current != null && depth < 8; depth++) {
            if (current instanceof SecurityException) return "security_exception";
            String name = current.getClass().getName();
            if ("android.os.DeadObjectException".equals(name)
                    || "android.os.DeadSystemException".equals(name)) {
                return "dead_object";
            }
            if ("android.os.RemoteException".equals(name)
                    || name.startsWith("android.os.RemoteException$")) {
                return "remote_exception";
            }
            if (current instanceof IllegalArgumentException) return "illegal_argument";
            if (current instanceof IllegalStateException) return "illegal_state";
            if (current instanceof NullPointerException) return "null_pointer";
            if (current instanceof ClassCastException) return "class_cast";
            if (current instanceof UnsupportedOperationException) return "unsupported_operation";
            Throwable cause = current.getCause();
            if (cause == null || cause == current) break;
            current = cause;
        }
        return "other_" + error.getClass().getSimpleName();
    }

    /**
     * Bounded, diffable summary of a getter result. Scalars are verbatim
     * (policy ints/booleans are the fields being diffed); strings, arrays
     * and collections contribute only their size so evidence lines stay
     * small and never copy guest-visible contents into the log.
     */
    public static String summarizeValue(Object value) {
        if (value == null) return "null";
        if (value instanceof Number || value instanceof Boolean || value instanceof Character) {
            return String.valueOf(value);
        }
        if (value instanceof String) return "string_len=" + ((String) value).length();
        Class<?> type = value.getClass();
        if (type.isArray()) {
            return "array_len=" + Array.getLength(value)
                    + " component=" + type.getComponentType().getSimpleName();
        }
        if (value instanceof Collection) return "collection_size=" + ((Collection<?>) value).size();
        if (value instanceof Map) return "map_size=" + ((Map<?, ?>) value).size();
        return "object=" + type.getSimpleName();
    }

    /** Declared return type as a stable evidence token (e.g. {@code int}, {@code int[]}). */
    public static String returnTypeName(Class<?> returnType) {
        if (returnType == null) return "unknown";
        if (returnType.isArray()) return returnTypeName(returnType.getComponentType()) + "[]";
        return returnType.getSimpleName();
    }

    /**
     * One grep-able evidence line:
     * {@code getter_diff service=.. method=.. return=.. outcome=.. value=.. exception=.. suppressed=..}
     */
    public static String formatEvidence(String serviceName, String methodName, Class<?> returnType,
                                        Outcome outcome, Object value, Throwable error,
                                        long suppressed) {
        return "getter_diff service=" + serviceName
                + " method=" + methodName
                + " return=" + returnTypeName(returnType)
                + " outcome=" + outcome.name().toLowerCase(java.util.Locale.ROOT)
                + " value=" + summarizeValue(value)
                + " exception=" + classifyException(error)
                + " suppressed=" + suppressed;
    }

    /**
     * Bounded per-key rate limiter. {@link #tryAcquire} returns the number
     * of occurrences suppressed since the last emitted line (&ge;0) when
     * the caller may log now, or {@code -1} when this occurrence must stay
     * silent. The key set is capped so a guest cycling method names cannot
     * grow the map without bound; unseen keys past the cap are suppressed.
     */
    public static final class RateLimiter {
        public static final long DEFAULT_INTERVAL_MS = 60_000L;
        public static final int DEFAULT_MAX_KEYS = 128;

        private final long intervalMs;
        private final int maxKeys;
        private final ConcurrentHashMap<String, long[]> state = new ConcurrentHashMap<>();

        public RateLimiter() {
            this(DEFAULT_INTERVAL_MS, DEFAULT_MAX_KEYS);
        }

        public RateLimiter(long intervalMs, int maxKeys) {
            this.intervalMs = Math.max(0L, intervalMs);
            this.maxKeys = Math.max(1, maxKeys);
        }

        public long tryAcquire(String key, long nowMs) {
            if (key == null) return -1L;
            long[] entry = state.get(key);
            if (entry == null) {
                if (state.size() >= maxKeys) return -1L;
                long[] fresh = new long[]{nowMs, 0L};
                entry = state.putIfAbsent(key, fresh);
                if (entry == null) return 0L;
            }
            synchronized (entry) {
                if (nowMs - entry[0] >= intervalMs) {
                    long suppressed = entry[1];
                    entry[0] = nowMs;
                    entry[1] = 0L;
                    return suppressed;
                }
                entry[1]++;
                return -1L;
            }
        }

        int keyCount() {
            return state.size();
        }
    }
}
