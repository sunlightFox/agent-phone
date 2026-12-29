package top.niunaijun.blackbox.utils;

import java.util.Locale;
import java.util.regex.Pattern;

/** Pure process-name policy shared by Chromium child handling and tests. */
public final class ChromiumProcessPolicy {
    private static final Pattern CHILD_SUFFIX = Pattern.compile(
            "^(sandboxed|privileged)_process\\d*$");

    private ChromiumProcessPolicy() {}

    /** Chromium ContentChildProcessService names end in this suffix. */
    public static boolean isChildProcess(String processName) {
        if (processName == null) return false;
        int colon = processName.lastIndexOf(':');
        if (colon < 0 || colon == processName.length() - 1) return false;
        String suffix = processName.substring(colon + 1).toLowerCase(Locale.ROOT);
        return CHILD_SUFFIX.matcher(suffix).matches();
    }

    public static boolean isMainProcess(String processName, String packageName) {
        return processName != null && packageName != null && processName.equals(packageName);
    }
}
