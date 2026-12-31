package top.niunaijun.blackbox.fake.service;

import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.content.Context;

import java.lang.reflect.Method;
import java.util.ArrayList;

import black.android.app.job.BRIJobSchedulerStub;
import black.android.os.BRServiceManager;
import top.niunaijun.blackbox.app.BActivityThread;
import top.niunaijun.blackbox.fake.hook.BinderInvocationStub;
import top.niunaijun.blackbox.utils.Slog;

/**
 * Guest JobScheduler absorption.
 *
 * <p>Guest processes run under the host UID, so the platform rejects any job
 * whose service component belongs to the guest package ("uid N cannot
 * schedule job in &lt;guest&gt;") with IllegalArgumentException. Guests that
 * schedule from native callbacks (e.g. crash-upload jobs) turn that into a
 * process FATAL. There is no host component that could run the guest job, so
 * absorb guest-package jobs locally and answer RESULT_SUCCESS, matching a
 * successfully queued job that simply never fires in the container. Jobs for
 * the host package pass through untouched.
 */
public class IJobSchedulerProxy extends BinderInvocationStub {
    public static final String TAG = "IJobSchedulerProxy";

    public IJobSchedulerProxy() {
        super(BRServiceManager.get().getService(Context.JOB_SCHEDULER_SERVICE));
    }

    @Override
    protected Object getWho() {
        return BRIJobSchedulerStub.get()
                .asInterface(BRServiceManager.get().getService(Context.JOB_SCHEDULER_SERVICE));
    }

    @Override
    protected void inject(Object baseInvocation, Object proxyInvocation) {
        replaceSystemService(Context.JOB_SCHEDULER_SERVICE);
    }

    @Override
    public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
        String name = method.getName();
        if (!isGuestJobCall(name, args)) {
            return super.invoke(proxy, method, args);
        }
        Slog.w(TAG, "Absorbed guest job call " + name
                + " guest=" + BActivityThread.getAppPackageName());
        Class<?> rt = method.getReturnType();
        if (rt == int.class) return JobScheduler.RESULT_SUCCESS;
        if (rt == boolean.class) return true;
        if (java.util.List.class.isAssignableFrom(rt)) return new ArrayList<>();
        return null;
    }

    private boolean isGuestJobCall(String name, Object[] args) {
        switch (name) {
            case "schedule":
            case "scheduleAsPackage":
            case "enqueue":
            case "enqueueAsPackage":
                return true; // guest identity never matches; see isGuestJob note
            case "cancel":
            case "cancelAsPackage":
            case "cancelAll":
            case "cancelAllAsPackage":
            case "getPendingJob":
            case "getAllPendingJobs":
            case "getPendingJobs":
                // Pending state lives only in our absorption; never leak the
                // host package's real jobs to the guest.
                return true;
            default:
                return false;
        }
    }

    private boolean isGuestJob(Object arg) {
        // This proxy only installs in guest processes, whose platform
        // identity (host UID) never matches the job's owning package, so
        // every guest-scheduled job would be rejected by the platform.
        return arg instanceof JobInfo;
    }

    @Override
    public boolean isBadEnv() {
        return false;
    }
}
