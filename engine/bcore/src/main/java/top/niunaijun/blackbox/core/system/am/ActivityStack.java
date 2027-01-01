// Agent Phone: guest-only install, launch and lifecycle reporting.
package top.niunaijun.blackbox.core.system.am;

import android.app.ActivityManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.ResolveInfo;
import android.content.res.Resources;
import android.content.res.TypedArray;
import android.os.Binder;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.IInterface;
import android.os.Looper;
import android.os.Message;
import android.os.RemoteException;
import android.util.Log;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import black.android.app.BRActivityManagerNative;
import black.android.app.BRIActivityManager;
import black.com.android.internal.BRRstyleable;
import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.EngineDiag;
import top.niunaijun.blackbox.core.system.BProcessManagerService;
import top.niunaijun.blackbox.core.system.ProcessRecord;
import top.niunaijun.blackbox.core.system.pm.BPackageManagerService;
import top.niunaijun.blackbox.core.system.pm.PackageManagerCompat;
import top.niunaijun.blackbox.proxy.ProxyActivity;
import top.niunaijun.blackbox.proxy.ProxyManifest;
import top.niunaijun.blackbox.proxy.record.ProxyActivityRecord;
import top.niunaijun.blackbox.utils.ComponentUtils;
import top.niunaijun.blackbox.utils.Slog;
import top.niunaijun.blackbox.utils.compat.ActivityManagerCompat;

import static android.content.pm.PackageManager.GET_ACTIVITIES;


@SuppressWarnings({"deprecation", "unchecked"})
public class ActivityStack {
    public static final String TAG = "ActivityStack";

    private final ActivityManager mAms;
    private final Map<Integer, TaskRecord> mTasks = new LinkedHashMap<>();
    private final Set<ActivityRecord> mLaunchingActivities = new HashSet<>();
    // Activities marked finished by singleTask/clearTask relaunch whose
    // host finish must wait until the replacement activity is created:
    // finishing the old proxy activity first empties the host task, and
    // the shadow start then reuses the finishing record instead of
    // creating the target (task closes, guest lands on the launcher).
    private final Map<Integer, List<ActivityRecord>> mDeferredFinishes =
            new LinkedHashMap<>();

    public static final int LAUNCH_TIME_OUT = 0;
    private final Handler mHandler = new Handler(Looper.getMainLooper()) {
        @Override
        public void handleMessage(Message msg) {
            switch (msg.what) {
                case LAUNCH_TIME_OUT:
                    ActivityRecord record = (ActivityRecord) msg.obj;
                    if (record != null) {
                        synchronized (mLaunchingActivities) { mLaunchingActivities.remove(record); }
                    }
                    break;
                default:
                    break;
            }
        }
    };

    public ActivityStack() {
        mAms = (ActivityManager) BlackBoxCore.getContext().getSystemService(Context.ACTIVITY_SERVICE);
    }

    public boolean containsFlag(Intent intent, int flag) {
        return (intent.getFlags() & flag) != 0;
    }

    public int startActivitiesLocked(int userId, Intent[] intents, String[] resolvedTypes, IBinder resultTo, Bundle options) {
        if (intents == null) {
            throw new NullPointerException("intents is null");
        }
        if (resolvedTypes == null) {
            throw new NullPointerException("resolvedTypes is null");
        }
        if (intents.length != resolvedTypes.length) {
            throw new IllegalArgumentException("intents are length different than resolvedTypes");
        }
        for (int i = 0; i < intents.length; i++) {
            int result = startActivityLocked(userId, intents[i], resolvedTypes[i],
                    resultTo, null, -1, 0, options);
            if (result == BProcessManagerService.START_RESULT_GUEST_CRASHED) return result;
        }
        return 0;
    }

    public int startActivityLocked(int userId, Intent intent, String resolvedType, IBinder resultTo, String resultWho, int requestCode, int flags, Bundle options) {
        synchronized (mTasks) {
            // Only inspect tasks this virtual user owns. A stopped guest must not
            // bring a stale proxy task to the front after replacement.
            mTasks.values().removeIf(task -> {
                task.activities.removeIf(a -> a.processRecord == null
                        || a.processRecord.bActivityThread == null
                        || !a.processRecord.bActivityThread.asBinder().isBinderAlive());
                return task.activities.isEmpty();
            });
        }

        ResolveInfo resolveInfo = BPackageManagerService.get().resolveActivity(intent, GET_ACTIVITIES, resolvedType, userId);
        if (resolveInfo == null || resolveInfo.activityInfo == null) {
            EngineDiag.log("ams", "stage=resolve_null intent=" + intent);
            return -2;
        }
        Log.d(TAG, "startActivityLocked : " + resolveInfo.activityInfo);
        ActivityInfo activityInfo = resolveInfo.activityInfo;

        ActivityRecord sourceRecord = findActivityRecordByToken(userId, resultTo);
        if (sourceRecord == null) {
            resultTo = null;
        }
        TaskRecord sourceTask = null;
        if (sourceRecord != null) {
            sourceTask = sourceRecord.task;
        }

        String taskAffinity = ComponentUtils.getTaskAffinity(activityInfo);

        int launchModeFlags = 0;
        boolean singleTop = containsFlag(intent, Intent.FLAG_ACTIVITY_SINGLE_TOP) || activityInfo.launchMode == ActivityInfo.LAUNCH_SINGLE_TOP;
        boolean newTask = containsFlag(intent, Intent.FLAG_ACTIVITY_NEW_TASK);
        boolean clearTop = containsFlag(intent, Intent.FLAG_ACTIVITY_CLEAR_TOP);
        boolean clearTask = containsFlag(intent, Intent.FLAG_ACTIVITY_CLEAR_TASK);

        TaskRecord taskRecord = null;
        switch (activityInfo.launchMode) {
            case ActivityInfo.LAUNCH_SINGLE_TOP:
            case ActivityInfo.LAUNCH_MULTIPLE:
            case ActivityInfo.LAUNCH_SINGLE_TASK:
                taskRecord = findTaskRecordByTaskAffinityLocked(userId, taskAffinity);
                if (taskRecord == null && !newTask) {
                    taskRecord = sourceTask;
                }
                break;
            case ActivityInfo.LAUNCH_SINGLE_INSTANCE:
                taskRecord = findTaskRecordByTaskAffinityLocked(userId, taskAffinity);
                break;
        }

        
        if (options != null && options.containsKey(BlackBoxCore.LEASE_DISPLAY)) {
            int displayId = options.getInt(BlackBoxCore.LEASE_DISPLAY, -1);
            if (displayId < 0) return -3;
            if (displayId != android.view.Display.DEFAULT_DISPLAY) {
                Context context = BlackBoxCore.getContext();
                android.view.Display display = context.getSystemService(android.hardware.display.DisplayManager.class)
                        .getDisplay(displayId);
                if (display == null || !display.isValid()
                        || (display.getFlags() & (android.view.Display.FLAG_PRIVATE
                                | android.view.Display.FLAG_PRESENTATION)) == 0) {
                    EngineDiag.log("ams", "stage=display_invalid id=" + displayId
                            + " display=" + display);
                    return -3;
                }
            }
            // Offscreen route (old container): ALWAYS launch on the
            // default display. setLaunchDisplayId to our untrusted
            // VirtualDisplay is rejected with SecurityException on real
            // devices; the guest window is redirected to the VD in the
            // guest process by IWindowSessionProxy instead. The lease
            // displayId only tags task identity for migration checks.
            if (taskRecord != null && !taskRecord.needNewTask()
                    && taskRecord.displayId != displayId) {
                EngineDiag.log("ams", "stage=task_migrate pkg=" + activityInfo.packageName
                        + " fromDisplay=" + taskRecord.displayId + " toDisplay=" + displayId);
                taskRecord.displayId = displayId;
            }
            Bundle launchOptions = new Bundle();
            launchOptions.putInt(BlackBoxCore.LEASE_DISPLAY, displayId);
            options = launchOptions;
        }
        if (taskRecord == null || taskRecord.needNewTask()) {
            return startActivityInNewTaskLocked(userId, intent, activityInfo, resultTo, launchModeFlags, options);
        }

        boolean hasForegroundLease = options != null
                && options.containsKey(BlackBoxCore.LEASE_DISPLAY)
                && options.getInt(BlackBoxCore.LEASE_DISPLAY, -1)
                        == android.view.Display.DEFAULT_DISPLAY;
        ActivityRecord existingTop = taskRecord.getTopActivityRecord();
        boolean rootIntentEquals = ComponentUtils.intentFilterEquals(
                taskRecord.rootIntent, intent);
        EngineDiag.log("ams", "stage=existing_task pkg=" + activityInfo.packageName
                + " task=" + taskRecord.id
                + " top=" + (existingTop == null ? null : existingTop.component)
                + " launchMode=" + activityInfo.launchMode
                + " rootEquals=" + rootIntentEquals
                + " foregroundLease=" + hasForegroundLease
                + " taskDisplay=" + taskRecord.displayId);
        if (existingTop != null
                && LauncherRelaunchPolicy.isLauncherRelaunch(
                        intent.getAction(), intent.getCategories(),
                        rootIntentEquals, hasForegroundLease)) {
            // Desktop-icon relaunch of a live guest task (e.g. after
            // HOME): native semantics bring the task front and deliver
            // the intent to the root/top activity. Stacking a fresh
            // launcher instance instead forwards into the existing
            // singleTask activity, gets cleared, and the guest task
            // never returns to the foreground.
            boolean broughtToFront = bringTaskToFront(taskRecord);
            ActivityRecord target = null;
            synchronized (taskRecord.activities) {
                for (ActivityRecord activity : taskRecord.activities) {
                    if (!activity.finished) {
                        target = activity;
                        break;
                    }
                }
            }
            if (target == null) target = existingTop;
            EngineDiag.log("ams", "stage=reopen_launcher task=" + taskRecord.id
                    + " deliverTo=" + target.component
                    + " top=" + existingTop.component);
            boolean delivered = deliverNewIntentLocked(target, new Intent(intent));
            if (broughtToFront && delivered) {
                return 0;
            }
            // Do not mask a failed reopen as success: fall through to the
            // normal start path, which can still surface a real error.
            EngineDiag.log("ams", "stage=reopen_launcher_fallback task=" + taskRecord.id
                    + " broughtToFront=" + broughtToFront + " delivered=" + delivered);
        }
        if (hasForegroundLease
                || taskRecord.displayId == android.view.Display.DEFAULT_DISPLAY) {
            bringTaskToFront(taskRecord);
        } else {
            // Offscreen agent task: never pull it to the foreground.
            EngineDiag.log("ams", "stage=task_to_front_skipped_offscreen task="
                    + taskRecord.id + " display=" + taskRecord.displayId);
        }

        boolean notStartToFront = false;
        if (clearTop || singleTop || clearTask) {
            notStartToFront = true;
        }

        ActivityRecord shortcutTop = taskRecord.getTopActivityRecord();
        boolean startTaskToFront = !notStartToFront
                && ComponentUtils.intentFilterEquals(taskRecord.rootIntent, intent)
                && taskRecord.rootIntent.getFlags() == intent.getFlags()
                && shortcutTop != null
                && shortcutTop.component.equals(
                        ComponentUtils.toComponentName(activityInfo));

        if (startTaskToFront)
            return 0;
        // Root-intent relaunch whose target activity is no longer on
        // top (e.g. a flow-completion pending intent relaunching the
        // launcher activity above a first-run page): the bring-to-front
        // shortcut must not swallow the intent. Fall through to the
        // launch-mode handling below so the target is actually created
        // or receives onNewIntent and activities above it are cleared
        // per singleTask/clearTop semantics.

        ActivityRecord topActivityRecord = taskRecord.getTopActivityRecord();
        ActivityRecord targetActivityRecord = findActivityRecordByComponentName(userId, ComponentUtils.toComponentName(activityInfo));
        ActivityRecord newIntentRecord = null;
        boolean ignore = false;

        if (clearTop) {
            if (targetActivityRecord != null) {
                
                synchronized (targetActivityRecord.task.activities) {
                    for (int i = targetActivityRecord.task.activities.size() - 1; i >= 0; i--) {
                        ActivityRecord next = targetActivityRecord.task.activities.get(i);
                        if (next != targetActivityRecord) {
                            next.finished = true;
                            Log.d(TAG, "makerFinish: " + next.component.toString());
                        } else {
                            if (singleTop) {
                                newIntentRecord = targetActivityRecord;
                            } else {
                                
                                targetActivityRecord.finished = true;
                            }
                            break;
                        }
                    }
                }
            }
        }

        if (singleTop && !clearTop) {
            if (ComponentUtils.intentFilterEquals(topActivityRecord.intent, intent)) {
                newIntentRecord = topActivityRecord;
            } else {
                synchronized (mLaunchingActivities) {
                    for (ActivityRecord launchingActivity : mLaunchingActivities) {
                        if (!launchingActivity.finished && launchingActivity.component.equals(intent.getComponent())) {
                            
                            ignore = true;
                        }
                    }
                }
            }
        }

        if (activityInfo.launchMode == ActivityInfo.LAUNCH_SINGLE_TASK && !clearTop) {
            if (topActivityRecord != null
                    && topActivityRecord.component.equals(
                            ComponentUtils.toComponentName(activityInfo))
                    && ComponentUtils.intentFilterEquals(topActivityRecord.intent, intent)) {
                newIntentRecord = topActivityRecord;
            } else {
                ActivityRecord record = findActivityRecordByComponentName(userId, ComponentUtils.toComponentName(activityInfo));
                if (record != null) {
                    newIntentRecord = record;
                    synchronized (taskRecord.activities) {
                        for (int i = taskRecord.activities.size() - 1; i >= 0; i--) {
                            ActivityRecord next = taskRecord.activities.get(i);
                            if (next != record) {
                                next.finished = true;
                            } else {
                                break;
                            }
                        }
                    }
                    deferFinishAllActivity(taskRecord);
                } else if (rootIntentEquals) {
                    // SingleTask root instance is gone but its task
                    // lives on with other activities on top (root
                    // activity finished into a sub-flow, e.g. first
                    // run). Relaunching the task root intent clears
                    // the task back to a fresh root instance on the
                    // platform; mirror that instead of stacking the
                    // root above the sub-flow or swallowing the intent.
                    synchronized (taskRecord.activities) {
                        for (ActivityRecord next : taskRecord.activities) {
                            next.finished = true;
                        }
                    }
                    deferFinishAllActivity(taskRecord);
                }
            }
        }

        if (activityInfo.launchMode == ActivityInfo.LAUNCH_SINGLE_INSTANCE) {
            newIntentRecord = topActivityRecord;
        }

        
        if (clearTask && newTask) {
            for (ActivityRecord activity : taskRecord.activities) {
                activity.finished = true;
            }
            deferFinishAllActivity(taskRecord);
        }

        if (newIntentRecord != null) {
            deliverNewIntentLocked(newIntentRecord, intent);
            flushDeferredFinishes(taskRecord.id, newIntentRecord);
            return 0;
        } else if (ignore) {
            return 0;
        }

        if (resultTo == null) {
            ActivityRecord top = taskRecord.getTopActivityRecord();
            if (top != null) {
                resultTo = top.token;
            }
        } else if (sourceTask != null) {
            ActivityRecord top = sourceTask.getTopActivityRecord();
            if (top != null) {
                resultTo = top.token;
            }
        }
        int result = startActivityInSourceTask(intent,
                resolvedType, resultTo, resultWho, requestCode, flags, options, userId, topActivityRecord, activityInfo, launchModeFlags);
        if (result == 0 && (hasForegroundLease
                || taskRecord.displayId == android.view.Display.DEFAULT_DISPLAY)) {
            // The pre-start bring-to-front can be undone when the
            // finishing proxy activity's task resumes; re-assert the
            // guest task in front once the target start is issued.
            bringTaskToFront(taskRecord);
        }
        return result;
    }

    /**
     * Bring an existing guest task to the foreground. AppTask.moveToFront
     * is the own-task API and reliably reorders our proxy task;
     * ActivityManager.moveTaskToFront is the fallback.
     */
    private boolean bringTaskToFront(TaskRecord taskRecord) {
        try {
            for (ActivityManager.AppTask appTask : mAms.getAppTasks()) {
                ActivityManager.RecentTaskInfo info = appTask.getTaskInfo();
                if (info != null && info.taskId == taskRecord.id) {
                    appTask.moveToFront();
                    EngineDiag.log("ams", "stage=task_to_front task="
                            + taskRecord.id + " via=app_task");
                    return true;
                }
            }
        } catch (Throwable e) {
            EngineDiag.log("ams", "stage=task_to_front_app_task_failed task="
                    + taskRecord.id, e);
        }
        try {
            mAms.moveTaskToFront(taskRecord.id, 0);
            EngineDiag.log("ams", "stage=task_to_front task=" + taskRecord.id
                    + " via=move_task_to_front");
            return true;
        } catch (Throwable e) {
            EngineDiag.log("ams", "stage=task_to_front_failed task="
                    + taskRecord.id, e);
        }
        return false;
    }

    private boolean deliverNewIntentLocked(ActivityRecord activityRecord, Intent intent) {
        try {
            if (activityRecord == null || activityRecord.processRecord == null
                    || activityRecord.processRecord.bActivityThread == null) {
                return false;
            }
            activityRecord.processRecord.bActivityThread.handleNewIntent(activityRecord.token, intent);
            return true;
        } catch (Throwable e) {
            EngineDiag.log("ams", "stage=deliver_new_intent_failed", e);
            return false;
        }
    }

    private Intent startActivityProcess(int userId, Intent intent, ActivityInfo
            info, ActivityRecord record) {
        ProxyActivityRecord stubRecord = new ProxyActivityRecord(userId, info, intent, record);
        ProcessRecord targetApp = BProcessManagerService.get().startProcessLocked(info.packageName, info.processName, userId, -1, Binder.getCallingPid());
        if (targetApp == null) {
            if (BProcessManagerService.get().isGuestCrashCircuitOpen(info.packageName)) return null;
            throw new RuntimeException("Unable to create process, name:" + info.name);
        }
        return getStartStubActivityIntentInner(intent, targetApp.bpid, userId, stubRecord, info);
    }

    private int startActivityInNewTaskLocked(int userId, Intent intent, ActivityInfo
            activityInfo, IBinder resultTo, int launchMode, Bundle options) {
        ActivityRecord record = newActivityRecord(intent, activityInfo, resultTo, userId);
        record.displayId = options != null && options.containsKey(BlackBoxCore.LEASE_DISPLAY)
                ? options.getInt(BlackBoxCore.LEASE_DISPLAY, android.view.Display.DEFAULT_DISPLAY)
                : android.view.Display.DEFAULT_DISPLAY;
        BProcessManagerService processes = BProcessManagerService.get();
        // Relaunch identity: this process calls the system as the host uid;
        // if its context presents a guest attribution source uid the system
        // rejects pull-up/start with "Calling uid ... doesn't match source
        // uid ..." (ams_-5). Rewrite to the host identity up front.
        top.niunaijun.blackbox.utils.AttributionSourceUtils
                .fixContextAttributionSource(BlackBoxCore.getContext());
        try {
            ProcessRecord target = processes.startProcessLocked(activityInfo.packageName, activityInfo.processName,
                    userId, -1, Binder.getCallingPid(), created -> record.processRecord = created);
            if (target == null) {
                if (processes.isGuestCrashCircuitOpen(activityInfo.packageName)) {
                    return rejectCrashCircuitLaunch(record, activityInfo.packageName);
                }
                throw new IllegalStateException("Guest process unavailable");
            }
            ProxyActivityRecord stub = new ProxyActivityRecord(userId, activityInfo, intent, record);
            Intent shadow = getStartStubActivityIntentInner(intent, target.bpid, userId, stub, activityInfo);
            configureGuestTaskShadow(shadow, activityInfo, userId, launchMode);
            // Default display only; window redirect happens in-guest.
            BlackBoxCore.getContext().startActivity(shadow);
            return 0;
        } catch (SecurityException error) {
            // One retry after re-fixing attribution identity; a second
            // failure falls through to the ordinary -5 below.
            top.niunaijun.blackbox.utils.AttributionSourceUtils
                    .fixContextAttributionSource(BlackBoxCore.getContext());
            EngineDiag.log("ams", "stage=new_task_security_retry pkg="
                    + activityInfo.packageName, error);
            try {
                ProcessRecord target = processes.startProcessLocked(
                        activityInfo.packageName, activityInfo.processName,
                        userId, -1, Binder.getCallingPid(),
                        created -> record.processRecord = created);
                if (target == null) throw error;
                ProxyActivityRecord stub = new ProxyActivityRecord(
                        userId, activityInfo, intent, record);
                Intent shadow = getStartStubActivityIntentInner(
                        intent, target.bpid, userId, stub, activityInfo);
                configureGuestTaskShadow(shadow, activityInfo, userId, launchMode);
                BlackBoxCore.getContext().startActivity(shadow);
                return 0;
            } catch (RuntimeException retryError) {
                synchronized (mLaunchingActivities) { mLaunchingActivities.remove(record); }
                mHandler.removeMessages(LAUNCH_TIME_OUT, record);
                if (record.processRecord != null) processes.stopIfCurrent(record.processRecord, "new_task_failed");
                Log.e(TAG, "Guest Activity rejected", retryError);
                EngineDiag.log("ams", "stage=new_task_failed pkg=" + activityInfo.packageName, retryError);
                return -5;
            }
        } catch (RuntimeException error) {
            synchronized (mLaunchingActivities) { mLaunchingActivities.remove(record); }
            mHandler.removeMessages(LAUNCH_TIME_OUT, record);
            if (record.processRecord != null) processes.stopIfCurrent(record.processRecord, "new_task_failed");
            Log.e(TAG, "Guest Activity rejected", error);
            EngineDiag.log("ams", "stage=new_task_failed pkg=" + activityInfo.packageName, error);
            return -5;
        }
    }

    /**
     * One system task per guest identity. MULTIPLE_TASK created a fresh
     * proxy task on every relaunch; when the guest process had died
     * after HOME, the new instance collided with the stale task and
     * was destroyed without ever resuming. A stable document data URI
     * per guest package+user lets the system reuse and bring front
     * that guest's existing task, while different guests still get
     * separate tasks.
     */
    private void configureGuestTaskShadow(Intent shadow, ActivityInfo activityInfo,
                                          int userId, int launchMode) {
        shadow.setData(android.net.Uri.parse("agentphone-guest://"
                + activityInfo.packageName + "/" + userId));
        shadow.addFlags(Intent.FLAG_ACTIVITY_NEW_DOCUMENT
                | Intent.FLAG_ACTIVITY_NEW_TASK
                | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT | launchMode);
        EngineDiag.log("ams", "stage=guest_task_shadow pkg="
                + activityInfo.packageName + " user=" + userId);
    }

    private int startActivityInSourceTask(Intent intent, String resolvedType,
                                          IBinder resultTo, String resultWho, int requestCode, int flags,
                                          Bundle options,
                                          int userId, ActivityRecord sourceRecord, ActivityInfo activityInfo, int launchMode) {
        ActivityRecord selfRecord = newActivityRecord(intent, activityInfo, resultTo, userId);
        selfRecord.displayId = sourceRecord != null && sourceRecord.task != null
                ? sourceRecord.task.displayId : android.view.Display.DEFAULT_DISPLAY;
        Intent shadow = startActivityProcess(userId, intent, activityInfo, selfRecord);
        if (shadow == null && BProcessManagerService.get()
                .isGuestCrashCircuitOpen(activityInfo.packageName)) {
            return rejectCrashCircuitLaunch(selfRecord, activityInfo.packageName);
        }
        shadow.setAction(UUID.randomUUID().toString());
        // No document identity here: NEW_DOCUMENT+REORDER with the same
        // stub component makes the system deliver onNewIntent to the
        // existing proxy activity instead of creating the target guest
        // activity.
        shadow.addFlags(launchMode);
        if (resultTo == null && sourceRecord != null) {
            // Anchor to the source activity so the replacement is
            // created in the guest task. FLAG_ACTIVITY_NEW_TASK with
            // the same stub component/affinity instead reuses the
            // existing proxy activity and the target never creates.
            resultTo = sourceRecord.token;
        }
        EngineDiag.log("ams", "stage=source_task_start pkg="
                + activityInfo.packageName + " resultToNull=" + (resultTo == null));
        if (resultTo == null) {
            shadow.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        }
        return realStartActivityLocked(sourceRecord.processRecord.appThread, shadow, resolvedType, resultTo, resultWho, requestCode, flags, options);
    }

    private int rejectCrashCircuitLaunch(ActivityRecord record, String packageName) {
        synchronized (mLaunchingActivities) {
            mLaunchingActivities.remove(record);
        }
        mHandler.removeMessages(LAUNCH_TIME_OUT, record);
        EngineDiag.log("ams", "stage=guest_crashed pkg=" + packageName
                + " result=" + BProcessManagerService.START_RESULT_GUEST_CRASHED);
        return BProcessManagerService.START_RESULT_GUEST_CRASHED;
    }

    private int realStartActivityLocked(IInterface appThread, Intent intent, String resolvedType,
                                        IBinder resultTo, String resultWho, int requestCode, int flags,
                                        Bundle options) {
        try {
            flags &= ~ActivityManagerCompat.START_FLAG_DEBUG;
            flags &= ~ActivityManagerCompat.START_FLAG_NATIVE_DEBUGGING;
            flags &= ~ActivityManagerCompat.START_FLAG_TRACK_ALLOCATION;

            // Never forward launch options: no launchDisplayId, ever.
            BRIActivityManager.get(BRActivityManagerNative.get().getDefault()).startActivity(appThread, BlackBoxCore.getHostPkg(), intent,
                    resolvedType, resultTo, resultWho, requestCode, flags, null, null);
        } catch (Throwable e) {
            e.printStackTrace();
        }
        return 0;
    }

    private ActivityRecord getTopActivityRecord() {
        List<TaskRecord> tasks = new LinkedList<>(mTasks.values());
        if (tasks.isEmpty())
            return null;
        return tasks.get(tasks.size() - 1).getTopActivityRecord();
    }

    private Intent getStartStubActivityIntentInner(Intent intent, int vpid,
                                                   int userId, ProxyActivityRecord target,
                                                   ActivityInfo activityInfo) {
        Intent shadow = new Intent();
        TypedArray typedArray = null;
        try {
            Resources resources = PackageManagerCompat.getResources(BlackBoxCore.getContext(), activityInfo.applicationInfo);
            int id;
            if (activityInfo.theme != 0) {
                id = activityInfo.theme;
            } else {
                id = activityInfo.applicationInfo.theme;
            }
            assert resources != null;
            typedArray = resources.newTheme().obtainStyledAttributes(id, BRRstyleable.get().Window());
            boolean windowIsTranslucent = typedArray.getBoolean(BRRstyleable.get().Window_windowIsTranslucent(), false);
            if (windowIsTranslucent) {
                shadow.setComponent(new ComponentName(BlackBoxCore.getHostPkg(), ProxyManifest.TransparentProxyActivity(vpid)));
            } else {
                shadow.setComponent(new ComponentName(BlackBoxCore.getHostPkg(), ProxyManifest.getProxyActivity(vpid)));
            }
            Slog.d(TAG, activityInfo + ", windowIsTranslucent: " + windowIsTranslucent);
        } catch (Throwable e) {
            e.printStackTrace();
            shadow.setComponent(new ComponentName(BlackBoxCore.getHostPkg(), ProxyManifest.getProxyActivity(vpid)));
        } finally {
            if (typedArray != null) {
                typedArray.recycle();
            }
        }
        ProxyActivityRecord.saveStub(shadow, intent, target.mActivityInfo, target.mActivityRecord, target.mUserId);
        return shadow;
    }

    private void deferFinishAllActivity(TaskRecord taskRecord) {
        synchronized (mDeferredFinishes) {
            List<ActivityRecord> pending = mDeferredFinishes.computeIfAbsent(
                    taskRecord.id, id -> new LinkedList<>());
            synchronized (taskRecord.activities) {
                for (ActivityRecord activity : taskRecord.activities) {
                    if (activity.finished && !pending.contains(activity)) {
                        pending.add(activity);
                    }
                }
            }
            EngineDiag.log("ams", "stage=defer_finish task=" + taskRecord.id
                    + " pending=" + pending.size());
        }
    }

    private int flushDeferredFinishes(int taskId, ActivityRecord keep) {
        List<ActivityRecord> pending;
        synchronized (mDeferredFinishes) {
            pending = mDeferredFinishes.remove(taskId);
        }
        if (pending == null) return 0;
        int flushed = 0;
        for (ActivityRecord activity : pending) {
            if (activity == keep || activity.token == null
                    || activity.processRecord == null
                    || activity.processRecord.bActivityThread == null) {
                continue;
            }
            try {
                activity.processRecord.bActivityThread.finishActivity(activity.token);
                flushed++;
                EngineDiag.log("ams", "stage=deferred_finish task=" + taskId
                        + " component=" + activity.component);
            } catch (RemoteException ignored) {
            }
        }
        return flushed;
    }

    /**
     * The replacement activity can land in a different host task than
     * the sub-flow it replaces; flush that guest's deferred finishes
     * wherever they were queued and bring the replacement task front.
     */
    private void flushDeferredFinishesFor(ActivityRecord created) {
        List<Integer> taskIds;
        synchronized (mDeferredFinishes) {
            taskIds = new LinkedList<>(mDeferredFinishes.keySet());
        }
        int flushed = 0;
        for (int taskId : taskIds) {
            List<ActivityRecord> pending;
            synchronized (mDeferredFinishes) {
                pending = mDeferredFinishes.get(taskId);
            }
            if (pending == null) continue;
            boolean sameGuest = false;
            for (ActivityRecord activity : pending) {
                if (activity.userId == created.userId
                        && activity.component.getPackageName()
                                .equals(created.component.getPackageName())) {
                    sameGuest = true;
                    break;
                }
            }
            if (sameGuest) flushed += flushDeferredFinishes(taskId, created);
        }
        if (flushed > 0 && created.task != null
                && created.displayId == android.view.Display.DEFAULT_DISPLAY) {
            bringTaskToFront(created.task);
        }
    }

    ActivityRecord newActivityRecord(Intent intent, ActivityInfo info, IBinder resultTo,
                                     int userId) {
        ActivityRecord targetRecord = ActivityRecord.create(intent, info, resultTo, userId);
        synchronized (mLaunchingActivities) {
            mLaunchingActivities.add(targetRecord);
            Message obtain = Message.obtain(mHandler, LAUNCH_TIME_OUT, targetRecord);
            mHandler.sendMessageDelayed(obtain, 2000);
        }
        return targetRecord;
    }

    private ActivityRecord findActivityRecordByComponentName(int userId, ComponentName
            componentName) {
        ActivityRecord record = null;
        for (TaskRecord next : mTasks.values()) {
            if (userId == next.userId) {
                for (ActivityRecord activity : next.activities) {
                    if (!activity.finished
                            && activity.component.equals(componentName)) {
                        record = activity;
                        break;
                    }
                }
            }
        }
        return record;
    }

    private ActivityRecord findActivityRecordByToken(int userId, IBinder token) {
        ActivityRecord record = null;
        if (token != null) {
            for (TaskRecord next : mTasks.values()) {
                if (userId == next.userId) {
                    for (ActivityRecord activity : next.activities) {
                        if (activity.token == token) {
                            record = activity;
                            break;
                        }
                    }
                }
            }
        }
        return record;
    }

    private TaskRecord findTaskRecordByTaskAffinityLocked(int userId, String taskAffinity) {
        synchronized (mTasks) {
            for (TaskRecord next : mTasks.values()) {
                if (userId == next.userId && next.taskAffinity.equals(taskAffinity))
                    return next;
            }
            return null;
        }
    }

    private TaskRecord findTaskRecordByTokenLocked(int userId, IBinder token) {
        synchronized (mTasks) {
            for (TaskRecord next : mTasks.values()) {
                if (userId == next.userId) {
                    for (ActivityRecord activity : next.activities) {
                        if (activity.token == token) {
                            return next;
                        }
                    }
                }
            }
            return null;
        }
    }

    public void onActivityCreated(ProcessRecord processRecord, int taskId, IBinder
            token, ActivityRecord record) {
        synchronized (mLaunchingActivities) {
            mLaunchingActivities.remove(record);
            mHandler.removeMessages(LAUNCH_TIME_OUT, record);
        }
        synchronized (mTasks) {
            TaskRecord taskRecord = mTasks.get(taskId);
            if (taskRecord == null) {
                taskRecord = new TaskRecord(taskId, record.userId, ComponentUtils.getTaskAffinity(record.info));
                taskRecord.rootIntent = record.intent;
                taskRecord.displayId = record.displayId;
                mTasks.put(taskId, taskRecord);
            }
            record.token = token;
            record.processRecord = processRecord;
            record.task = taskRecord;
            taskRecord.addTopActivity(record);
            Log.d(TAG, "onActivityCreated : " + record.component.toString());
        }
        flushDeferredFinishesFor(record);
    }

    public void onActivityResumed(int userId, IBinder token) {
        synchronized (mTasks) {
            ActivityRecord activityRecord = findActivityRecordByToken(userId, token);
            if (activityRecord == null) {
                return;
            }
            Log.d(TAG, "onActivityResumed : " + activityRecord.component.toString());
            activityRecord.task.removeActivity(activityRecord);
            activityRecord.task.addTopActivity(activityRecord);
        }
    }

    public void onActivityDestroyed(int userId, IBinder token) {
        synchronized (mTasks) {
            ActivityRecord activityRecord = findActivityRecordByToken(userId, token);
            if (activityRecord == null) {
                return;
            }
            activityRecord.finished = true;
            Log.d(TAG, "onActivityDestroyed : " + activityRecord.component.toString());
            activityRecord.task.removeActivity(activityRecord);
            if (activityRecord.task.activities.isEmpty()) mTasks.remove(activityRecord.task.id);
        }
    }

    public void onFinishActivity(int userId, IBinder token) {
        synchronized (mTasks) {
            ActivityRecord activityRecord = findActivityRecordByToken(userId, token);
            if (activityRecord == null) {
                return;
            }
            activityRecord.finished = true;
            Log.d(TAG, "onFinishActivity : " + activityRecord.component.toString());
        }
    }

    public String getCallingPackage(IBinder token, int userId) {
        synchronized (mTasks) {
            ActivityRecord activityRecordByToken = findActivityRecordByToken(userId, token);
            if (activityRecordByToken != null) {
                ActivityRecord resultTo = findActivityRecordByToken(userId, activityRecordByToken.resultTo);
                if (resultTo != null) {
                    return resultTo.info.packageName;
                }
            }
            return BlackBoxCore.getHostPkg();
        }
    }

    public ComponentName getCallingActivity(IBinder token, int userId) {
        synchronized (mTasks) {
            ActivityRecord activityRecordByToken = findActivityRecordByToken(userId, token);
            if (activityRecordByToken != null) {
                ActivityRecord resultTo = findActivityRecordByToken(userId, activityRecordByToken.resultTo);
                if (resultTo != null) {
                    return resultTo.component;
                }
            }
            return new ComponentName(BlackBoxCore.getHostPkg(), ProxyActivity.P0.class.getName());
        }
    }

}
