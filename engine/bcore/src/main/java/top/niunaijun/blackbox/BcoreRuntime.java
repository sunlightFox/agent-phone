package top.niunaijun.blackbox;

import android.app.Application;
import android.content.Context;
import android.os.SystemClock;
import android.util.Log;

import top.niunaijun.blackbox.app.configuration.ClientConfiguration;
import top.niunaijun.blackbox.core.NativeCore;

/** Process-local bootstrap. Workers enter here in the host, providers in :black and :pN. */
public final class BcoreRuntime {
    private static BlackBoxCore instance;
    private static Throwable failure;

    private BcoreRuntime() {}

    public static synchronized BlackBoxCore require(Context context) {
        if (instance != null) return instance;
        if (failure != null) throw new IllegalStateException("Bcore initialization failed", failure);
        long started = SystemClock.elapsedRealtime();
        try {
            // Load before initializing BlackBoxCore, whose fields read framework state.
            if (!NativeCore.disableHiddenApi()) {
                throw new IllegalStateException("Bcore hidden API compatibility unavailable");
            }
            BlackBoxCore core = BlackBoxCore.get();
            String host = context.getPackageName();
            core.doAttachBaseContext(context, new ClientConfiguration() {
                @Override public String getHostPackageName() { return host; }
                @Override public boolean isEnableDaemonService() { return false; }
                @Override public boolean isEnableLauncherActivity() { return false; }
            });
            core.doCreate();
            instance = core;
            return core;
        } catch (RuntimeException | LinkageError e) {
            failure = e;
            throw e;
        } finally {
            Log.i("AgentPhoneBcore", "process=" + Application.getProcessName()
                    + " ready=" + (instance != null)
                    + " initMs=" + (SystemClock.elapsedRealtime() - started));
        }
    }
}
