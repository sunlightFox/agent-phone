package top.niunaijun.blackbox.core.system;

import android.app.ActivityManager;
import android.app.ApplicationExitInfo;
import android.content.Context;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;

import java.io.BufferedReader;
import java.io.Closeable;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import top.niunaijun.blackbox.EngineDiag;
import top.niunaijun.blackbox.utils.ChromiumProcessPolicy;
import top.niunaijun.blackbox.utils.NativeCrashEvidence;

/** Bounded server-side collection of native process exit evidence. */
public final class GuestNativeCrashDiagnostics {
    private static final int MAX_TRACE_BYTES = 48 * 1024;
    private static final int MAX_MAP_LINES = 8;

    private GuestNativeCrashDiagnostics() {}

    /** Capture the pre-crash loader context while the guest is still alive. */
    public static void logBindContext(String pkg, String process, int pid,
            android.content.pm.ApplicationInfo info, ClassLoader loader) {
        if (ChromiumProcessPolicy.isChildProcess(process)) return;
        String maps = loadedLibraryMaps(pid);
        EngineDiag.log("native",
                "stage=native_context pkg=" + pkg + " process=" + process
                        + " pid=" + pid + " nativeLibraryDir="
                        + value(info == null ? null : info.nativeLibraryDir)
                        + " sourceDir=" + value(info == null ? null : info.sourceDir)
                        + " splitSourceDirs=" + Arrays.toString(
                                info == null ? null : info.splitSourceDirs)
                        + " sharedLibraryFiles=" + Arrays.toString(
                                info == null ? null : info.sharedLibraryFiles)
                        + " classLoader=" + (loader == null ? "null"
                                : loader.getClass().getName())
                        + " maps=" + maps);
    }

    /** Query after binder death, when ActivityManager has published exit data. */
    public static void logExitLater(final ProcessRecord record) {
        if (record == null || record.pid <= 0) return;
        final int pid = record.pid;
        final String pkg = record.getPackageName();
        final String process = record.processName;
        final Handler handler = new Handler(Looper.getMainLooper());
        scheduleQuery(handler, record, pkg, process, pid, 0);
    }

    private static void scheduleQuery(Handler handler, ProcessRecord record,
            String pkg, String process, int pid, int attempt) {
        long delay = attempt == 0 ? 400L : attempt == 1 ? 900L : 1800L;
        handler.postDelayed(() -> {
            List<ApplicationExitInfo> exits = queryExitReasons(pid);
            if (exits != null && !exits.isEmpty()) {
                logExit(pkg, process, pid, exits.get(0));
                return;
            }
            if (attempt < 2) {
                scheduleQuery(handler, record, pkg, process, pid, attempt + 1);
            } else {
                EngineDiag.log("process", "stage=exit_reason pkg=" + pkg
                        + " process=" + process + " pid=" + pid
                        + " reason=unavailable attempts=3");
            }
        }, delay);
    }

    /** Uses the raw activity binder first, bypassing the guest-facing proxy. */
    @SuppressWarnings("unchecked")
    private static List<ApplicationExitInfo> queryExitReasons(int pid) {
        if (Build.VERSION.SDK_INT < 30) return new ArrayList<>();
        String hostPackage = top.niunaijun.blackbox.BlackBoxCore.getHostPkg();
        try {
            Class<?> serviceManager = Class.forName("android.os.ServiceManager");
            Method getService = serviceManager.getDeclaredMethod("getService", String.class);
            Object binder = getService.invoke(null, Context.ACTIVITY_SERVICE);
            if (binder instanceof android.os.IBinder) {
                Class<?> stub = Class.forName("android.app.IActivityManager$Stub");
                Method asInterface = stub.getDeclaredMethod("asInterface", android.os.IBinder.class);
                Object manager = asInterface.invoke(null, binder);
                Method historical = manager.getClass().getMethod(
                        "getHistoricalProcessExitReasons", String.class, int.class, int.class);
                Object value = historical.invoke(manager, hostPackage, pid, 3);
                List<ApplicationExitInfo> raw = asExitList(value);
                if (raw != null && !raw.isEmpty()) return raw;
            }
        } catch (Throwable ignored) {
            // Fall back to the public wrapper below. The failure is included
            // in the final unavailable record rather than affecting the guest.
        }
        try {
            Context context = top.niunaijun.blackbox.BlackBoxCore.getContext();
            ActivityManager manager = context == null ? null
                    : (ActivityManager) context.getSystemService(Context.ACTIVITY_SERVICE);
            if (manager == null) return new ArrayList<>();
            List<ApplicationExitInfo> exits = manager.getHistoricalProcessExitReasons(
                    hostPackage, pid, 3);
            return exits == null ? new ArrayList<>() : exits;
        } catch (Throwable ignored) {
            return new ArrayList<>();
        }
    }

    @SuppressWarnings("unchecked")
    private static List<ApplicationExitInfo> asExitList(Object value) {
        if (value instanceof List) return (List<ApplicationExitInfo>) value;
        if (value == null) return null;
        try {
            Method getList = value.getClass().getMethod("getList");
            Object list = getList.invoke(value);
            return list instanceof List ? (List<ApplicationExitInfo>) list : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static void logExit(String pkg, String process, int pid,
            ApplicationExitInfo exit) {
        int reason = exit.getReason();
        String description = safeString(exit, "getDescription");
        String trace = readTrace(exit);
        String signal = NativeCrashEvidence.signal(description, trace,
                safeString(exit, "getStatus"));
        String frame = NativeCrashEvidence.libraryFrame(trace);
        String thread = NativeCrashEvidence.threadName(trace);
        String offset = NativeCrashEvidence.libraryOffset(trace);
        String kind = NativeCrashEvidence.isNativeEvidence(reason, description, trace,
                safeString(exit, "getStatus"))
                ? (ChromiumProcessPolicy.isMainProcess(process, pkg)
                        ? "main_native" : "child_native")
                : "other_exit";
        EngineDiag.log("process", "stage=exit_reason pkg=" + pkg
                + " process=" + process + " pid=" + pid + " kind=" + kind
                + " reason=" + reasonLabel(reason) + " status="
                + safeString(exit, "getStatus") + " importance="
                + safeString(exit, "getImportance") + " pssKb="
                + safeString(exit, "getPss") + " rssKb="
                + safeString(exit, "getRss") + " timestamp="
                + safeString(exit, "getTimestamp") + " description="
                + compact(description) + " signal=" + value(signal)
                + " crash_thread=" + value(thread) + " lib_offset=" + value(offset)
                + " lib_frame=" + value(frame) + " trace="
                + NativeCrashEvidence.summarizeTrace(trace));
    }

    private static String readTrace(ApplicationExitInfo exit) {
        InputStream stream = null;
        try {
            Method method = exit.getClass().getMethod("getTraceInputStream");
            Object value = method.invoke(exit);
            if (!(value instanceof InputStream)) return "";
            stream = (InputStream) value;
            byte[] buffer = new byte[MAX_TRACE_BYTES];
            int offset = 0;
            while (offset < buffer.length) {
                int count = stream.read(buffer, offset, buffer.length - offset);
                if (count <= 0) break;
                offset += count;
            }
            return new String(buffer, 0, offset, StandardCharsets.UTF_8);
        } catch (Throwable ignored) {
            return "";
        } finally {
            closeQuietly(stream);
        }
    }

    private static String loadedLibraryMaps(int pid) {
        File maps = new File("/proc/" + pid + "/maps");
        StringBuilder out = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                new FileInputStream(maps), StandardCharsets.UTF_8))) {
            String line;
            int count = 0;
            while ((line = reader.readLine()) != null && count < MAX_MAP_LINES) {
                // Bounded sample of any mapped native library, app-agnostic.
                if (!line.contains(".so")) continue;
                if (out.length() > 0) out.append('|');
                out.append(line.replaceAll("\\s+", "_"));
                count++;
            }
        } catch (Throwable ignored) {
            return "unavailable";
        }
        return out.length() == 0 ? "none" : out.toString();
    }

    private static String reasonLabel(int reason) {
        switch (reason) {
            case 0: return "unknown";
            case 1: return "exit_self";
            case 2: return "signaled";
            case 3: return "low_memory";
            case 4: return "crash";
            case 5: return "crash_native";
            case 6: return "anr";
            case 7: return "initialization_failure";
            case 8: return "permission_change";
            case 9: return "excessive_resource_usage";
            case 10: return "user_requested";
            case 11: return "user_stopped";
            case 12: return "dependency_died";
            case 13: return "other";
            case 14: return "freezer";
            case 15: return "package_state_change";
            case 16: return "package_updated";
            default: return "reason_" + reason;
        }
    }

    private static String safeString(ApplicationExitInfo info, String methodName) {
        try {
            Method method = info.getClass().getMethod(methodName);
            return String.valueOf(method.invoke(info));
        } catch (Throwable ignored) {
            return "unavailable";
        }
    }

    private static String compact(String value) {
        return value == null || value.isEmpty() ? "unavailable"
                : value.replaceAll("\\s+", "_");
    }

    private static String value(String value) {
        return value == null || value.isEmpty() ? "unavailable" : value;
    }

    private static void closeQuietly(Closeable closeable) {
        if (closeable == null) return;
        try { closeable.close(); } catch (Throwable ignored) {}
    }
}
