package top.niunaijun.blackbox.core.system;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;

/**
 * Small, platform-free crash-loop gate.  A key includes the process name so a
 * renderer or sandbox process cannot consume the main process' budget.
 */
public final class CrashFuse {
    public interface Clock { long nowMs(); }

    public static final long DEFAULT_SHORT_LIFE_MS = 60_000L;
    public static final long DEFAULT_WINDOW_MS = 120_000L;
    public static final int DEFAULT_FAILURES = 3;
    public static final long DEFAULT_COOLDOWN_MS = 30_000L;
    public static final long DEFAULT_MAX_COOLDOWN_MS = 10 * 60_000L;

    public static final class Key {
        public final String packageName;
        public final String processName;
        public final int userId;
        public Key(String packageName, String processName, int userId) {
            this.packageName = packageName == null ? "" : packageName;
            this.processName = processName == null ? "" : processName;
            this.userId = userId;
        }
        @Override public boolean equals(Object o) {
            if (!(o instanceof Key)) return false;
            Key k = (Key) o;
            return userId == k.userId && packageName.equals(k.packageName)
                    && processName.equals(k.processName);
        }
        @Override public int hashCode() {
            int h = packageName.hashCode();
            h = 31 * h + processName.hashCode();
            return 31 * h + userId;
        }
    }

    public static final class Gate {
        public final boolean allowed;
        public final boolean probe;
        public final int failures;
        public final long cooldownRemainingMs;
        public final String reason;
        private Gate(boolean allowed, boolean probe, int failures, long remaining, String reason) {
            this.allowed = allowed; this.probe = probe; this.failures = failures;
            this.cooldownRemainingMs = remaining; this.reason = reason;
        }
    }

    private static final class State {
        final ArrayDeque<Long> shortDeaths = new ArrayDeque<>();
        long cooldownUntil;
        long cooldownMs;
        boolean probeInFlight;
        long lastManualProbeAt;
        boolean hasManualProbe;
    }

    private final Clock clock;
    private final long shortLifeMs, windowMs, cooldownMs, maxCooldownMs;
    private final int failuresToOpen;
    private final Map<Key, State> states = new HashMap<>();

    public CrashFuse(Clock clock) {
        this(clock, DEFAULT_SHORT_LIFE_MS, DEFAULT_WINDOW_MS, DEFAULT_FAILURES,
                DEFAULT_COOLDOWN_MS, DEFAULT_MAX_COOLDOWN_MS);
    }

    public CrashFuse(Clock clock, long shortLifeMs, long windowMs, int failuresToOpen,
                     long cooldownMs, long maxCooldownMs) {
        if (clock == null || shortLifeMs <= 0 || windowMs <= 0 || failuresToOpen < 2
                || cooldownMs <= 0 || maxCooldownMs < cooldownMs) throw new IllegalArgumentException();
        this.clock = clock; this.shortLifeMs = shortLifeMs; this.windowMs = windowMs;
        this.failuresToOpen = failuresToOpen; this.cooldownMs = cooldownMs;
        this.maxCooldownMs = maxCooldownMs;
    }

    /** Check before creating a process. Manual attempts may consume one probe. */
    public synchronized Gate beforeStart(Key key, boolean manual) {
        State state = states.get(key);
        if (state == null) return new Gate(true, false, 0, 0, "closed");
        long now = clock.nowMs();
        prune(state, now);
        if (state.cooldownUntil <= now) {
            if (state.cooldownUntil != 0 && !state.probeInFlight) {
                state.probeInFlight = true;
                return new Gate(true, true, state.shortDeaths.size(), 0, "half_open_probe");
            }
            if (state.cooldownUntil != 0 && state.probeInFlight)
                return new Gate(false, false, state.shortDeaths.size(), 0, "probe_in_flight");
            return new Gate(true, false, state.shortDeaths.size(), 0, "closed");
        }
        // Manual probe is rate-limited: daemon/service auto-restarts arrive
        // through the same AMS path as manual starts, so an unlimited manual
        // probe bypasses the cooldown forever (failures in the hundreds).
        if (manual && !state.probeInFlight && (!state.hasManualProbe || now - state.lastManualProbeAt >= cooldownMs)) {
            state.probeInFlight = true;
            state.lastManualProbeAt = now;
            state.hasManualProbe = true;
            return new Gate(true, true, state.shortDeaths.size(), state.cooldownUntil - now,
                    "manual_probe");
        }
        return new Gate(false, false, state.shortDeaths.size(), state.cooldownUntil - now,
                "cooldown");
    }

    /** Record a death. A non-empty reason denotes an intentional stop. */
    public synchronized Gate onDeath(Key key, long uptimeMs, String killReason) {
        State state = states.get(key);
        if (state == null) state = new State();
        states.put(key, state);
        long now = clock.nowMs();
        if (killReason != null && !killReason.trim().isEmpty()) {
            state.probeInFlight = false;
            if (state.cooldownUntil <= now) states.remove(key);
            return new Gate(true, false, 0, 0, "intentional_stop");
        }
        if (uptimeMs >= shortLifeMs) {
            states.remove(key);
            return new Gate(true, false, 0, 0, "long_lived");
        }
        prune(state, now);
        state.shortDeaths.addLast(now);
        if (state.shortDeaths.size() >= failuresToOpen) {
            long next = state.cooldownMs == 0 ? cooldownMs
                    : Math.min(maxCooldownMs, state.cooldownMs * 2);
            state.cooldownMs = next;
            state.cooldownUntil = now + next;
            state.probeInFlight = false;
            return new Gate(false, false, state.shortDeaths.size(), next, "opened");
        }
        state.probeInFlight = false;
        return new Gate(true, false, state.shortDeaths.size(), 0, "counted");
    }

    /** Startup failed before a binder death could be delivered. Count it as a short failure. */
    public synchronized Gate onStartFailure(Key key) {
        return onDeath(key, 0L, null);
    }

    public synchronized boolean isOpen(Key key) {
        State state = states.get(key);
        return state != null && state.cooldownUntil > clock.nowMs();
    }

    private void prune(State state, long now) {
        long cutoff = now - windowMs;
        while (!state.shortDeaths.isEmpty() && state.shortDeaths.peekFirst() < cutoff)
            state.shortDeaths.removeFirst();
    }
}
