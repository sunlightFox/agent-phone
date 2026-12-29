package top.niunaijun.blackbox.core;

import android.util.Log;

import java.lang.reflect.Method;

import top.niunaijun.blackbox.BcoreDiagnostics;

/** Best-effort hidden-API setup. Failure is diagnostic only and never blocks boot. */
public final class HiddenApiCompat {
    private static final String TAG = "AgentPhoneBcore";
    private static volatile String status = "not_attempted";

    private HiddenApiCompat() {
    }

    public static Result ensure() {
        Throwable nativeFailure = null;
        try {
            if (NativeCore.disableHiddenApi()) {
                status = "native";
                Log.i(TAG, "hidden_api stage=native result=enabled");
                return Result.enabled("native");
            }
            nativeFailure = new IllegalStateException("native_returned_false");
            Log.w(TAG, "hidden_api stage=native result=disabled reason=native_returned_false");
        } catch (Throwable error) {
            nativeFailure = error;
            Log.e(TAG, "hidden_api stage=native result=exception reason="
                    + BcoreDiagnostics.causeChain(error), error);
        }

        try {
            invokeJavaFallback();
            status = "java_fallback";
            Log.i(TAG, "hidden_api stage=java_fallback result=enabled");
            return Result.enabled("java_fallback");
        } catch (Throwable error) {
            status = "unavailable native=" + BcoreDiagnostics.causeChain(nativeFailure)
                    + " java=" + BcoreDiagnostics.causeChain(error);
            Log.e(TAG, "hidden_api stage=java_fallback result=disabled reason=" + status, error);
            return Result.disabled(status);
        }
    }

    public static String status() {
        return status;
    }

    /**
     * Uses the meta-reflection route used by old Android compatibility shims. Directly
     * reflecting VMRuntime is blocked on some targetSdk 35 builds, so this remains best effort.
     */
    private static void invokeJavaFallback() throws Exception {
        Method metaForName = Class.class.getDeclaredMethod("forName", String.class);
        Method metaGetDeclaredMethod = Class.class.getDeclaredMethod(
                "getDeclaredMethod", String.class, Class[].class);
        Class<?> vmRuntime = (Class<?>) metaForName.invoke(null, "dalvik.system.VMRuntime");
        Method getRuntime = (Method) metaGetDeclaredMethod.invoke(
                vmRuntime, "getRuntime", (Object) new Class<?>[0]);
        Method setHiddenApiExemptions = (Method) metaGetDeclaredMethod.invoke(
                vmRuntime, "setHiddenApiExemptions", (Object) new Class<?>[]{String[].class});
        Object runtime = getRuntime.invoke(null);
        setHiddenApiExemptions.invoke(runtime, (Object) new String[]{"L"});
    }

    public static final class Result {
        public final boolean enabled;
        public final String path;
        public final String reason;

        private Result(boolean enabled, String path, String reason) {
            this.enabled = enabled;
            this.path = path;
            this.reason = reason;
        }

        private static Result enabled(String path) {
            return new Result(true, path, "enabled");
        }

        private static Result disabled(String reason) {
            return new Result(false, "unavailable", reason);
        }
    }
}
