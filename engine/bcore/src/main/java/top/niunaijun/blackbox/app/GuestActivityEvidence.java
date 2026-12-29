package top.niunaijun.blackbox.app;

import android.app.Activity;
import android.os.Bundle;
import android.os.Process;
import android.os.SystemClock;
import android.view.View;

import top.niunaijun.blackbox.app.configuration.AppLifecycleCallback;

/** Snapshot created in the guest, after resume and attachment. No host task inference. */
public final class GuestActivityEvidence extends AppLifecycleCallback {
    static volatile Bundle current;
    private Activity resumed;

    @Override public void onActivityResumed(Activity activity) {
        resumed = activity;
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
            info.putLong("resumedAtMs", SystemClock.elapsedRealtime());
            current = info;
        });
    }

    @Override public void onActivityPaused(Activity activity) {
        if (resumed == activity) {
            resumed = null;
            current = null;
        }
    }

    @Override public void onActivityDestroyed(Activity activity) { onActivityPaused(activity); }
}
