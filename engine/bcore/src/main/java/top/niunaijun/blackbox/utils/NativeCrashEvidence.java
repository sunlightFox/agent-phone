package top.niunaijun.blackbox.utils;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Bounded, side-effect-free parsing for native exit and tombstone evidence. */
public final class NativeCrashEvidence {
    private static final Pattern SIGNAL = Pattern.compile(
            "(?i)\\b(SIG(?:SEGV|ABRT|SYS|TRAP|BUS|ILL|FPE|KILL|TERM)|signal\\s*[-:=]?\\s*([0-9]+))\\b");
    // Any native library frame, not a specific app's library: a backtrace
    // line naming a .so, or any line naming one as a fallback.
    private static final Pattern LIBRARY_FRAME = Pattern.compile(
            "(?i).*#\\d+\\s+pc\\s+(?:0x[0-9a-f]+|[0-9a-f]+)\\s+\\S+\\.so\\b.*" );
    private static final Pattern LIBRARY = Pattern.compile(
            "(?i).*\\S+\\.so\\b.*" );
    private static final Pattern LIBRARY_PC = Pattern.compile(
            "(?i).*\\bpc\\s+(0x[0-9a-f]+|[0-9a-f]+)\\s+\\S+\\.so\\b.*" );
    private static final Pattern THREAD = Pattern.compile(
            "(?i).*\\b(?:thread|tid)(?:\\s+name)?\\s*[:=]\\s*"
                    + "(?:[0-9]+\\s*)?(?:\\(([^)]+)\\)|([A-Za-z0-9_.:-]+)).*" );
    private static final int MAX_TRACE_CHARS = 4096;

    private NativeCrashEvidence() {}

    public static boolean isNativeReason(int reason) {
        return reason == 5; // ApplicationExitInfo.REASON_CRASH_NATIVE
    }

    /** Treat a signalled exit as native only when its evidence names a crash signal. */
    public static boolean isNativeEvidence(int reason, String... evidence) {
        if (isNativeReason(reason)) return true;
        if (reason != 2) return false; // REASON_SIGNALED may be an intentional kill.
        String value = signal(evidence);
        return "SIGSEGV".equals(value) || "SIGABRT".equals(value)
                || "SIGSYS".equals(value) || "SIGBUS".equals(value)
                || "SIGILL".equals(value) || "SIGFPE".equals(value);
    }

    /** Returns a signal token when the description or trace names one. */
    public static String signal(String... evidence) {
        if (evidence == null) return null;
        String numeric = null;
        for (String value : evidence) {
            if (value == null) continue;
            Matcher matcher = SIGNAL.matcher(value);
            while (matcher.find()) {
                String named = matcher.group(1);
                if (named == null) continue;
                String upper = named.toUpperCase(Locale.ROOT).replaceAll("\\s+", "");
                if (upper.startsWith("SIGNAL")) {
                    if (numeric == null) numeric = "signal_" + matcher.group(2);
                } else {
                    return upper;
                }
            }
        }
        return numeric;
    }

    /** Preserve only useful tombstone lines and bound disk/log volume. */
    public static String summarizeTrace(String trace) {
        if (trace == null || trace.isEmpty()) return "unavailable";
        StringBuilder out = new StringBuilder();
        for (String raw : trace.split("\\R")) {
            String line = raw.trim();
            if (line.isEmpty()) continue;
            String lower = line.toLowerCase(Locale.ROOT);
            if (!(lower.contains("signal") || lower.contains("thread")
                    || lower.contains("backtrace") || lower.contains(".so")
                    || lower.matches(".*#\\d+.*pc.*"))) continue;
            if (out.length() > 0) out.append('|');
            out.append(line.replaceAll("\\s+", "_"));
            if (out.length() >= MAX_TRACE_CHARS) break;
        }
        if (out.length() == 0) {
            String compact = trace.replaceAll("\\s+", "_");
            return compact.substring(0, Math.min(MAX_TRACE_CHARS, compact.length()));
        }
        return out.substring(0, Math.min(MAX_TRACE_CHARS, out.length()));
    }

    /** Extract the first native-library backtrace frame from a bounded trace. */
    public static String libraryFrame(String trace) {
        if (trace == null) return null;
        String fallback = null;
        for (String raw : trace.split("\\R")) {
            String line = raw.trim();
            if (LIBRARY_FRAME.matcher(line).matches()) return line.replaceAll("\\s+", "_");
            if (fallback == null && LIBRARY.matcher(line).matches()) {
                fallback = line.replaceAll("\\s+", "_");
            }
        }
        return fallback;
    }

    /** Returns the PC token from the first native-library frame, when present. */
    public static String libraryOffset(String trace) {
        if (trace == null) return null;
        for (String raw : trace.split("\\R")) {
            Matcher matcher = LIBRARY_PC.matcher(raw.trim());
            if (matcher.matches()) return matcher.group(1);
        }
        return null;
    }

    /** Returns the first named crashing thread, preserving the guest tombstone name. */
    public static String threadName(String trace) {
        if (trace == null) return null;
        for (String raw : trace.split("\\R")) {
            Matcher matcher = THREAD.matcher(raw.trim());
            if (!matcher.matches()) continue;
            String name = matcher.group(1) != null ? matcher.group(1) : matcher.group(2);
            if (name != null && !name.isEmpty()) return name;
        }
        return null;
    }
}
