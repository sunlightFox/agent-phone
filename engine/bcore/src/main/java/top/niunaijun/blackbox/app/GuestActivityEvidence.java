package top.niunaijun.blackbox.app;

import android.app.Activity;
import android.os.Bundle;
import android.os.Process;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;

import java.lang.ref.WeakReference;
import java.lang.reflect.Method;
import java.util.Map;
import java.util.WeakHashMap;

import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.EngineDiag;
import top.niunaijun.blackbox.app.configuration.AppLifecycleCallback;
import top.niunaijun.blackbox.fake.service.OffscreenDisplay;
import top.niunaijun.blackbox.utils.ChromiumProcessPolicy;
import top.niunaijun.blackbox.utils.Slog;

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
    private static final Map<Activity, Integer> lastWindowVisibility =
            java.util.Collections.synchronizedMap(new WeakHashMap<>());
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
        logLifecycle(activity, "resume");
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
        logLifecycle(activity, "pause");
        if (resumed == activity) {
            resumed = null;
            current = null;
        }
    }

    @Override public void onActivityStopped(Activity activity) {
        logLifecycle(activity, "stop");
    }

    @Override public void onActivityDestroyed(Activity activity) {
        logLifecycle(activity, "destroy");
        if (resumed == activity) {
            resumed = null;
            current = null;
        }
        if (resumedRef != null && resumedRef.get() == activity) resumedRef = null;
        notifyAgent("onGuestDestroyed", activity);
    }

    private static void notifyAgent(String method, Activity activity) {
        if (ChromiumProcessPolicy.isChildProcess(BActivityThread.getAppProcessName())) {
            return;
        }
        try {
            Class<?> agent = Class.forName("dev.agentphone.offscreen.GuestProcessAgent");
            Method m = agent.getMethod(method, Activity.class, String.class, String.class, String.class);
            String hostFiles = BlackBoxCore.getContext() == null ? ""
                    : BlackBoxCore.getContext().getFilesDir().getAbsolutePath();
            m.invoke(null, activity, BActivityThread.getAppPackageName(),
                    BActivityThread.getAppProcessName(), hostFiles);
        } catch (Throwable t) {
            if (ChromiumProcessPolicy.isChildProcess(BActivityThread.getAppProcessName())) {
                Slog.w("GuestActivityEvidence", "guest agent skipped after child failure method=" + method);
            } else {
                EngineDiag.log("offscreen", "stage=guest_agent_notify_failed method=" + method, t);
            }
        }
    }

    /** Event-level hierarchy evidence for lifecycle and window-visibility transitions. */
    private static void logLifecycle(Activity activity, String event) {
        try {
            View decor = activity.getWindow() == null ? null : activity.getWindow().getDecorView();
            if (decor == null) return;
            View content = decor.findViewById(android.R.id.content);
            int[] counts = countHierarchy(decor, content);
            int visibility = decor.getWindowVisibility();
            Integer previous = lastWindowVisibility.put(activity, visibility);
            String details = " pkg=" + BActivityThread.getAppPackageName()
                    + " activity=" + activity.getClass().getName()
                    + " decorDisplay=" + (decor.getDisplay() == null ? -1 : decor.getDisplay().getDisplayId())
                    + " appliedDisplay=" + OffscreenDisplay.lastAppliedDisplay
                    + " attached=" + decor.isAttachedToWindow()
                    + " decorShown=" + decor.isShown()
                    + " windowVisibility=" + visibility
                    + " size=" + decor.getWidth() + "x" + decor.getHeight()
                    + " nodes=" + counts[0] + " visible=" + counts[1]
                    + " content=" + (content instanceof ViewGroup && ((ViewGroup) content).getChildCount() > 0)
                    + " contentNodes=" + counts[2];
            EngineDiag.log("offscreen", "stage=guest_lifecycle event=" + event + details);
            if (previous != null && previous.intValue() != visibility) {
                EngineDiag.log("offscreen", "stage=guest_window_visibility event=changed" +
                        " activity=" + activity.getClass().getName() +
                        " from=" + previous + " to=" + visibility + details);
            }
        } catch (Throwable t) {
            EngineDiag.log("offscreen", "stage=guest_lifecycle_failed event=" + event, t);
        }
    }

    private static int[] countHierarchy(View view, View content) {
        BoundedHierarchyCounter.Counts counts = BoundedHierarchyCounter.count(view, content,
                new BoundedHierarchyCounter.NodeAccess<View>() {
                    @Override public int childCount(View node) {
                        return node instanceof ViewGroup ? ((ViewGroup) node).getChildCount() : 0;
                    }
                    @Override public View childAt(View node, int index) {
                        return ((ViewGroup) node).getChildAt(index);
                    }
                    @Override public boolean visible(View node) {
                        return node.getVisibility() == View.VISIBLE;
                    }
                    @Override public boolean laidOut(View node) {
                        return node.getWidth() > 0 && node.getHeight() > 0;
                    }
                });
        return new int[] { counts.total, counts.visible, counts.contentNodes };
    }

    /** Reflective call into the offscreen guest agent; null when absent. */
    public static Object callAgent(String method, Class<?>[] types, Object... args) {
        if (ChromiumProcessPolicy.isChildProcess(BActivityThread.getAppProcessName())) {
            return null;
        }
        try {
            Class<?> agent = Class.forName("dev.agentphone.offscreen.GuestProcessAgent");
            return agent.getMethod(method, types).invoke(null, args);
        } catch (Throwable t) {
            if (ChromiumProcessPolicy.isChildProcess(BActivityThread.getAppProcessName())) {
                Slog.w("GuestActivityEvidence", "guest agent call failed in child method=" + method);
            } else {
                EngineDiag.log("offscreen", "stage=guest_agent_call_failed method=" + method, t);
            }
            return null;
        }
    }
}
