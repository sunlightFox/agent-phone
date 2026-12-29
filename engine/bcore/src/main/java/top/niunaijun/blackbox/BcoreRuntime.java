package top.niunaijun.blackbox;

import android.app.Application;
import android.content.Context;
import android.os.SystemClock;
import android.util.Log;

import top.niunaijun.blackbox.app.configuration.ClientConfiguration;

/** Process-local, idempotent bootstrap used by the Application and late providers. */
public final class BcoreRuntime {
    private static final String TAG = "AgentPhoneBcore";
    private static final Object LOCK = new Object();
    private static final BcoreInitState STATE = new BcoreInitState();

    private static BlackBoxCore core;
    private static BlackBoxCore instance;
    private static Throwable failure;
    private static String failureStage = "none";
    private static String hiddenApiStatus = "not_attempted";

    private BcoreRuntime() {
    }

    /** Runs the old Application.attachBaseContext callback order. */
    public static void attach(Application application, Context base) {
        synchronized (LOCK) {
            attachLocked(application, base);
        }
    }

    /** Runs BlackBoxCore.doCreate after attach, with the same bounded retry policy. */
    public static void create(Context context) {
        synchronized (LOCK) {
            Application application = findApplication(context);
            if (!STATE.isAttached()) attachLocked(application, context);
            createLocked();
        }
    }

    public static BlackBoxCore require(Context context) {
        long started = SystemClock.elapsedRealtime();
        synchronized (LOCK) {
            try {
                if (instance != null) return instance;
                Application application = findApplication(context);
                if (!STATE.isAttached()) attachLocked(application, context);
                createLocked();
                return instance;
            } catch (Throwable error) {
                if (failure == null) recordFailure("require", error);
                throw initializationException(failureStage, failure == null ? error : failure);
            } finally {
                Log.i(TAG, "process=" + safeProcessName() + " ready=" + (instance != null)
                        + " hiddenApi=" + hiddenApiStatus
                        + " initMs=" + (SystemClock.elapsedRealtime() - started));
            }
        }
    }

    public static String failureReason() {
        synchronized (LOCK) {
            if (failure == null) {
                return "Bcore prewarm pending (hiddenApi=" + hiddenApiStatus + ")";
            }
            return "Bcore initialization failed [" + failureStage + "]: "
                    + BcoreDiagnostics.causeChain(failure)
                    + " (hiddenApi=" + hiddenApiStatus + ")";
        }
    }

    public static String hiddenApiStatus() {
        return hiddenApiStatus;
    }

    /** Used by the bridge to decide whether its one retry can still be useful. */
    public static boolean canRetry() {
        synchronized (LOCK) {
            return STATE.canRetryAttach() || STATE.canRetryCreate();
        }
    }

    private static void attachLocked(Application application, Context base) {
        if (STATE.isAttached()) return;
        if (!STATE.beginAttachAttempt()) {
            throw initializationException(failureStage, failure);
        }
        long started = SystemClock.elapsedRealtime();
        try {
            BlackBoxCore target = BlackBoxCore.get();
            String host = base.getPackageName();
            ClientConfiguration configuration = new ClientConfiguration() {
                @Override public String getHostPackageName() { return host; }
                @Override public boolean isEnableDaemonService() { return false; }
                @Override public boolean isEnableLauncherActivity() { return false; }
            };

            // Old container order is important. Callback failures are isolated so one
            // optional callback cannot prevent the core from receiving its attach call.
            try {
                target.onBeforeMainApplicationAttach(application, base);
            } catch (Throwable callbackError) {
                Log.e(TAG, "onBeforeMainApplicationAttach failed: "
                        + BcoreDiagnostics.causeChain(callbackError), callbackError);
            }
            target.doAttachBaseContext(base, configuration);
            hiddenApiStatus = top.niunaijun.blackbox.core.HiddenApiCompat.status();
            try {
                target.onAfterMainApplicationAttach(application, base);
            } catch (Throwable callbackError) {
                Log.e(TAG, "onAfterMainApplicationAttach failed: "
                        + BcoreDiagnostics.causeChain(callbackError), callbackError);
            }
            core = target;
            STATE.markAttached();
            Log.i(TAG, "attach complete process=" + safeProcessName()
                    + " attachMs=" + (SystemClock.elapsedRealtime() - started));
        } catch (Throwable error) {
            hiddenApiStatus = top.niunaijun.blackbox.core.HiddenApiCompat.status();
            recordFailure("attach", error);
            Log.e(TAG, "attach failed: " + BcoreDiagnostics.causeChain(error), error);
            throw initializationException("attach", error);
        }
    }

    private static void createLocked() {
        if (instance != null) return;
        if (core == null || !STATE.isAttached()) {
            throw initializationException("create", failure);
        }
        if (!STATE.beginCreateAttempt()) {
            throw initializationException(failureStage, failure);
        }
        try {
            core.doCreate();
            instance = core;
            STATE.markCreated();
            failure = null;
            failureStage = "none";
            Log.i(TAG, "create complete process=" + safeProcessName());
        } catch (Throwable error) {
            recordFailure("create", error);
            Log.e(TAG, "create failed: " + BcoreDiagnostics.causeChain(error), error);
            throw initializationException("create", error);
        }
    }

    private static void recordFailure(String stage, Throwable error) {
        failureStage = stage;
        failure = error;
    }

    private static IllegalStateException initializationException(String stage, Throwable error) {
        String suffix = error == null ? "unknown" : BcoreDiagnostics.causeChain(error);
        return new IllegalStateException("Bcore initialization failed [" + stage + "]: " + suffix,
                error);
    }

    private static Application findApplication(Context context) {
        if (context instanceof Application) return (Application) context;
        if (context != null) {
            Context applicationContext = context.getApplicationContext();
            if (applicationContext instanceof Application) return (Application) applicationContext;
        }
        return null;
    }

    private static String safeProcessName() {
        try {
            return Application.getProcessName();
        } catch (Throwable ignored) {
            return "unknown";
        }
    }
}
