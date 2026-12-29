package top.niunaijun.blackbox.app;

import android.app.Activity;
import android.os.Bundle;
import android.os.Process;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewTreeObserver;

import java.lang.ref.WeakReference;
import java.lang.reflect.Method;

import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.EngineDiag;
import top.niunaijun.blackbox.app.configuration.AppLifecycleCallback;
import top.niunaijun.blackbox.fake.service.OffscreenDisplay;

/**
 * Snapshot created in the guest, after resume and attachment. No host
 * task inference. Also the guest-side hook that registers the
 * offscreen control endpoint (dev.agentphone.offscreen.GuestProcessAgent,
 * reflective so bcore does not depend on the offscreen module) whenever
 * a guest Activity resumes while an offscreen config targets this pkg.
 */
public final class GuestActivityEvidence extends AppLifecycleCallback {
    static volatile Bundle current;
    private static volatile WeakReference<Activity> resumedRef;
    private Activity resumed;

    public static Activity currentActivity() {
        WeakReference<Activity> ref = resumedRef;
        Activity a = ref == null ? null : ref.get();
        return (a == null || a.isFinishing() || a.isDestroyed()) ? null : a;
    }

    @Override public void onActivityResumed(Activity activity) {
        resumed = activity;
        resumedRef = new WeakReference<>(activity);
        current = null;
        View decor = activity.getWindow().getDecorView();
        decor.post(() -> {
            if (resumed != activity || activity.isFinishing() || activity.isDestroyed()
                    || !decor.isAttachedToWindow() || decor.getDisplay() == null
                    || BActivityThread.getApplication() != activity.getApplication()) return;
            Bundle info = new Bundle();
            info.putString("package", BActivityThread.getAppPackageName());
            info.putString("process", BActivityThread.getAppProcessName());
            info.putString("activity", activity.getClass().getName());
            info.putInt("pid", Process.myPid());
            info.putInt("displayId", decor.getDisplay().getDisplayId());
            info.putInt("appliedDisplayId", OffscreenDisplay.lastAppliedDisplay);
            info.putBoolean("windowFocused", decor.hasWindowFocus());
            info.putLong("resumedAtMs", SystemClock.elapsedRealtime());
            current = info;
            ViewTreeObserver observer = decor.getViewTreeObserver();
            if (observer.isAlive()) observer.addOnWindowFocusChangeListener(hasFocus -> {
                if (resumed == activity && current != null) current.putBoolean("windowFocused", hasFocus);
            });
            EngineDiag.log("offscreen", "stage=guest_resumed pkg=" + info.getString("package")
                    + " activity=" + activity.getClass().getSimpleName()
                    + " decorDisplay=" + info.getInt("displayId")
                    + " appliedDisplay=" + OffscreenDisplay.lastAppliedDisplay);
            notifyAgent("onGuestResumed", activity);
        });
    }

    @Override public void onActivityPaused(Activity activity) {
        if (resumed == activity) {
            resumed = null;
            current = null;
        }
    }

    @Override public void onActivityDestroyed(Activity activity) {
        onActivityPaused(activity);
        if (resumedRef != null && resumedRef.get() == activity) resumedRef = null;
        notifyAgent("onGuestDestroyed", activity);
    }

    private static void notifyAgent(String method, Activity activity) {
        try {
            Class<?> agent = Class.forName("dev.agentphone.offscreen.GuestProcessAgent");
            Method m = agent.getMethod(method, Activity.class, String.class, String.class, String.class);
            String hostFiles = BlackBoxCore.getContext() == null ? ""
                    : BlackBoxCore.getContext().getFilesDir().getAbsolutePath();
            m.invoke(null, activity, BActivityThread.getAppPackageName(),
                    BActivityThread.getAppProcessName(), hostFiles);
        } catch (Throwable t) {
            EngineDiag.log("offscreen", "stage=guest_agent_notify_failed method=" + method, t);
        }
    }

    /** Reflective call into the offscreen guest agent; null when absent. */
    public static Object callAgent(String method, Class<?>[] types, Object... args) {
        try {
            Class<?> agent = Class.forName("dev.agentphone.offscreen.GuestProcessAgent");
            return agent.getMethod(method, types).invoke(null, args);
        } catch (Throwable t) {
            EngineDiag.log("offscreen", "stage=guest_agent_call_failed method=" + method, t);
            return null;
        }
    }
}
