package top.niunaijun.blackbox.core.system;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;

/** JVM-only same-package, same-signature crash window and recovery policy. */
public final class GuestCrashCircuitBreaker {
    public static final int DEFAULT_THRESHOLD = 3;
    public static final long DEFAULT_WINDOW_MS = 60_000L;

    private final int threshold;
    private final long windowMs;
    private final Map<String, CrashState> states = new HashMap<>();

    public GuestCrashCircuitBreaker() {
        this(DEFAULT_THRESHOLD, DEFAULT_WINDOW_MS);
    }

    public GuestCrashCircuitBreaker(int threshold, long windowMs) {
        if (threshold < 2) throw new IllegalArgumentException("threshold must be at least 2");
        if (windowMs <= 0) throw new IllegalArgumentException("windowMs must be positive");
        this.threshold = threshold;
        this.windowMs = windowMs;
    }

    public synchronized Snapshot recordCrash(String packageName, String signature, long nowMs) {
        String pkg = normalize(packageName, "unknown");
        String sig = normalize(signature, "unknown");
        CrashState state = states.get(pkg);
        if (state == null || nowMs < state.lastCrashMs) {
            state = new CrashState(sig);
            states.put(pkg, state);
        }
        prune(state, nowMs);
        state.crashes.addLast(nowMs);
        state.lastSignature = sig;
        state.lastCrashMs = nowMs;
        return snapshot(state, nowMs);
    }

    public synchronized Snapshot getSnapshot(String packageName, long nowMs) {
        String pkg = normalize(packageName, "unknown");
        CrashState state = states.get(pkg);
        if (state == null) return Snapshot.empty(windowMs);
        prune(state, nowMs);
        if (state.crashes.isEmpty()) {
            states.remove(pkg);
            return Snapshot.empty(windowMs);
        }
        return snapshot(state, nowMs);
    }

    public synchronized boolean reset(String packageName) {
        return states.remove(normalize(packageName, "unknown")) != null;
    }

    private void prune(CrashState state, long nowMs) {
        long cutoff = nowMs - windowMs;
        Iterator<Long> events = state.crashes.iterator();
        while (events.hasNext()) {
            if (events.next() <= cutoff) events.remove();
            else break;
        }
    }

    private Snapshot snapshot(CrashState state, long nowMs) {
        return new Snapshot(state.crashes.size() >= threshold, state.crashes.size(),
                windowMs, state.lastSignature, state.lastCrashMs);
    }

    private static String normalize(String value, String fallback) {
        return value == null || value.trim().isEmpty() ? fallback : value.trim();
    }

    private static final class CrashState {
        String lastSignature;
        final Deque<Long> crashes = new ArrayDeque<>();
        long lastCrashMs;

        CrashState(String signature) {
            this.lastSignature = signature;
        }
    }

    public static final class Snapshot {
        public final boolean blocked;
        public final int count;
        public final long windowMs;
        public final String lastSignature;
        public final long lastCrashMs;

        Snapshot(boolean blocked, int count, long windowMs, String lastSignature, long lastCrashMs) {
            this.blocked = blocked;
            this.count = count;
            this.windowMs = windowMs;
            this.lastSignature = lastSignature;
            this.lastCrashMs = lastCrashMs;
        }

        static Snapshot empty(long windowMs) {
            return new Snapshot(false, 0, windowMs, null, -1L);
        }
    }
}
